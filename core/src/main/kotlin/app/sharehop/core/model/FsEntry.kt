package app.sharehop.core.model

/** A file or directory in any [app.sharehop.core.fs.FileSystem]. [id] is provider specific (path or content URI). */
data class FsEntry(
    val id: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long = -1,
    val modifiedMillis: Long = 0,
    val mimeType: String? = null,
    val isHidden: Boolean = false,
    val isSymlink: Boolean = false,
    val canWrite: Boolean = true,
)
