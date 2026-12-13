package app.sharehop.smb

import app.sharehop.core.fs.FileSystem
import app.sharehop.core.fs.FileSystemProvider
import app.sharehop.core.fs.JavaFileSystem
import app.sharehop.core.fs.WriteSession
import app.sharehop.core.fs.list
import app.sharehop.core.model.FsException
import app.sharehop.transfer.ConflictAction
import app.sharehop.transfer.ConflictDecision
import app.sharehop.transfer.ConflictPolicy
import app.sharehop.transfer.InMemoryTransferStore
import app.sharehop.transfer.JobState
import app.sharehop.transfer.RetryPolicy
import app.sharehop.transfer.SourceSpec
import app.sharehop.transfer.TransferEngine
import app.sharehop.transfer.TransferJob
import app.sharehop.transfer.TransferMode
import app.sharehop.transfer.TransferSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList

class SmbErrorMapperTest {
    @Test fun statusCodesMapToTypedErrors() {
        assertTrue(SmbErrorMapper.mapStatus(0xC0000034L, "x") is FsException.NotFound)
        assertTrue(SmbErrorMapper.mapStatus(0xC0000022L, "x") is FsException.AccessDenied)
        assertTrue(SmbErrorMapper.mapStatus(0xC000006DL, "x") is FsException.AuthFailed)
        assertTrue(SmbErrorMapper.mapStatus(0xC000007FL, "x") is FsException.NoSpace)
        assertTrue(SmbErrorMapper.mapStatus(0xC00000CCL, "x") is FsException.BadShare)
        assertTrue(SmbErrorMapper.mapStatus(0xC0000035L, "x") is FsException.AlreadyExists)
        assertTrue(SmbErrorMapper.mapStatus(0xC000020CL, "x").retryable)
        assertFalse(SmbErrorMapper.mapStatus(0xC0000022L, "x").retryable)
    }
    @Test fun transportErrors() {
        assertTrue(SmbErrorMapper.mapTransport(UnknownHostException("h"), "h") is FsException.HostUnreachable)
        assertTrue(SmbErrorMapper.mapTransport(SocketTimeoutException(), "h").retryable)
        // SMBJ wraps socket failures; the cause chain decides
        val wrapped = com.hierynomus.protocol.transport.TransportException(UnknownHostException("nas.local"))
        assertTrue(SmbErrorMapper.map(wrapped, "nas.local", "x") is FsException.HostUnreachable)
        assertTrue(SmbErrorMapper.map(com.hierynomus.protocol.transport.TransportException("boom"), "h", "x") is FsException.Disconnected)
    }
    @Test fun apiExceptionsUseTheirStatusCode() {
        val e = com.hierynomus.mssmb2.SMBApiException(0xC0000022L, com.hierynomus.mssmb2.SMB2MessageCommandCode.SMB2_CREATE, "denied", null)
        assertTrue(SmbErrorMapper.map(e, "h", "file") is FsException.AccessDenied)
    }
    @Test fun coroutineCancellationIsNeverSwallowed() {
        try { SmbErrorMapper.map(CancellationException("stop"), "h", "x"); fail("must rethrow") } catch (_: CancellationException) {}
        try { SmbErrorMapper.mapTransport(CancellationException("stop"), "h"); fail("must rethrow") } catch (_: CancellationException) {}
    }
    @Test fun credentialsNeverPrint() {
        assertFalse(SmbCredentials("s3cret".toCharArray()).toString().contains("s3cret"))
    }
}

class SmbCryptoProbeTest {
    @Test fun everyAlgorithmSmbjRequestsIsAvailable() {
        val failed = SmbCryptoProbe.run().filter { !it.ok }
        assertTrue("unavailable crypto: $failed", failed.isEmpty())
    }
}

/**
 * Integration tests against a real SMB server (Samba). Skipped unless SMB_TEST_HOST is set; if SMB_TEST_REQUIRED=1
 * (CI) a missing server FAILS the run instead of silently skipping.
 * Env: SMB_TEST_HOST, SMB_TEST_PORT (445), SMB_TEST_SHARE, SMB_TEST_USER, SMB_TEST_PASS, SMB_TEST_RO_SHARE (optional read-only share).
 */
class SmbIntegrationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val host: String? = System.getenv("SMB_TEST_HOST")
    private val share = System.getenv("SMB_TEST_SHARE") ?: "test"
    private val user = System.getenv("SMB_TEST_USER") ?: "tester"
    private val pass = System.getenv("SMB_TEST_PASS") ?: "testpass"
    private val port = System.getenv("SMB_TEST_PORT")?.toInt() ?: 445

    private fun requireServer(): String {
        if (host == null) { if (System.getenv("SMB_TEST_REQUIRED") == "1") fail("SMB_TEST_REQUIRED=1 but SMB_TEST_HOST is not set"); assumeTrue("SMB_TEST_HOST not set", false) }
        return host!!
    }
    private fun newFs(sh: String = share, password: String = pass): SmbFileSystem =
        SmbFileSystem(SmbServerConfig(requireServer(), sh, port, null, user), SmbCredentials(password.toCharArray()))

    private suspend fun <T> inWorkDir(fs: SmbFileSystem, block: suspend (String) -> T): T {
        val d = fs.createDirectory("", "it-" + System.nanoTime())
        try { return block(d.id) } finally { runCatching { fs.delete(d.id) } }
    }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    private fun rnd(n: Int, seed: Long) = ByteArray(n).also { Random(seed).nextBytes(it) }
    private suspend fun put(fs: FileSystem, dir: String, name: String, data: ByteArray, overwrite: Boolean = false) {
        val s = fs.beginWrite(dir, name, overwrite, data.size.toLong()); s.output.write(data); s.commit()
    }
    private suspend fun get(fs: FileSystem, id: String): ByteArray = fs.openRead(id).use { it.readBytes() }

    @Test fun roundTripWithUnicodeResumeAndLargeFile() = runBlocking {
        newFs().use { fs ->
            fs.testConnection()
            inWorkDir(fs) { dir ->
                val folder = fs.createDirectory(dir, "Üñí cødé 日本")
                val data = rnd(48 * 1024 * 1024, 1)
                val s = fs.beginWrite(folder.id, "big file.bin", false, data.size.toLong())
                s.output.write(data, 0, data.size / 2); s.abort(keepPartial = true)               // simulate interruption
                val s2 = fs.beginWrite(folder.id, "big file.bin", false, data.size.toLong(), resumeFrom = data.size / 2L)
                assertEquals((data.size / 2).toLong(), s2.startOffset)
                s2.output.write(data, data.size / 2, data.size - data.size / 2); s2.commit()
                assertArrayEquals(sha(data), sha(get(fs, fs.findChild(folder.id, "big file.bin")!!.id)))
                assertEquals(listOf("big file.bin"), fs.list(folder.id).map { it.name })
                assertEquals("renamed.bin", fs.rename(fs.findChild(folder.id, "big file.bin")!!.id, "renamed.bin").name)
                try { fs.beginWrite(folder.id, "renamed.bin", false, 1); fail() } catch (_: FsException.AlreadyExists) {}
            }
        }
    }

    @Test fun overwriteIsAtomicOnTheServerAndAbortKeepsTheOldFile() = runBlocking {
        newFs().use { fs -> inWorkDir(fs) { dir ->
            put(fs, dir, "f.txt", "version 1".toByteArray())
            val s = fs.beginWrite(dir, "f.txt", true, 20); s.output.write("half-written".toByteArray())
            assertEquals("old content stays readable until commit", "version 1", String(get(fs, "$dir/f.txt")))
            s.abort(false)
            assertEquals("version 1", String(get(fs, "$dir/f.txt")))
            assertEquals("abort must remove the partial file", listOf("f.txt"), fs.list(dir).map { it.name })
            put(fs, dir, "f.txt", "version 2".toByteArray(), overwrite = true)
            assertEquals("version 2", String(get(fs, "$dir/f.txt")))
            assertEquals(listOf("f.txt"), fs.list(dir).map { it.name })
        } }
    }

    @Test fun discardPartialRemovesOnlyOurTemporaryFile() = runBlocking {
        newFs().use { fs -> inWorkDir(fs) { dir ->
            put(fs, dir, "f.txt", "final".toByteArray()); put(fs, dir, "f.txt.part", "users own file".toByteArray())
            val s = fs.beginWrite(dir, "f.txt", true, 10); s.output.write(ByteArray(5)); s.abort(keepPartial = true)
            assertTrue(fs.list(dir).any { it.name.contains("sharehop-part") })
            fs.discardPartial(dir, "f.txt")
            assertEquals(listOf("f.txt", "f.txt.part"), fs.list(dir).map { it.name }.sorted())
            assertEquals("users own file", String(get(fs, "$dir/f.txt.part")))
        } }
    }

    @Test fun renameAndServerSideMoveWorkForFilesAndFolders() = runBlocking {
        newFs().use { fs -> inWorkDir(fs) { dir ->
            val a = fs.createDirectory(dir, "a"); val b = fs.createDirectory(dir, "b")
            put(fs, a.id, "x.txt", "x".toByteArray())
            val renamed = fs.rename(a.id, "a2"); assertTrue(renamed.isDirectory)
            val moved = fs.moveWithin("${renamed.id}/x.txt", renamed.id, b.id, "x.txt")
            assertNotNull(moved); assertEquals("x", String(get(fs, "${b.id}/x.txt")))
            put(fs, renamed.id, "x.txt", "other".toByteArray())
            assertNull("moving onto an existing name must not replace it", fs.moveWithin("${renamed.id}/x.txt", renamed.id, b.id, "x.txt"))
            assertNotNull(fs.moveWithin(renamed.id, dir, b.id, "a2"))
            assertEquals(listOf("a2", "x.txt"), fs.list(b.id).map { it.name }.sorted())
        } }
    }

    @Test fun readOnlyShareRefusesWritesWithATypedError() = runBlocking {
        val ro = System.getenv("SMB_TEST_RO_SHARE"); assumeTrue("SMB_TEST_RO_SHARE not set", ro != null || requireServer().isEmpty())
        newFs(ro!!).use { fs ->
            fs.testConnection()
            assertTrue(fs.list("").isNotEmpty())
            val failures = listOf<suspend () -> Unit>(
                { fs.beginWrite("", "new.txt", false, 1).also { it.output.write(1); it.commit() } },
                { fs.createDirectory("", "newdir") },
                { fs.delete("hello.txt") },
            )
            for (f in failures) try { f(); fail("write to a read-only share must fail") } catch (e: FsException) { assertTrue("got $e", e is FsException.AccessDenied || e is FsException.ReadOnly) }
            assertTrue("hello.txt must survive", fs.stat("hello.txt") != null)
            assertTrue("no partial file may be left behind", fs.list("").none { it.name.contains("sharehop-part") })
        }
    }

    @Test fun wrongPasswordAndUnknownShareAreDistinguished() = runBlocking {
        newFs(password = "definitely-wrong").use { try { it.testConnection(); fail() } catch (_: FsException.AuthFailed) {} }
        newFs(sh = "no-such-share").use { try { it.testConnection(); fail() } catch (e: FsException) { assertTrue("got $e", e is FsException.BadShare) } }
    }

    @Test fun concurrentReadersWritersAndMetadataCallsOnOneSession() = runBlocking {
        newFs().use { fs -> inWorkDir(fs) { dir ->
            val payloads = (0 until 6).associate { "f$it.bin" to rnd(3 * 1024 * 1024 + it * 17, it.toLong()) }
            withTimeout(120_000) {
                payloads.map { (name, data) -> async(Dispatchers.IO) {
                    put(fs, dir, name, data)
                    repeat(5) { fs.list(dir); fs.stat("$dir/$name") }                       // metadata traffic mixed with data traffic
                    assertArrayEquals("$name corrupted under concurrency", sha(data), sha(get(fs, "$dir/$name")))
                } }.awaitAll()
            }
            assertEquals(payloads.keys, fs.list(dir).map { it.name }.toSet())
        } }
    }

    // -------- engine over a real SMB share --------

    private class Provider(val map: Map<String, FileSystem>) : FileSystemProvider { override suspend fun get(fsId: String) = map.getValue(fsId) }
    private fun engine(fsMap: Map<String, FileSystem>, store: InMemoryTransferStore, retry: RetryPolicy = RetryPolicy(5, 50, 200)) =
        TransferEngine(store, Provider(fsMap), { TransferSettings(2, 64 * 1024) }, { ConflictDecision(ConflictAction.SKIP) }, retry = retry)

    private suspend fun job(store: InMemoryTransferStore, mode: TransferMode, from: String, fromParent: String, to: String, toDir: String, vararg src: Pair<String, Boolean>, policy: ConflictPolicy = ConflictPolicy.RENAME) =
        store.createJob(
            TransferJob(title = "t", mode = mode, srcFsId = from, srcParentId = fromParent, destFsId = to, destDirId = toDir, destLabel = "d", policy = policy, createdAt = 0),
            src.mapIndexed { i, (id, dir) -> SourceSpec(i, id, id.substringAfterLast('/').substringAfterLast(File.separatorChar), dir) },
        )

    @Test fun phoneToShareAndBackPreservesTreeUnicodeAndEmptyFolders() = runBlocking {
        val local = JavaFileSystem()
        newFs().use { smb -> inWorkDir(smb) { dir ->
            val src = tmp.newFolder("src"); val back = tmp.newFolder("back")
            File(src, "Ünï cødé/sub").mkdirs(); File(src, "Ünï cødé/empty").mkdirs()
            val big = rnd(5 * 1024 * 1024, 5); File(src, "Ünï cødé/big.bin").writeBytes(big); File(src, "Ünï cødé/sub/日本.txt").writeText("こんにちは")
            val store = InMemoryTransferStore(); val fsMap = mapOf("l" to local, "s" to smb)
            val up = job(store, TransferMode.COPY, "l", src.absolutePath, "s", dir, File(src, "Ünï cødé").absolutePath to true)
            engine(fsMap, store).runJob(up)
            assertEquals(store.getJob(up)!!.error, JobState.COMPLETED, store.getJob(up)!!.state)
            assertTrue(smb.stat("$dir/Ünï cødé/empty")!!.isDirectory)
            assertTrue("no temporary files may remain on the server", smb.list("$dir/Ünï cødé").none { it.name.contains("sharehop-part") })
            val down = job(store, TransferMode.COPY, "s", dir, "l", back.absolutePath, "$dir/Ünï cødé" to true)
            engine(fsMap, store).runJob(down)
            assertEquals(JobState.COMPLETED, store.getJob(down)!!.state)
            assertArrayEquals(big, File(back, "Ünï cødé/big.bin").readBytes()); assertEquals("こんにちは", File(back, "Ünï cødé/sub/日本.txt").readText())
            assertTrue(File(back, "Ünï cødé/empty").isDirectory)
        } }
    }

    @Test fun cancelledUploadLeavesNothingOnTheServer() = runBlocking {
        val local = JavaFileSystem()
        val slow = object : FileSystem by local {
            override suspend fun openRead(id: String, offset: Long): InputStream {
                val i = local.openRead(id, offset)
                return object : InputStream() { override fun read() = i.read(); override fun read(b: ByteArray, o: Int, l: Int): Int { Thread.sleep(25); return i.read(b, o, l) }; override fun close() = i.close() }
            }
        }
        newFs().use { smb -> inWorkDir(smb) { dir ->
            val src = tmp.newFolder("s"); File(src, "big.bin").writeBytes(rnd(4 * 1024 * 1024, 2))
            val store = InMemoryTransferStore(); val eng = engine(mapOf("l" to slow, "s" to smb), store)
            val id = job(store, TransferMode.COPY, "l", src.absolutePath, "s", dir, File(src, "big.bin").absolutePath to false)
            val run = launch(Dispatchers.Default) { eng.runJob(id) }
            delay(500); eng.cancel(id); withTimeout(10_000) { run.join() }
            assertEquals(JobState.CANCELLED, store.getJob(id)!!.state)
            assertEquals("cancel must clean up the partial file", emptyList<String>(), smb.list(dir).map { it.name })
        } }
    }

    @Test fun droppedConnectionMidTransferReconnectsAndResumesFromThePartialFile() = runBlocking {
        val local = JavaFileSystem()
        val slow = object : FileSystem by local {
            override suspend fun openRead(id: String, offset: Long): InputStream {
                val i = local.openRead(id, offset)
                return object : InputStream() { override fun read() = i.read(); override fun read(b: ByteArray, o: Int, l: Int): Int { Thread.sleep(25); return i.read(b, o, l) }; override fun close() = i.close() }
            }
        }
        newFs().use { smb -> inWorkDir(smb) { dir ->
            val starts = CopyOnWriteArrayList<Long>()
            val recording = object : FileSystem by smb {
                override suspend fun beginWrite(dirId: String, name: String, overwrite: Boolean, expectedSize: Long, resumeFrom: Long): WriteSession =
                    smb.beginWrite(dirId, name, overwrite, expectedSize, resumeFrom).also { starts += it.startOffset }
            }
            val src = tmp.newFolder("s"); val data = rnd(6 * 1024 * 1024, 9); File(src, "big.bin").writeBytes(data)
            val store = InMemoryTransferStore(); val eng = engine(mapOf("l" to slow, "s" to recording), store)
            val id = job(store, TransferMode.COPY, "l", src.absolutePath, "s", dir, File(src, "big.bin").absolutePath to false)
            val run = launch(Dispatchers.Default) { eng.runJob(id) }
            delay(700); smb.close()                                   // sockets die like a Wi-Fi drop; the next call must reconnect
            withTimeout(60_000) { run.join() }
            assertEquals(store.getJob(id)!!.error, JobState.COMPLETED, store.getJob(id)!!.state)
            assertArrayEquals(sha(data), sha(get(smb, "$dir/big.bin")))
            assertTrue("a retry must resume from the partial file, starts=$starts", starts.size >= 2 && starts.last() > 0)
            assertEquals(listOf("big.bin"), smb.list(dir).map { it.name })
        } }
    }
}
