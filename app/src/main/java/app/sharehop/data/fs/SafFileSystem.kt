package app.sharehop.data.fs

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import app.sharehop.core.fs.DocumentProvider
import app.sharehop.core.fs.FileSystem
import app.sharehop.core.fs.FsCapabilities
import app.sharehop.core.fs.NewDocument
import app.sharehop.core.fs.PartFiles
import app.sharehop.core.fs.PathSafety
import app.sharehop.core.fs.StagedWrite
import app.sharehop.core.fs.WriteSession
import app.sharehop.core.model.FsEntry
import app.sharehop.core.model.FsException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Storage Access Framework file system. Entry ids are document URIs (as strings) of the form
 * content://authority/tree/<treeId>/document/<docId>. Only folders the user granted are reachable.
 *
 * Write safety (see core `StagedWrite` / `SafeReplace`, unit-tested on the JVM with a fake provider):
 *  - New files are written directly under their final name and deleted again on failure/cancel.
 *  - Overwriting is refused up front ("Nothing was changed") when the provider does not advertise rename support.
 *    Otherwise the new data goes to a temporary document and replaces the original in three steps
 *    (original -> backup, temp -> final, delete backup) with rollback. This is NOT atomic.
 *
 * Other limits: no resume (providers cannot reliably append), name lookup is a linear scan of the parent,
 * and a crash can leave a "*.sharehop-part-*" or "*.sharehop-old-*" document behind (original data is never lost).
 * All provider calls run on Dispatchers.IO; blocking stream I/O is executed by the caller (the engine's IO context).
 */
@Singleton
class SafFileSystem @Inject constructor(@ApplicationContext private val ctx: Context) : FileSystem {
    private val cr get() = ctx.contentResolver
    override val capabilities = FsCapabilities(canResume = false, canMoveWithin = true)

    private fun entry(base: Uri, c: android.database.Cursor): FsEntry {
        val docId = c.getString(0)
        val name = c.getString(1) ?: docId
        val mime = c.getString(2)
        val flags = c.getInt(5)
        val dir = mime == Document.MIME_TYPE_DIR
        return FsEntry(
            id = DocumentsContract.buildDocumentUriUsingTree(base, docId).toString(), name = name, isDirectory = dir,
            size = if (dir || c.isNull(3)) -1 else c.getLong(3), modifiedMillis = if (c.isNull(4)) 0 else c.getLong(4),
            mimeType = if (dir) null else mime, isHidden = name.startsWith("."),
            canWrite = flags and (Document.FLAG_SUPPORTS_WRITE or Document.FLAG_DIR_SUPPORTS_CREATE) != 0,
        )
    }

    private fun childrenUri(dir: Uri) = DocumentsContract.buildChildDocumentsUriUsingTree(dir, DocumentsContract.getDocumentId(dir))

    override suspend fun stat(id: String): FsEntry? = withContext(Dispatchers.IO) {
        val uri = Uri.parse(id)
        try {
            cr.query(uri, PROJECTION, null, null, null)?.use { c -> if (c.moveToFirst()) entry(uri, c) else null }
        } catch (e: IllegalArgumentException) { null } catch (e: SecurityException) { throw FsException.AccessDenied(id, e) }
    }

    override fun listFlow(dirId: String): Flow<List<FsEntry>> = flow {
        val dir = Uri.parse(dirId)
        val cursor = try { cr.query(childrenUri(dir), PROJECTION, null, null, null) } catch (e: SecurityException) { throw FsException.AccessDenied(dirId, e) }
            ?: throw FsException.NotFound(dirId)
        cursor.use { c ->
            val buf = ArrayList<FsEntry>(CHUNK)
            while (c.moveToNext()) {
                buf.add(entry(dir, c))
                if (buf.size >= CHUNK) { emit(ArrayList(buf)); buf.clear() }
            }
            if (buf.isNotEmpty()) emit(ArrayList(buf))
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun findChild(dirId: String, name: String): FsEntry? = withContext(Dispatchers.IO) {
        if (!PathSafety.isSafeName(name)) throw FsException.InvalidName(name)
        val dir = Uri.parse(dirId)
        cr.query(childrenUri(dir), PROJECTION, null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == name) return@withContext entry(dir, c)
            null
        }
    }

    /** Blocking stream: the caller (transfer engine / ZIP helper) runs reads on an IO dispatcher. */
    override suspend fun openRead(id: String, offset: Long): InputStream = withContext(Dispatchers.IO) {
        try {
            val pfd = cr.openFileDescriptor(Uri.parse(id), "r") ?: throw FsException.NotFound(id)
            val fis = ParcelFileDescriptor.AutoCloseInputStream(pfd)
            if (offset > 0) {
                try { fis.channel.position(offset) } catch (_: IOException) {
                    var left = offset
                    while (left > 0) { val s = fis.skip(left); if (s <= 0) break; left -= s }
                }
            }
            fis
        } catch (e: FileNotFoundException) { throw FsException.NotFound(id, e) } catch (e: SecurityException) { throw FsException.AccessDenied(id, e) }
    }

    override suspend fun beginWrite(dirId: String, name: String, overwrite: Boolean, expectedSize: Long, resumeFrom: Long): WriteSession =
        StagedWrite.begin(docs, dirId, name, overwrite)

    override suspend fun discardPartial(dirId: String, name: String) {
        if (!PathSafety.isSafeName(name)) return
        withContext(Dispatchers.IO) {
            val dir = Uri.parse(dirId)
            val stale = ArrayList<FsEntry>()
            cr.query(childrenUri(dir), PROJECTION, null, null, null)?.use { c ->
                while (c.moveToNext()) { val e = entry(dir, c); if (e.name != name && PartFiles.isTempFor(name, e.name)) stale += e }
            }
            stale.forEach { runCatching { DocumentsContract.deleteDocument(cr, Uri.parse(it.id)) } }
        }
    }

    private fun mimeFor(name: String): String =
        if (name.contains(PartFiles.SUFFIX)) "application/octet-stream"
        else MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    private val docs = object : DocumentProvider {
        override suspend fun find(dirId: String, name: String) = findChild(dirId, name)
        override suspend fun stat(id: String) = this@SafFileSystem.stat(id)

        override suspend fun create(dirId: String, name: String): NewDocument = withContext(Dispatchers.IO) {
            try {
                val uri = DocumentsContract.createDocument(cr, Uri.parse(dirId), mimeFor(name), name)
                    ?: throw FsException.Io("the storage provider refused to create the file")
                val out = try { cr.openOutputStream(uri, "w") } catch (e: Exception) { null }
                if (out == null) { runCatching { DocumentsContract.deleteDocument(cr, uri) }; throw FsException.Io("cannot open the destination for writing") }
                NewDocument(uri.toString(), out)
            } catch (e: SecurityException) { throw FsException.AccessDenied(name, e) }
        }

        override suspend fun rename(id: String, newName: String): String? = withContext(Dispatchers.IO) {
            try { DocumentsContract.renameDocument(cr, Uri.parse(id), newName)?.toString() }
            catch (e: SecurityException) { throw FsException.AccessDenied(newName, e) }
            catch (_: FileNotFoundException) { null } catch (_: UnsupportedOperationException) { null } catch (_: IllegalStateException) { null }
        }

        override suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
            try { DocumentsContract.deleteDocument(cr, Uri.parse(id)) } catch (_: Exception) { false }
        }

        override suspend fun canRename(id: String): Boolean = withContext(Dispatchers.IO) {
            try {
                cr.query(Uri.parse(id), arrayOf(Document.COLUMN_FLAGS), null, null, null)?.use { c ->
                    c.moveToFirst() && (c.getInt(0) and Document.FLAG_SUPPORTS_RENAME) != 0
                } ?: false
            } catch (_: Exception) { false }
        }
    }

    override suspend fun createDirectory(parentId: String, name: String): FsEntry = withContext(Dispatchers.IO) {
        if (!PathSafety.isSafeName(name)) throw FsException.InvalidName(name)
        val existing = findChild(parentId, name)
        if (existing != null) { if (existing.isDirectory) return@withContext existing else throw FsException.AlreadyExists(name) }
        val uri = try { DocumentsContract.createDocument(cr, Uri.parse(parentId), Document.MIME_TYPE_DIR, name) } catch (e: SecurityException) { throw FsException.AccessDenied(name, e) }
            ?: throw FsException.Io("the storage provider refused to create the folder")
        stat(uri.toString()) ?: throw FsException.Io("folder missing after creation")
    }

    override suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        val ok = try { DocumentsContract.deleteDocument(cr, Uri.parse(id)) } catch (e: SecurityException) { throw FsException.AccessDenied(id, e) } catch (e: FileNotFoundException) { throw FsException.NotFound(id, e) }
        if (!ok) throw FsException.Io("could not delete")
    }

    override suspend fun rename(id: String, newName: String): FsEntry = withContext(Dispatchers.IO) {
        if (!PathSafety.isSafeName(newName)) throw FsException.InvalidName(newName)
        val uri = try { DocumentsContract.renameDocument(cr, Uri.parse(id), newName) } catch (e: SecurityException) { throw FsException.AccessDenied(id, e) }
            ?: throw FsException.Unsupported("this storage provider cannot rename")
        stat(uri.toString()) ?: throw FsException.Io("entry missing after rename")
    }

    override suspend fun moveWithin(id: String, sourceParentId: String, destDirId: String, newName: String): FsEntry? = withContext(Dispatchers.IO) {
        if (sourceParentId.isEmpty()) return@withContext null
        val current = stat(id) ?: return@withContext null
        if (current.name != newName || findChild(destDirId, newName) != null) return@withContext null
        try {
            val moved = DocumentsContract.moveDocument(cr, Uri.parse(id), Uri.parse(sourceParentId), Uri.parse(destDirId)) ?: return@withContext null
            stat(moved.toString())
        } catch (_: Exception) { null }
    }

    override fun displayPath(id: String): String = Uri.decode(Uri.parse(id).lastPathSegment ?: id)

    private companion object {
        const val CHUNK = 300
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )
    }
}
