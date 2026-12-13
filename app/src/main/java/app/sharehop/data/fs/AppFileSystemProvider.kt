package app.sharehop.data.fs

import app.sharehop.core.fs.FileSystem
import app.sharehop.core.fs.FileSystemProvider
import app.sharehop.core.model.FsException
import app.sharehop.data.servers.ServerRepository
import app.sharehop.smb.SmbFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Resolves "local" to the SAF file system and "smb:<id>" to a cached, lazily connected [SmbFileSystem]. */
@Singleton
class AppFileSystemProvider @Inject constructor(
    private val saf: SafFileSystem,
    private val servers: ServerRepository,
) : FileSystemProvider {
    private val smb = ConcurrentHashMap<Long, SmbFileSystem>()
    private val mutex = Mutex()

    override suspend fun get(fsId: String): FileSystem {
        if (fsId == FS_LOCAL) return saf
        val id = fsId.removePrefix("smb:").toLongOrNull() ?: throw FsException.Unsupported("unknown file system $fsId")
        smb[id]?.let { return it }
        return mutex.withLock {
            smb[id] ?: run {
                val server = servers.get(id) ?: throw FsException.NotFound("saved server")
                SmbFileSystem(server.toConfig(), servers.credentials(id)).also { smb[id] = it }
            }
        }
    }

    /** Call after a server was edited or deleted so the next use reconnects with fresh settings. */
    /** close() performs network I/O, so it runs on an IO dispatcher. */
    suspend fun invalidate(serverId: Long) { smb.remove(serverId)?.let { withContext(Dispatchers.IO) { it.close() } } }
}
