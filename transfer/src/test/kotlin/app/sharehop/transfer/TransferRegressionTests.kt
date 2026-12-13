package app.sharehop.transfer

import app.sharehop.core.fs.FileSystem
import app.sharehop.core.fs.FileSystemProvider
import app.sharehop.core.fs.JavaFileSystem
import app.sharehop.core.fs.WriteSession
import app.sharehop.core.model.FsEntry
import app.sharehop.core.model.FsException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Regression tests for transfer accounting (P2) and streaming I/O (P3). */
class TransferRegressionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val local = JavaFileSystem()
    private class Provider(val fs: FileSystem) : FileSystemProvider { override suspend fun get(fsId: String) = fs }

    private fun engine(store: TransferStore, fs: FileSystem, buf: Int = 64 * 1024, conc: Int = 2, io: CoroutineDispatcher = Dispatchers.IO,
                       handler: ConflictHandler = ConflictHandler { ConflictDecision(ConflictAction.SKIP) }) =
        TransferEngine(store, Provider(fs), { TransferSettings(conc, buf) }, handler, retry = RetryPolicy(3, 1, 5), io = io, progressIntervalMs = 10)

    private suspend fun enqueue(store: TransferStore, src: File, vararg names: String, dest: File, policy: ConflictPolicy = ConflictPolicy.RENAME, mode: TransferMode = TransferMode.COPY) =
        store.createJob(
            TransferJob(title = "t", mode = mode, srcFsId = "l", srcParentId = src.absolutePath, destFsId = "l", destDirId = dest.absolutePath, destLabel = "d", policy = policy, createdAt = 0),
            names.mapIndexed { i, n -> SourceSpec(i, File(src, n).absolutePath, n, File(src, n).isDirectory) },
        )

    private fun bytes(n: Int, seed: Int = 7) = ByteArray(n) { (it * 31 + seed).toByte() }

    /** Throttles reads so a job can be paused mid-file. */
    private fun throttled(sleepMs: Long) = object : FileSystem by local {
        override suspend fun openRead(id: String, offset: Long): InputStream {
            val inner = local.openRead(id, offset)
            return object : InputStream() {
                override fun read() = inner.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int { Thread.sleep(sleepMs); return inner.read(b, off, len) }
                override fun close() = inner.close()
            }
        }
    }

    private fun failingDirs(vararg names: String) = object : FileSystem by local {
        override suspend fun createDirectory(parentId: String, name: String): FsEntry {
            if (name in names) throw FsException.AccessDenied(name)
            return local.createDirectory(parentId, name)
        }
    }

    // ---------------- P2: accounting ----------------

    @Test fun emptyDirectoryFailureIsInTheSummaryAndFinalStateAndDoesNotTouchFileCounts() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "good").mkdirs(); File(src, "good/a.txt").writeText("a"); File(src, "good/b.txt").writeText("bb")
        File(src, "locked").mkdirs()                      // empty directory that cannot be created at the destination
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "good", "locked", dest = dst)
        engine(store, failingDirs("locked")).runJob(id)

        val job = store.getJob(id)!!; val st = store.stats(id)
        assertEquals(JobState.COMPLETED_WITH_ERRORS, job.state)
        assertEquals(1, st.failedDirs); assertEquals(0, st.failedFiles)
        assertEquals(1, job.failedItems)
        assertTrue("summary must mention the folder: ${job.error}", job.error!!.contains("1 folder(s) failed") && job.error!!.contains("locked"))
        assertEquals("file counts untouched by the folder failure", 2, job.totalItems); assertEquals(2, job.doneItems)
        assertEquals(3L, job.totalBytes); assertEquals(3L, job.doneBytes)
        assertEquals(0, st.pendingFiles)
        assertEquals("bb", File(dst, "good/b.txt").readText())
    }

    @Test fun fileAndFolderFailuresAreCountedSeparately() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "ok.txt").writeText("ok"); File(src, "bad.txt").writeText("x"); File(src, "locked").mkdirs()
        val fs = object : FileSystem by failingDirs("locked") {
            override suspend fun beginWrite(dirId: String, name: String, overwrite: Boolean, expectedSize: Long, resumeFrom: Long): WriteSession {
                if (name == "bad.txt") throw FsException.AccessDenied(name)
                return local.beginWrite(dirId, name, overwrite, expectedSize, resumeFrom)
            }
        }
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "ok.txt", "bad.txt", "locked", dest = dst)
        engine(store, fs).runJob(id)
        val job = store.getJob(id)!!; val st = store.stats(id)
        assertEquals(JobState.COMPLETED_WITH_ERRORS, job.state)
        assertEquals(1, st.failedFiles); assertEquals(1, st.failedDirs); assertEquals(2, job.failedItems)
        assertTrue(job.error!!, job.error!!.startsWith("1 file(s) and 1 folder(s) failed"))
        assertEquals(1, job.totalItems); assertEquals(1, job.doneItems)        // only the file that can succeed counts as a file
        assertEquals(2L, job.totalBytes); assertEquals(2L, job.doneBytes)
    }

    @Test fun completedSkippedFailedAndPendingCountsStayConsistent() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        listOf("a", "b", "c", "d").forEach { File(src, it).writeText("data-$it") }
        File(dst, "a").writeText("existing"); File(dst, "b").writeText("existing")
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "a", "b", "c", "d", dest = dst, policy = ConflictPolicy.SKIP)
        engine(store, local).runJob(id)
        val job = store.getJob(id)!!; val st = store.stats(id)
        assertEquals(JobState.COMPLETED, job.state)
        assertEquals(2, st.skippedFiles); assertEquals(2, st.doneFiles); assertEquals(0, st.failedTotal)
        assertEquals(st.totalFiles, st.doneFiles); assertEquals(0, st.pendingFiles)
        assertEquals(2, job.skippedItems); assertEquals(2, job.totalItems); assertEquals(2, job.doneItems)
        assertEquals("existing", File(dst, "a").readText())
        assertNull(job.error)
    }

    @Test fun retryingFailedFoldersAfterTheCauseIsFixedCompletesTheJob() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "locked").mkdirs(); File(src, "locked/x.txt").writeText("x")
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "locked", dest = dst)
        engine(store, failingDirs("locked")).runJob(id)
        assertEquals(JobState.COMPLETED_WITH_ERRORS, store.getJob(id)!!.state)
        assertTrue(store.stats(id).failedDirs >= 1)
        assertTrue(store.resetFailedItems(id) >= 1)
        engine(store, local).runJob(id)
        assertEquals(JobState.COMPLETED, store.getJob(id)!!.state)
        assertEquals("x", File(dst, "locked/x.txt").readText()); assertEquals(0, store.stats(id).failedTotal)
    }

    @Test fun recoveredTransferDoesNotDoubleCountPersistedBytes() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        val data = bytes(1_500_000); File(src, "big.bin").writeBytes(data)
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "big.bin", dest = dst)

        val first = engine(store, throttled(2), buf = 1024)
        val run1 = launch(Dispatchers.Default) { first.runJob(id) }
        delay(700); first.pause(id); withTimeout(5_000) { run1.join() }
        assertEquals(JobState.PAUSED, store.getJob(id)!!.state)
        val partial = store.itemsPage(id, 0, 10).single { !it.isDirectory }.bytesDone
        assertTrue("partial progress must be persisted, was $partial", partial > 0)

        // "process restart": a new engine, same store
        store.updateJob(store.getJob(id)!!.copy(state = JobState.QUEUED))
        val second = engine(store, throttled(1), buf = 4096)
        val samples = CopyOnWriteArrayList<JobProgress>()
        val collector = launch(Dispatchers.Default) { second.progress.collect { m -> m[id]?.let { samples += it } } }
        second.runJob(id); delay(100); collector.cancel()

        val job = store.getJob(id)!!
        assertEquals(JobState.COMPLETED, job.state)
        assertEquals(data.size.toLong(), job.doneBytes); assertEquals(data.size.toLong(), job.totalBytes)
        assertArrayEquals(data, File(dst, "big.bin").readBytes())
        assertTrue("sampled progress must never exceed the total: $samples", samples.all { it.doneBytes in 0..it.totalBytes })
        assertTrue("first sample after recovery must start from the persisted bytes", samples.isEmpty() || samples.first().doneBytes >= partial)
    }

    @Test fun sourceChangedAfterPartialTransferCorrectsTheAggregate() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        val f = File(src, "big.bin"); f.writeBytes(bytes(1_500_000))
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "big.bin", dest = dst)
        val first = engine(store, throttled(2), buf = 1024)
        val run1 = launch(Dispatchers.Default) { first.runJob(id) }
        delay(700); first.pause(id); withTimeout(5_000) { run1.join() }
        assertTrue(store.itemsPage(id, 0, 10).single { !it.isDirectory }.bytesDone > 0)

        val newData = bytes(900_000, seed = 99)                  // different size and content
        f.writeBytes(newData); f.setLastModified(f.lastModified() + 60_000)

        store.updateJob(store.getJob(id)!!.copy(state = JobState.QUEUED))
        val second = engine(store, throttled(1), buf = 4096)
        val samples = CopyOnWriteArrayList<JobProgress>()
        val collector = launch(Dispatchers.Default) { second.progress.collect { m -> m[id]?.let { samples += it } } }
        second.runJob(id); delay(100); collector.cancel()

        val job = store.getJob(id)!!
        assertEquals(JobState.COMPLETED, job.state)
        assertArrayEquals("destination must contain the NEW source content", newData, File(dst, "big.bin").readBytes())
        assertEquals(newData.size.toLong(), job.totalBytes); assertEquals(newData.size.toLong(), job.doneBytes)
        assertTrue("aggregate must not exceed total after the source changed: $samples", samples.all { it.doneBytes in 0..it.totalBytes })
    }

    @Test fun itemThatFailsAfterBeingRecoveredDoesNotLeaveStaleBytesInTheAggregate() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "big.bin").writeBytes(bytes(1_500_000)); File(src, "small.bin").writeBytes(bytes(300_000, 3))
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "big.bin", "small.bin", dest = dst)
        val first = engine(store, throttled(2), buf = 1024, conc = 1)
        val run1 = launch(Dispatchers.Default) { first.runJob(id) }
        delay(700); first.pause(id); withTimeout(5_000) { run1.join() }
        assertTrue(store.itemsPage(id, 0, 10).first { it.name == "big.bin" }.bytesDone > 0)

        File(src, "big.bin").delete()                              // the partially transferred source disappears
        store.updateJob(store.getJob(id)!!.copy(state = JobState.QUEUED))
        val second = engine(store, throttled(1), buf = 4096, conc = 1)
        val samples = CopyOnWriteArrayList<JobProgress>()
        val collector = launch(Dispatchers.Default) { second.progress.collect { m -> m[id]?.let { samples += it } } }
        second.runJob(id); delay(50); collector.cancel()

        val job = store.getJob(id)!!
        assertEquals(JobState.COMPLETED_WITH_ERRORS, job.state)
        assertEquals(1, store.stats(id).failedFiles)
        assertEquals(300_000L, job.totalBytes); assertEquals(300_000L, job.doneBytes)   // only the surviving file counts
        assertEquals(1, job.totalItems); assertEquals(1, job.doneItems)
        assertTrue("need live samples to check the aggregate, got ${samples.size}", samples.size >= 3)
        // Samples taken before the failed item was dropped legitimately still include it; the invariant must hold throughout,
        // and once it is dropped (total shrinks to the surviving file) its stale persisted bytes must be gone too.
        assertTrue("aggregate must never exceed the total: $samples", samples.all { it.doneBytes in 0..it.totalBytes })
        assertTrue("expected samples after the failed item was dropped: $samples", samples.any { it.totalBytes == 300_000L })
        assertTrue(dst.listFiles()!!.none { it.name.contains("sharehop-part") })
    }

    @Test fun folderFailureNeverChangesLiveFileProgress() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "empty").mkdirs(); File(src, "big.bin").writeBytes(bytes(600_000))
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "empty", "big.bin", dest = dst)
        val fs = object : FileSystem by failingDirs("empty") {
            override suspend fun openRead(id: String, offset: Long) = throttled(1).openRead(id, offset)
        }
        val eng = engine(store, fs, buf = 4096, conc = 1)
        val samples = CopyOnWriteArrayList<JobProgress>()
        val collector = launch(Dispatchers.Default) { eng.progress.collect { m -> m[id]?.let { samples += it } } }
        eng.runJob(id); delay(50); collector.cancel()
        assertEquals(JobState.COMPLETED_WITH_ERRORS, store.getJob(id)!!.state)
        assertTrue("need live samples, got ${samples.size}", samples.size >= 3)
        assertTrue("a failed folder must not alter file totals: $samples", samples.all { it.totalItems == 1 && it.totalBytes == 600_000L && it.doneItems <= it.totalItems })
    }

    @Test fun permanentlyFailedFileLeavesNoPartialFileBehind() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "x.bin").writeBytes(bytes(400_000))
        var calls = 0
        val fs = object : FileSystem by local {
            override suspend fun beginWrite(dirId: String, name: String, overwrite: Boolean, expectedSize: Long, resumeFrom: Long): WriteSession {
                val s = local.beginWrite(dirId, name, overwrite, expectedSize, resumeFrom); calls++
                var n = 0L
                return object : WriteSession by s {
                    override val output = object : OutputStream() {
                        override fun write(b: Int) = s.output.write(b)
                        override fun write(b: ByteArray, off: Int, len: Int) { n += len; if (n > 100_000) throw FsException.Disconnected(); s.output.write(b, off, len) }
                        override fun close() = s.output.close()
                    }
                }
            }
        }
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "x.bin", dest = dst)
        engine(store, fs).runJob(id)                               // always disconnects -> retries exhausted
        assertEquals(JobState.COMPLETED_WITH_ERRORS, store.getJob(id)!!.state)
        assertEquals(3, calls)
        assertTrue("no partial or final file may remain", dst.listFiles()!!.isEmpty())
    }

    @Test fun trackerHandlesUnknownSizesAndDroppedResumedItems() {
        val t = ProgressTracker(totalBytes = 1000, totalFiles = 2, doneBytes = 300, doneFiles = 0, clock = { 0 })
        // item 1 was resumed with 300 persisted bytes but fails before reporting any progress in this run
        t.itemDropped(1, size = 600, persistedBytes = 300)
        val p = t.sample()
        assertEquals(0L, p.doneBytes); assertEquals(400L, p.totalBytes); assertEquals(1, p.totalItems)
        t.adjustTotal(500)                                         // unknown (-1) size becoming known must not double count
        assertEquals(900L, t.sample().totalBytes)
    }

    @Test fun progressFlushNeverOverwritesAConcurrentStateChange() = runBlocking {
        val store = InMemoryTransferStore()
        val id = store.createJob(TransferJob(title = "t", mode = TransferMode.COPY, srcFsId = "l", srcParentId = "", destFsId = "l", destDirId = "", destLabel = "", policy = ConflictPolicy.ASK, createdAt = 0), emptyList())
        store.updateJob(store.getJob(id)!!.copy(state = JobState.PAUSED))
        store.updateProgress(id, 10, 20, 1, 2)
        val j = store.getJob(id)!!
        assertEquals(JobState.PAUSED, j.state); assertEquals(10L, j.doneBytes); assertEquals(2, j.totalItems)
    }

    // ---------------- P3: streaming I/O ----------------

    @Test fun blockingStreamIoRunsOnTheInjectedDispatcherInBoundedChunksWithBoundedParallelism() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        repeat(8) { File(src, "f$it.bin").writeBytes(bytes(200_000, it)) }
        File(src, "huge.bin").writeBytes(bytes(6 * 1024 * 1024))
        val threads = CopyOnWriteArrayList<String>(); var maxChunk = 0
        val open = AtomicInteger(); var maxOpen = 0
        val fs = object : FileSystem by local {
            override suspend fun openRead(id: String, offset: Long): InputStream {
                val inner = local.openRead(id, offset); val now = open.incrementAndGet(); synchronized(this) { maxOpen = maxOf(maxOpen, now) }
                return object : InputStream() {
                    override fun read() = inner.read()
                    override fun read(b: ByteArray, off: Int, len: Int): Int { threads += Thread.currentThread().name; synchronized(this@TransferRegressionTest) { maxChunk = maxOf(maxChunk, len) }; Thread.sleep(1); return inner.read(b, off, len) }
                    override fun close() { open.decrementAndGet(); inner.close() }
                }
            }
            override suspend fun beginWrite(dirId: String, name: String, overwrite: Boolean, expectedSize: Long, resumeFrom: Long): WriteSession {
                val s = local.beginWrite(dirId, name, overwrite, expectedSize, resumeFrom)
                return object : WriteSession by s {
                    override val output = object : OutputStream() {
                        override fun write(b: Int) = s.output.write(b)
                        override fun write(b: ByteArray, off: Int, len: Int) { threads += Thread.currentThread().name; synchronized(this@TransferRegressionTest) { maxChunk = maxOf(maxChunk, len) }; s.output.write(b, off, len) }
                        override fun close() = s.output.close()
                    }
                }
            }
        }
        val pool = Executors.newFixedThreadPool(4) { Thread(it, "test-io") }.asCoroutineDispatcher()
        try {
            val store = InMemoryTransferStore()
            val id = enqueue(store, src, *src.list()!!, dest = dst)
            engine(store, fs, buf = 8192, conc = 2, io = pool).runJob(id)
            assertEquals(JobState.COMPLETED, store.getJob(id)!!.state)
            assertTrue("every blocking read/write must run on the IO dispatcher, saw ${threads.toSet()}", threads.isNotEmpty() && threads.all { it.startsWith("test-io") })
            assertTrue("chunks must never exceed the configured buffer (no whole-file buffering): $maxChunk", maxChunk <= 8192)
            assertTrue("parallelism must stay bounded by the setting (2), saw $maxOpen", maxOpen in 1..2)
            assertEquals(File(src, "huge.bin").length(), File(dst, "huge.bin").length())
        } finally { pool.close() }
    }

    @Test fun cancelledJobLeavesNoPartialFilesEvenWhenDestinationResumes() = runBlocking {
        val src = tmp.newFolder("s"); val dst = tmp.newFolder("d")
        File(src, "big.bin").writeBytes(bytes(2_000_000))
        val store = InMemoryTransferStore()
        val id = enqueue(store, src, "big.bin", dest = dst)
        val eng = engine(store, throttled(2), buf = 1024)
        val run = launch(Dispatchers.Default) { eng.runJob(id) }
        delay(500); eng.cancel(id); withTimeout(5_000) { run.join() }
        assertEquals(JobState.CANCELLED, store.getJob(id)!!.state)
        assertTrue(dst.listFiles()!!.isEmpty())
    }
}
