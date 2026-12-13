package app.sharehop.core.fs

import app.sharehop.core.model.FsEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import java.io.InputStream
import java.io.OutputStream

data class FsCapabilities(
    /** Partial writes can be continued after an interruption (see [FileSystem.beginWrite]). */
    val canResume: Boolean = false,
    /** [FileSystem.moveWithin] may succeed without copying bytes. */
    val canMoveWithin: Boolean = false,
)

/** An in-flight write. The destination must not appear complete until [commit] succeeds. */
interface WriteSession {
    val output: OutputStream

    /** Offset at which the caller must continue writing (0 unless a partial file was resumed). */
    val startOffset: Long

    /** Flushes, closes and publishes the file under its final name. */
    suspend fun commit(): FsEntry

    /** Closes the stream. Unless [keepPartial], removes any partial data. Must be safe to call twice. */
    suspend fun abort(keepPartial: Boolean = false)
}

/**
 * Minimal file-system abstraction used by the browser, the transfer engine and ZIP helpers.
 * All suspend functions are main-safe and cancellable; implementations switch to an IO dispatcher.
 * Failures are reported as [app.sharehop.core.model.FsException].
 */
interface FileSystem {
    val capabilities: FsCapabilities

    /** Returns null when [id] does not exist. */
    suspend fun stat(id: String): FsEntry?

    /** Streams directory contents in chunks so very large folders never need a single blocking read. */
    fun listFlow(dirId: String): Flow<List<FsEntry>>

    suspend fun findChild(dirId: String, name: String): FsEntry?

    /** Opens a stream positioned at [offset]. The caller closes it. */
    suspend fun openRead(id: String, offset: Long = 0): InputStream

    /**
     * Starts writing [name] into [dirId]. If [overwrite] is false and the name exists, throws AlreadyExists.
     * [resumeFrom] > 0 asks to continue a previous partial write; implementations that cannot resume
     * must return a session with startOffset == 0 and truncate.
     */
    suspend fun beginWrite(dirId: String, name: String, overwrite: Boolean, expectedSize: Long, resumeFrom: Long = 0): WriteSession

    /** Creates the directory or returns the existing one. */
    suspend fun createDirectory(parentId: String, name: String): FsEntry

    /** Deletes a file or a directory tree. Symbolic links are removed, never followed. */
    suspend fun delete(id: String)

    suspend fun rename(id: String, newName: String): FsEntry

    /** Server-side/atomic move. Returns null if unsupported or not possible; callers fall back to copy+delete. */
    suspend fun moveWithin(id: String, sourceParentId: String, destDirId: String, newName: String): FsEntry?

    suspend fun freeSpace(dirId: String): Long? = null

    /** Removes leftover temporary data for [name] in [dirId] (see [PartFiles]). Never touches the final file. */
    suspend fun discardPartial(dirId: String, name: String) {}

    /** Human readable location for UI and notifications. */
    fun displayPath(id: String): String = id
}

fun interface FileSystemProvider {
    suspend fun get(fsId: String): FileSystem
}

suspend fun FileSystem.list(dirId: String): List<FsEntry> = listFlow(dirId).toList().flatten()
