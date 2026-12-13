package app.sharehop.transfer

import app.sharehop.core.fs.FileSystem
import app.sharehop.core.fs.FileSystemProvider
import app.sharehop.core.fs.JavaFileSystem
import app.sharehop.core.fs.WriteSession
import app.sharehop.core.model.FsException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.io.OutputStream

class RetryPolicyTest {
    @Test fun backoffDoublesAndIsCapped() {
        val p = RetryPolicy(maxAttempts = 5, baseDelayMs = 1000, maxDelayMs = 5000)
        assertEquals(listOf(1000L, 2000L, 4000L, 5000L), (1..4).map { p.delayMs(it) })
    }
}

class ProgressTrackerTest {
    @Test fun speedEtaAndDropAccounting() {
        var now = 0L
        val t = ProgressTracker(1000, 2, 0, 0, clock = { now })
        t.setItemBytes(1, 0, 0, "a"); t.setItemBytes(2, 0, 0, "b")
        now = 1000; t.addItemBytes(1, 100)
        val p = t.sample()
        assertEquals(100, p.bytesPerSecond); assertEquals(9L, p.etaSeconds); assertEquals(0.1f, p.fraction, 0.001f)
        t.itemDropped(2, 500)                       // a failed item stops counting towards the total
        assertEquals(500L, t.sample().totalBytes)
        t.addItemBytes(1, 400); t.itemDone(1)
        val end = t.sample()
        assertEquals(1f, end.fraction, 0.001f); assertEquals(1, end.doneItems); assertEquals(1, end.totalItems)
    }
    @Test fun resumedItemsDoNotDoubleCount() {
        val t = ProgressTracker(100, 1, 40, 0, clock = { 0 })
        t.setItemBytes(1, persisted = 40, value = 40)   // resumed at the persisted offset
        t.setItemBytes(1, persisted = 40, value = 0)    // restart from scratch
        assertEquals(0L, t.sample().doneBytes)
    }
}

class TransferEngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private val local = JavaFileSystem()

    private class Provider(val fs: FileSystem) : FileSystemProvider { override suspend fun get(fsId: String) = fs }

    private fun engine(store: TransferStore, fs: FileSystem, handler: ConflictHandler = ConflictHandler { ConflictDecision(ConflictAction.SKIP) }, buf: Int = 64 * 1024) =
        TransferEngine(store, Provider(fs), { TransferSettings(concurrency = 2, bufferSizeBytes = buf) }, handler, retry = RetryPolicy(3, 1, 5))

    private suspend fun enqueue(store: TransferStore, src: File, vararg names: String, dest: File, policy: ConflictPolicy = ConflictPolicy.RENAME, mode: TransferMode = TransferMode.COPY): Long =
        store.createJob(
            TransferJob(title = "t", mode = mode, srcFsId = "l", srcParentId = src.absolutePath, destFsId = "l", destDirId = dest.absolutePath, destLabel = "d", policy = policy, createdAt = 0),
            names.mapIndexed { i, n -> SourceSpec(i, File(src, n).absolutePath, n, File(src, n).isDirectory) },
        )

    private fun bytes(n: Int) = ByteArray(n) { (it * 31 + 7).toByte() }

    @Test fun copiesTreeWithEmptyDirsAndUnicode() = runBlocking {
        val src = tmp.newFolder("src"); val dst = tmp.newFolder("dst")
        File(src, "Ünï/sub").mkdirs(); File(src, "Ünï/emptyDir").mkdirs()
        File(src, "Ünï/a b.bin").writeBytes(bytes(300_000)); File(src, "Ünï/sub/c.txt").writeText("hi")
        File(src, "top.bin").writeBytes(bytes(10))
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "Ünï", "top.bin", dest = dst)
        engine(store, local).runJob(id)
        assertEquals(JobState.COMPLETED, store.getJob(id)!!.state)
        assertArrayEquals(bytes(300_000), File(dst, "Ünï/a b.bin").readBytes())
        assertEquals("hi", File(dst, "Ünï/sub/c.txt").readText())
        assertTrue(File(dst, "Ünï/emptyDir").isDirectory)
        assertTrue(dst.walk().none { it.name.contains("sharehop-part") })
        assertEquals(3, store.stats(id).doneFiles)
    }

    @Test fun conflictPolicies() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "f.txt").writeText("new"); File(dst, "f.txt").writeText("old")
        for ((policy, check) in listOf<Pair<ConflictPolicy, () -> Unit>>(
            ConflictPolicy.SKIP to { assertEquals("old", File(dst, "f.txt").readText()); assertFalse(File(dst, "f (1).txt").exists()) },
            ConflictPolicy.RENAME to { assertEquals("old", File(dst, "f.txt").readText()); assertEquals("new", File(dst, "f (1).txt").readText()) },
            ConflictPolicy.OVERWRITE to { assertEquals("new", File(dst, "f.txt").readText()) },
        )) {
            dst.listFiles()!!.forEach { it.delete() }; File(dst, "f.txt").writeText("old")
            val store = InMemoryTransferStore()
            val id = enqueue(store, src, "f.txt", dest = dst, policy = policy)
            engine(store, local).runJob(id); check()
        }
    }

    @Test fun askPolicyUsesHandlerAndApplyToAll() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        listOf("a", "b", "c").forEach { File(src, it).writeText("N$it"); File(dst, it).writeText("old") }
        var asked = 0
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "a", "b", "c", dest = dst, policy = ConflictPolicy.ASK)
        engine(store, local, { asked++; ConflictDecision(ConflictAction.OVERWRITE, applyToAll = true) }).runJob(id)
        assertEquals(1, asked)
        listOf("a", "b", "c").forEach { assertEquals("N$it", File(dst, it).readText()) }
    }

    @Test fun copyingOntoItselfNeverDestroysTheFile() = runBlocking {
        val src = tmp.newFolder("s"); File(src, "x.txt").writeText("data")
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "x.txt", dest = src, policy = ConflictPolicy.OVERWRITE)
        engine(store, local).runJob(id)
        assertEquals("data", File(src, "x.txt").readText()); assertEquals("data", File(src, "x (1).txt").readText())
    }

    @Test fun moveRemovesSourceAfterVerifiedCopy() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "dir").mkdirs(); File(src, "dir/a.txt").writeText("a"); File(src, "b.txt").writeText("b")
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "dir", "b.txt", dest = dst, mode = TransferMode.MOVE)
        engine(store, local).runJob(id)
        assertFalse(File(src, "dir").exists()); assertFalse(File(src, "b.txt").exists())
        assertEquals("a", File(dst, "dir/a.txt").readText())
    }

    @Test fun cancelStopsPromptlyAndRemovesPartialFiles() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "big.bin").writeBytes(bytes(2_000_000))
        val slow = object : FileSystem by local {
            override suspend fun openRead(id: String, offset: Long): InputStream {
                val inner = local.openRead(id, offset)
                return object : InputStream() {
                    override fun read() = inner.read()
                    override fun read(b: ByteArray, off: Int, len: Int): Int { Thread.sleep(5); return inner.read(b, off, len) }
                    override fun close() = inner.close()
                }
            }
        }
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "big.bin", dest = dst)
        val eng = engine(store, slow, buf = 1024)
        val run = launch(Dispatchers.Default) { eng.runJob(id) }
        delay(300); eng.cancel(id)
        withTimeout(5_000) { run.join() }
        assertEquals(JobState.CANCELLED, store.getJob(id)!!.state)
        assertTrue(dst.listFiles()!!.isEmpty())
    }

    @Test fun retryResumesFromPartialAfterTransientFailure() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        val data = bytes(500_000); File(src, "r.bin").writeBytes(data)
        var failed = false; val starts = mutableListOf<Long>()
        val flaky = object : FileSystem by local {
            override suspend fun beginWrite(dirId: String, name: String, overwrite: Boolean, expectedSize: Long, resumeFrom: Long): WriteSession {
                val s = local.beginWrite(dirId, name, overwrite, expectedSize, resumeFrom)
                starts += s.startOffset
                if (failed) return s
                var count = 0L
                return object : WriteSession by s {
                    override val output = object : OutputStream() {
                        override fun write(b: Int) = s.output.write(b)
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            count += len
                            if (count > 200_000 && !failed) { failed = true; throw FsException.Disconnected() }
                            s.output.write(b, off, len)
                        }
                        override fun close() = s.output.close()
                    }
                }
            }
        }
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "r.bin", dest = dst)
        engine(store, flaky).runJob(id)
        assertEquals(JobState.COMPLETED, store.getJob(id)!!.state)
        assertArrayEquals(data, File(dst, "r.bin").readBytes())
        assertEquals(2, starts.size); assertTrue("second attempt must resume, starts=$starts", starts[1] > 0)
    }

    @Test fun permanentErrorFailsItemButNotWholeBatch() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "bad.txt").writeText("x"); File(src, "good.txt").writeText("y")
        val denying = object : FileSystem by local {
            override suspend fun beginWrite(dirId: String, name: String, overwrite: Boolean, expectedSize: Long, resumeFrom: Long): WriteSession {
                if (name == "bad.txt") throw FsException.AccessDenied(name)
                return local.beginWrite(dirId, name, overwrite, expectedSize, resumeFrom)
            }
        }
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "bad.txt", "good.txt", dest = dst)
        engine(store, denying).runJob(id)
        assertEquals(JobState.COMPLETED_WITH_ERRORS, store.getJob(id)!!.state)
        assertEquals("y", File(dst, "good.txt").readText()); assertFalse(File(dst, "bad.txt").exists())
        assertEquals(1, store.failedItems(id, 10).size)
    }

    @Test fun checksumVerificationPassesForIntactCopy() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "v.bin").writeBytes(bytes(100_000))
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "v.bin", dest = dst)
        TransferEngine(store, Provider(local), { TransferSettings(verifyChecksum = true) }, { ConflictDecision(ConflictAction.SKIP) }).runJob(id)
        assertEquals(JobState.COMPLETED, store.getJob(id)!!.state)
    }

    @Test fun interruptedJobsBecomeQueuedAgain() = runBlocking {
        val store = InMemoryTransferStore()
        val id = store.createJob(TransferJob(title = "t", mode = TransferMode.COPY, srcFsId = "l", srcParentId = "", destFsId = "l", destDirId = "", destLabel = "", policy = ConflictPolicy.ASK, state = JobState.RUNNING, createdAt = 0), emptyList())
        assertEquals(1, store.resetInterrupted()); assertEquals(JobState.QUEUED, store.getJob(id)!!.state)
    }
}
