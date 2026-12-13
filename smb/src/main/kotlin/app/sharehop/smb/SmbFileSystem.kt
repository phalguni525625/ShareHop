package app.sharehop.smb

import app.sharehop.core.fs.FileSystem
import app.sharehop.core.fs.FsCapabilities
import app.sharehop.core.fs.PartFiles
import app.sharehop.core.fs.PathSafety
import app.sharehop.core.fs.WriteSession
import app.sharehop.core.model.FsEntry
import app.sharehop.core.model.FsException
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import com.hierynomus.smbj.share.File as SmbFile

/**
 * SMB2/SMB3 file system over SMBJ. ALL SMBJ API usage in the project lives in this package.
 *
 * API usage was checked against the SMBJ 0.13.0 and 0.15.0 sources (compiled with javac and inspected with javap,
 * see docs/SMB_ANDROID_VERIFICATION.md) and exercised against Samba 4.19 on the JVM. It has NOT been run on Android.
 *
 * Entry ids are share-relative paths with '/' separators ("" is the share root).
 *
 * Threading: one Connection/Session/DiskShare is shared by all callers; every open file/stream has its own SMBJ
 * handle. SMBJ documents no thread-safety guarantee for this (its Connection serialises sends with a lock and Session
 * guards its nested-session map). Reconnection is serialised by [lock]. Concurrency is bounded by the transfer engine
 * (1-8 workers). A multi-threaded stress test lives in SmbIntegrationTest; treat it as evidence, not proof.
 * All SMBJ calls here are blocking and are made from IO dispatchers (this class's own, or the engine's streaming one).
 *
 * Write protocol: data goes to "<name>.sharehop-part" (DELETE access requested) and is renamed onto the final name on
 * commit(); abort() removes the partial file unless asked to keep it for resume.
 */
