package app.sharehop.core.zip

import app.sharehop.core.fs.FileSystem
import app.sharehop.core.fs.Names
import app.sharehop.core.fs.PathSafety
import app.sharehop.core.fs.list
import app.sharehop.core.model.FsEntry
import app.sharehop.core.model.FsException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Streaming ZIP helpers that work across any [FileSystem] pair. */
object ZipOps {
    const val DEFAULT_MAX_BYTES = 64L * 1024 * 1024 * 1024
    const val DEFAULT_MAX_ENTRIES = 200_000

    /** Creates [zipName] (made unique if taken) in [destDirId] from [roots]. Symlinks are skipped. */
    suspend fun createZip(
        source: FileSystem, roots: List<FsEntry>, dest: FileSystem, destDirId: String, zipName: String,
        bufferSize: Int = 64 * 1024, onBytes: (Long) -> Unit = {}, io: CoroutineDispatcher = Dispatchers.IO,
    ): FsEntry = withContext(io) {
        val name = Names.uniqueName(zipName) { dest.findChild(destDirId, it) != null }
        val session = dest.beginWrite(destDirId, name, overwrite = false, expectedSize = -1)
        try {
            ZipOutputStream(session.output.buffered(bufferSize)).use { zos ->
                val buf = ByteArray(bufferSize)
                suspend fun add(e: FsEntry, prefix: String) {
                    currentCoroutineContext().ensureActive()
                    if (e.isSymlink || !PathSafety.isSafeName(e.name)) return
                    val path = prefix + e.name
                    if (e.isDirectory) {
                        zos.putNextEntry(ZipEntry("$path/")); zos.closeEntry()
                        for (c in source.list(e.id)) add(c, "$path/")
                    } else {
                        zos.putNextEntry(ZipEntry(path))
                        source.openRead(e.id).use { input ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf); if (n < 0) break
                                zos.write(buf, 0, n); onBytes(n.toLong())
                            }
                        }
                        zos.closeEntry()
                    }
                }
                for (r in roots) add(r, "")
            }
            session.commit()
        } catch (t: Throwable) {
            session.abort(false)
            throw t
        }
    }

    /**
     * Extracts [zip] into a new folder inside [destDirId]. Rejects unsafe entry names (zip-slip) and
     * enforces entry-count and total-size limits against zip bombs. Existing files are never overwritten.
     * Returns the created root folder.
     */
    suspend fun extractZip(
        source: FileSystem, zip: FsEntry, dest: FileSystem, destDirId: String,
        bufferSize: Int = 64 * 1024, maxBytes: Long = DEFAULT_MAX_BYTES, maxEntries: Int = DEFAULT_MAX_ENTRIES,
        onBytes: (Long) -> Unit = {}, io: CoroutineDispatcher = Dispatchers.IO,
    ): FsEntry = withContext(io) {
        val folderName = Names.uniqueName(zip.name.substringBeforeLast('.', zip.name).ifEmpty { "extracted" }) { dest.findChild(destDirId, it) != null }
        val root = dest.createDirectory(destDirId, folderName)
        val dirs = HashMap<String, String>().apply { put("", root.id) }
        suspend fun dirFor(segs: List<String>): String {
            var acc = ""; var cur = root.id
            for (s in segs) {
                acc = PathSafety.join(acc, s)
                cur = dirs[acc] ?: dest.createDirectory(cur, s).id.also { dirs[acc] = it }
            }
            return cur
        }
        var total = 0L; var count = 0
        val buf = ByteArray(bufferSize)
        ZipInputStream(source.openRead(zip.id).buffered(bufferSize)).use { zis ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val e = zis.nextEntry ?: break
                if (++count > maxEntries) throw FsException.Unsupported("archive has too many entries")
                val segs = PathSafety.safeRelativeSegments(e.name) ?: throw FsException.InvalidName("unsafe archive entry")
                if (e.isDirectory) { dirFor(segs); continue }
                val parent = dirFor(segs.dropLast(1))
                val fileName = Names.uniqueName(segs.last()) { dest.findChild(parent, it) != null }
                val session = dest.beginWrite(parent, fileName, overwrite = false, expectedSize = e.size)
                try {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = zis.read(buf); if (n < 0) break
                        total += n
                        if (total > maxBytes) throw FsException.Unsupported("archive expands beyond the size limit")
                        session.output.write(buf, 0, n); onBytes(n.toLong())
                    }
                    session.commit()
                } catch (t: Throwable) { session.abort(false); throw t }
            }
        }
        root
    }
}
