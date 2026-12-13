package app.sharehop.data.fs

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import app.sharehop.core.model.FsEntry
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

const val FS_LOCAL = "local"
fun smbFsId(serverId: Long) = "smb:$serverId"

/** Folders the user granted through the system picker. Grants are persisted by Android. */
@Singleton
class LocalRoots @Inject constructor(@ApplicationContext private val ctx: Context, private val saf: SafFileSystem) {
    private val _roots = MutableStateFlow<List<FsEntry>>(emptyList())
    val roots: StateFlow<List<FsEntry>> = _roots

    fun rootUri(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    suspend fun refresh() {
        _roots.value = ctx.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission && it.isWritePermission }
            .mapNotNull { runCatching { saf.stat(rootUri(it.uri).toString()) }.getOrNull() }
            .sortedBy { it.name.lowercase() }
    }

    /** Takes the persistable grant for a folder returned by ACTION_OPEN_DOCUMENT_TREE and returns its root entry. */
    suspend fun add(tree: Uri): FsEntry? {
        ctx.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        refresh()
        return saf.stat(rootUri(tree).toString())
    }

    suspend fun remove(root: FsEntry) {
        ctx.contentResolver.persistedUriPermissions.firstOrNull { rootUri(it.uri).toString() == root.id }?.let {
            ctx.contentResolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        refresh()
    }
}
