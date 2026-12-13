package app.sharehop.core.fs

import app.sharehop.core.model.FsEntry
import app.sharehop.core.model.FsException
import app.sharehop.core.model.toFsException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/** java.io/NIO backed file system. Used for app-private storage, tests and as reference implementation. */
class JavaFileSystem(private val io: CoroutineDispatcher = Dispatchers.IO) : FileSystem {
    override val capabilities = FsCapabilities(canResume = true, canMoveWithin = true)

    private fun toEntry(p: Path): FsEntry {
        val f = p.toFile()
        val link = Files.isSymbolicLink(p)
        val dir = !link && f.isDirectory
        return FsEntry(
            id = f.absolutePath, name = f.name, isDirectory = dir,
            size = if (dir) -1 else f.length(), modifiedMillis = f.lastModified(),
            isHidden = f.name.startsWith("."), isSymlink = link, canWrite = f.canWrite(),
        )
    }

    private inline fun <T> guard(block: () -> T): T = try { block() } catch (e: IOException) { throw e.toFsException() }

    override suspend fun stat(id: String): FsEntry? = withContext(io) {
        val p = Paths.get(id)
        if (Files.exists(p, LinkOption.NOFOLLOW_LINKS)) toEntry(p) else null
    }

    override fun listFlow(dirId: String): Flow<List<FsEntry>> = flow {
        val dir = Paths.get(dirId)
        if (!Files.isDirectory(dir)) throw FsException.NotFound(dirId)
        val buf = ArrayList<FsEntry>(CHUNK)
        guard {
            Files.newDirectoryStream(dir).use { ds ->
                for (p in ds) {
                    buf.add(toEntry(p))
                    if (buf.size >= CHUNK) { emit(ArrayList(buf)); buf.clear() }
                }
            }
        }
        if (buf.isNotEmpty()) emit(ArrayList(buf))
    }.flowOn(io)

    override suspend fun findChild(dirId: String, name: String): FsEntry? = withContext(io) {
        if (!PathSafety.isSafeName(name)) throw FsException.InvalidName(name)
        val p = Paths.get(dirId).resolve(name)
        if (Files.exists(p, LinkOption.NOFOLLOW_LINKS)) toEntry(p) else null
    }

    override suspend fun openRead(id: String, offset: Long): InputStream = withContext(io) {
        guard {
            val fis = FileInputStream(id)
            try { if (offset > 0) fis.channel.position(offset) } catch (e: IOException) { fis.close(); throw e }
            fis
        }
    }

    override suspend fun beginWrite(dirId: String, name: String, overwrite: Boolean, expectedSize: Long, resumeFrom: Long): WriteSession =
        withContext(io) {
            if (!PathSafety.isSafeName(name)) throw FsException.InvalidName(name)
            val dir = Paths.get(dirId)
            if (!Files.isDirectory(dir)) throw FsException.NotFound(dirId)
            val target = dir.resolve(name)
            val part = dir.resolve(PartFiles.tempName(name))
            if (!overwrite && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw FsException.AlreadyExists(name)
            guard {
                val raf = RandomAccessFile(part.toFile(), "rw")
                val start = if (resumeFrom > 0) minOf(raf.length(), resumeFrom) else 0L
                raf.setLength(start)
                raf.seek(start)
                JavaWriteSession(raf, part, target, overwrite, start)
            }
        }

    private inner class JavaWriteSession(
        private val raf: RandomAccessFile, private val part: Path, private val target: Path,
        private val overwrite: Boolean, override val startOffset: Long,
    ) : WriteSession {
        override val output: OutputStream = object : OutputStream() {
            override fun write(b: Int) = guard { raf.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) = guard { raf.write(b, off, len) }
            override fun close() { raf.close() }
        }

        override suspend fun commit(): FsEntry = withContext(io) {
            guard {
                raf.close()
                if (!overwrite && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw FsException.AlreadyExists(target.fileName.toString())
                try { Files.move(part, target, StandardCopyOption.ATOMIC_MOVE) }
                catch (_: AtomicMoveNotSupportedException) { Files.move(part, target, StandardCopyOption.REPLACE_EXISTING) }
                toEntry(target)
            }
        }

        override suspend fun abort(keepPartial: Boolean) = withContext(io) {
            try { raf.close() } catch (_: IOException) {}
            if (!keepPartial) try { Files.deleteIfExists(part) } catch (_: IOException) {}
            Unit
        }
    }

    override suspend fun createDirectory(parentId: String, name: String): FsEntry = withContext(io) {
        if (!PathSafety.isSafeName(name)) throw FsException.InvalidName(name)
        val p = Paths.get(parentId).resolve(name)
        guard {
            if (Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) throw FsException.AlreadyExists(name)
            } else Files.createDirectory(p)
            toEntry(p)
        }
    }

    override suspend fun delete(id: String) = withContext(io) { guard { deleteTree(Paths.get(id)) } }

    private fun deleteTree(p: Path) {
        if (!Files.isSymbolicLink(p) && Files.isDirectory(p)) Files.newDirectoryStream(p).use { ds -> for (c in ds) deleteTree(c) }
        Files.delete(p)
    }

    override suspend fun rename(id: String, newName: String): FsEntry = withContext(io) {
        if (!PathSafety.isSafeName(newName)) throw FsException.InvalidName(newName)
        val src = Paths.get(id)
        val dst = src.resolveSibling(newName)
        if (Files.exists(dst, LinkOption.NOFOLLOW_LINKS)) throw FsException.AlreadyExists(newName)
        guard { Files.move(src, dst); toEntry(dst) }
    }

    override suspend fun moveWithin(id: String, sourceParentId: String, destDirId: String, newName: String): FsEntry? = withContext(io) {
        if (!PathSafety.isSafeName(newName)) return@withContext null
        val dst = Paths.get(destDirId).resolve(newName)
        if (Files.exists(dst, LinkOption.NOFOLLOW_LINKS)) return@withContext null
        try { Files.move(Paths.get(id), dst, StandardCopyOption.ATOMIC_MOVE); toEntry(dst) }
        catch (_: AtomicMoveNotSupportedException) { null } catch (_: IOException) { null }
    }

    override suspend fun discardPartial(dirId: String, name: String) = withContext(io) {
        if (PathSafety.isSafeName(name)) try { Files.deleteIfExists(Paths.get(dirId).resolve(PartFiles.tempName(name))) } catch (_: IOException) {}
        Unit
    }

    override suspend fun freeSpace(dirId: String): Long? = withContext(io) { File(dirId).usableSpace }

    companion object { private const val CHUNK = 500 }
}