class SmbFileSystem(
    private val config: SmbServerConfig,
    private val credentials: SmbCredentials,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : FileSystem, AutoCloseable {

    override val capabilities = FsCapabilities(canResume = true, canMoveWithin = true)

    private val lock = Any()
    private var client: SMBClient? = null
    private var connection: Connection? = null
    private var session: Session? = null
    private var share: DiskShare? = null

    // ---- connection management -------------------------------------------------------------

    private fun smbPath(id: String) = id.trim('/').replace('/', '\\')

    private fun ensureShare(): DiskShare = synchronized(lock) {
        share?.takeIf { it.isConnected }?.let { return it }
        closeLocked()
        val builder = SmbConfig.builder()
            .withMultiProtocolNegotiate(true)
            .withDialects(SMB2Dialect.SMB_3_1_1, SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_0, SMB2Dialect.SMB_2_1, SMB2Dialect.SMB_2_0_2)
            .withTimeout(config.connectTimeoutSeconds, TimeUnit.SECONDS)
            .withSoTimeout(config.connectTimeoutSeconds, TimeUnit.SECONDS)
        if (config.requireEncryption) builder.withEncryptData(true)
        val c = SMBClient(builder.build())
        try {
            val conn = c.connect(config.host, config.port)
            val auth = if (config.isGuest) AuthenticationContext.guest()
            else AuthenticationContext(config.username, credentials.password, config.domain ?: "")
            val sess = conn.authenticate(auth)
            val s = sess.connectShare(config.share) as? DiskShare
                ?: throw FsException.Unsupported("${config.share} is not a file share")
            client = c; connection = conn; session = sess; share = s
            return s
        } catch (t: Throwable) {
            try { c.close() } catch (_: Throwable) {}
            throw t
        }
    }

    private fun closeLocked() {
        try { share?.close() } catch (_: Throwable) {}
        try { session?.close() } catch (_: Throwable) {}
        try { connection?.close() } catch (_: Throwable) {}
        try { client?.close() } catch (_: Throwable) {}
        share = null; session = null; connection = null; client = null
    }

    override fun close() = synchronized(lock) { closeLocked() }

    private fun map(t: Throwable, what: String) = SmbErrorMapper.map(t, config.host, what)

    /** Runs a short, idempotent operation; reconnects once if the connection dropped. Cancellation is never swallowed. */
    private suspend fun <T> withShare(what: String, block: (DiskShare) -> T): T = withContext(io) {
        try {
            block(ensureShare())
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val fe = map(t, what)
            if (!SmbErrorMapper.isConnectionProblem(fe)) throw fe
            synchronized(lock) { closeLocked() }
            try { block(ensureShare()) } catch (e: CancellationException) { throw e } catch (t2: Throwable) { throw map(t2, what) }
        }
    }

    /** Verifies host, credentials and share. Throws a mapped [FsException] describing the first failure. */
    suspend fun testConnection() { withShare(config.share) { it.list("") } }

    // ---- metadata --------------------------------------------------------------------------

    private fun attrsToEntry(path: String, name: String, attrs: Long, size: Long, mtime: Long): FsEntry {
        val dir = attrs and ATTR_DIRECTORY != 0L
        return FsEntry(
            id = path, name = name, isDirectory = dir, size = if (dir) -1 else size, modifiedMillis = mtime,
            isHidden = attrs and ATTR_HIDDEN != 0L || name.startsWith("."), isSymlink = attrs and ATTR_REPARSE_POINT != 0L,
            canWrite = attrs and ATTR_READONLY == 0L,
        )
    }

    override suspend fun stat(id: String): FsEntry? {
        val path = id.trim('/')
        if (path.isEmpty()) return FsEntry("", config.share, true)
        return try {
            withShare(path) { s ->
                val info = s.getFileInformation(smbPath(path))
                attrsToEntry(
                    path, path.substringAfterLast('/'), info.basicInformation.fileAttributes,
                    info.standardInformation.endOfFile, info.basicInformation.lastWriteTime.toEpochMillis(),
                )
            }
        } catch (_: FsException.NotFound) { null }
    }

    override fun listFlow(dirId: String): Flow<List<FsEntry>> = flow {
        val dir = dirId.trim('/')
        val all = withShare(dir.ifEmpty { config.share }) { s ->
            s.list(smbPath(dir)).filter { it.fileName != "." && it.fileName != ".." }.map {
                attrsToEntry(PathSafety.join(dir, it.fileName), it.fileName, it.fileAttributes, it.endOfFile, it.lastWriteTime.toEpochMillis())
            }
        }
        for (chunk in all.chunked(CHUNK)) emit(chunk)
    }

    override suspend fun findChild(dirId: String, name: String): FsEntry? {
        if (!PathSafety.isSafeName(name)) throw FsException.InvalidName(name)
        return stat(PathSafety.join(dirId.trim('/'), name))
    }

    // ---- streaming -------------------------------------------------------------------------

    private fun open(share: DiskShare, path: String, access: Set<AccessMask>, disposition: SMB2CreateDisposition, sharing: Set<SMB2ShareAccess>): SmbFile =
        share.openFile(
            smbPath(path), EnumSet.copyOf(access), EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
            EnumSet.copyOf(sharing), disposition, EnumSet.noneOf(SMB2CreateOptions::class.java),
        )

    override suspend fun openRead(id: String, offset: Long): InputStream = withContext(io) {
        val path = id.trim('/')
        try {
            val file = open(ensureShare(), path, setOf(AccessMask.GENERIC_READ), SMB2CreateDisposition.FILE_OPEN, setOf(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE))
            SmbInputStream(file, offset, config.host)
        } catch (e: CancellationException) { throw e } catch (t: Throwable) { throw map(t, path) }
    }

    override suspend fun beginWrite(dirId: String, name: String, overwrite: Boolean, expectedSize: Long, resumeFrom: Long): WriteSession =
        withContext(io) {
            if (!PathSafety.isSafeName(name)) throw FsException.InvalidName(name)
            val dir = dirId.trim('/')
            val finalPath = PathSafety.join(dir, name)
            val partPath = PathSafety.join(dir, PartFiles.tempName(name))
            var file: SmbFile? = null
            try {
                val s = ensureShare()
                if (!overwrite && s.fileExists(smbPath(finalPath))) throw FsException.AlreadyExists(name)
                val access = setOf(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE, AccessMask.DELETE)
                var start = 0L
                if (resumeFrom > 0 && s.fileExists(smbPath(partPath))) {
                    val partSize = s.getFileInformation(smbPath(partPath)).standardInformation.endOfFile
                    start = minOf(partSize, resumeFrom)
                    if (start > 0) {
                        file = open(s, partPath, access, SMB2CreateDisposition.FILE_OPEN, setOf(SMB2ShareAccess.FILE_SHARE_READ))
                        if (partSize > start) file.setLength(start)          // drop bytes beyond what the engine recorded
                    }
                }
                if (file == null) {
                    start = 0
                    file = open(s, partPath, access, SMB2CreateDisposition.FILE_OVERWRITE_IF, setOf(SMB2ShareAccess.FILE_SHARE_READ))
                }
                SmbWriteSession(file, partPath, finalPath, overwrite, start)
            } catch (e: Throwable) {
                try { file?.close() } catch (_: Throwable) {}              // never leak a handle (which would block the next attempt)
                if (e is CancellationException) throw e
                throw map(e, name)
            }
        }

    private inner class SmbWriteSession(
        private val file: SmbFile, private val partPath: String, private val finalPath: String,
        private val overwrite: Boolean, override val startOffset: Long,
    ) : WriteSession {
        @Volatile private var closed = false
        override val output: OutputStream = SmbOutputStream(file, startOffset, config.host)

        override suspend fun commit(): FsEntry = withContext(io) {
            try {
                // Needs the DELETE access requested in beginWrite. replaceIfExist mirrors [overwrite]; the server swaps the names.
                file.rename(smbPath(finalPath), overwrite)
                closeFile()
                stat(finalPath) ?: throw FsException.Io("destination missing after commit")
            } catch (e: CancellationException) { throw e } catch (t: Throwable) { throw map(t, finalPath.substringAfterLast('/')) }
        }

        override suspend fun abort(keepPartial: Boolean) = withContext(io) {
            closeFile()
            if (!keepPartial) try { ensureShare().rm(smbPath(partPath)) } catch (_: Throwable) {}
            Unit
        }

        private fun closeFile() { if (!closed) { closed = true; try { file.close() } catch (_: Throwable) {} } }
    }

    override suspend fun discardPartial(dirId: String, name: String) {
        if (!PathSafety.isSafeName(name)) return
        val part = PathSafety.join(dirId.trim('/'), PartFiles.tempName(name))
        try { withShare(part) { s -> if (s.fileExists(smbPath(part))) s.rm(smbPath(part)) } } catch (_: FsException) {}
    }

    // ---- mutations -------------------------------------------------------------------------

    override suspend fun createDirectory(parentId: String, name: String): FsEntry {
        if (!PathSafety.isSafeName(name)) throw FsException.InvalidName(name)
        val path = PathSafety.join(parentId.trim('/'), name)
        withShare(path) { s ->
            val p = smbPath(path)
            if (s.folderExists(p)) return@withShare
            if (s.fileExists(p)) throw FsException.AlreadyExists(name)
            s.mkdir(p)
        }
        return stat(path) ?: throw FsException.Io("folder missing after creation")
    }

    override suspend fun delete(id: String) {
        val path = id.trim('/')
        if (path.isEmpty()) throw FsException.AccessDenied("share root")
        withShare(path) { s ->
            val p = smbPath(path)
            if (s.folderExists(p)) s.rmdir(p, true) else s.rm(p)
        }
    }

    private fun renameTo(s: DiskShare, from: String, to: String, replace: Boolean) {
        // DiskShare.open() hands these sets straight to the server request, so pass real (non-null) sets.
        val entry = s.open(
            smbPath(from), EnumSet.of(AccessMask.DELETE), EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
            EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE, SMB2ShareAccess.FILE_SHARE_DELETE),
            SMB2CreateDisposition.FILE_OPEN, EnumSet.noneOf(SMB2CreateOptions::class.java),
        )
        try { entry.rename(smbPath(to), replace) } finally { try { entry.close() } catch (_: Throwable) {} }
    }

    override suspend fun rename(id: String, newName: String): FsEntry {
        if (!PathSafety.isSafeName(newName)) throw FsException.InvalidName(newName)
        val from = id.trim('/')
        val to = PathSafety.join(PathSafety.parentOf(from), newName)
        withShare(from) { renameTo(it, from, to, false) }
        return stat(to) ?: throw FsException.Io("entry missing after rename")
    }

    override suspend fun moveWithin(id: String, sourceParentId: String, destDirId: String, newName: String): FsEntry? {
        if (!PathSafety.isSafeName(newName)) return null
        val from = id.trim('/')
        val to = PathSafety.join(destDirId.trim('/'), newName)
        return try {
            withShare(from) { renameTo(it, from, to, false) }
            stat(to)
        } catch (_: FsException.AlreadyExists) { null } catch (_: FsException.Io) { null }
    }

    override suspend fun freeSpace(dirId: String): Long? =
        try { withShare(config.share) { it.shareInformation.freeSpace } } catch (_: FsException) { null }

    override fun displayPath(id: String) = "smb://${config.host}/${config.share}/${id.trim('/')}".trimEnd('/')

    private class SmbInputStream(private val file: SmbFile, start: Long, private val host: String) : InputStream() {
        private var pos = start
        override fun read(): Int { val b = ByteArray(1); val n = read(b, 0, 1); return if (n < 0) -1 else b[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            try {
                val n = file.read(b, pos, off, len)        // returns -1 at end of file
                if (n > 0) pos += n
                return n
            } catch (t: Throwable) { throw SmbErrorMapper.map(t, host, "read") }
        }
        override fun close() { try { file.close() } catch (_: Throwable) {} }
    }

    private class SmbOutputStream(private val file: SmbFile, start: Long, private val host: String) : OutputStream() {
        private var pos = start
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            val written = try { file.write(b, pos, off, len) } catch (t: Throwable) { throw SmbErrorMapper.map(t, host, "write") }
            if (written != len.toLong()) throw FsException.Io("short write ($written of $len bytes)")   // never report success for a partial write
            pos += len
        }
        override fun close() { /* the session closes the handle in commit()/abort() */ }
    }

    companion object {
        private const val CHUNK = 500
        private const val ATTR_READONLY = 0x1L
        private const val ATTR_HIDDEN = 0x2L
        private const val ATTR_DIRECTORY = 0x10L
        private const val ATTR_REPARSE_POINT = 0x400L
    }
}
