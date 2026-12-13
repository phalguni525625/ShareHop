package app.sharehop.transfer

import app.sharehop.core.fs.FileSystem
import app.sharehop.core.fs.PathSafety
import app.sharehop.core.fs.list
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Expands the user's selection into a flat, persisted list of directory and file items (depth first). */
internal class Planner(private val store: TransferStore, private val src: FileSystem) {
    suspend fun plan(job: TransferJob, sources: List<SourceSpec>) {
        val batch = ArrayList<TransferItem>()
        suspend fun flush() { if (batch.isNotEmpty()) { store.insertItems(batch.toList()); batch.clear() } }

        fun item(root: Int, id: String, parent: String, name: String, rel: String, dir: Boolean, size: Long, mtime: Long, state: ItemState = ItemState.PENDING, error: String? = null) =
            TransferItem(jobId = job.id, rootIndex = root, srcId = id, srcParentId = parent, name = name, relDir = rel, isDirectory = dir, size = size, srcModified = mtime, state = state, error = error)

        suspend fun walk(root: Int, id: String, parent: String, name: String, rel: String, dir: Boolean, size: Long, mtime: Long, symlink: Boolean) {
            currentCoroutineContext().ensureActive()
            when {
                !PathSafety.isSafeName(name) -> batch += item(root, id, parent, name.take(100), rel, dir, size, mtime, ItemState.FAILED, "Unsafe file name")
                symlink -> batch += item(root, id, parent, name, rel, dir, 0, mtime, ItemState.SKIPPED, "Symbolic link skipped")
                dir -> {
                    batch += item(root, id, parent, name, rel, true, 0, mtime)
                    val childRel = PathSafety.join(rel, name)
                    for (c in src.list(id)) walk(root, c.id, id, c.name, childRel, c.isDirectory, c.size, c.modifiedMillis, c.isSymlink)
                }
                else -> batch += item(root, id, parent, name, rel, false, size, mtime)
            }
            if (batch.size >= 200) flush()
        }

        for (s in sources) {
            val e = src.stat(s.id)
            if (e == null) {
                batch += item(s.index, s.id, job.srcParentId, s.name, "", s.isDirectory, 0, 0, ItemState.FAILED, "Source no longer exists")
            } else walk(s.index, e.id, job.srcParentId, e.name, "", e.isDirectory, e.size, e.modifiedMillis, e.isSymlink)
        }
        flush()
    }
}
