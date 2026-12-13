package app.sharehop.transfer

import app.sharehop.core.model.FsEntry

enum class TransferMode { COPY, MOVE }
enum class ConflictPolicy { ASK, SKIP, OVERWRITE, RENAME }
enum class JobState {
    QUEUED, RUNNING, PAUSED, COMPLETED, COMPLETED_WITH_ERRORS, FAILED, CANCELLED;
    val isFinished: Boolean get() = this == COMPLETED || this == COMPLETED_WITH_ERRORS || this == FAILED || this == CANCELLED
}
enum class ItemState { PENDING, IN_PROGRESS, DONE, SKIPPED, FAILED, CANCELLED }

/** A top-level item the user selected. */
data class SourceSpec(val index: Int, val id: String, val name: String, val isDirectory: Boolean)

data class TransferJob(
    val id: Long = 0,
    val title: String,
    val mode: TransferMode,
    val srcFsId: String,
    /** Parent directory of the selected sources (used for server-side moves). May be empty. */
    val srcParentId: String,
    val destFsId: String,
    val destDirId: String,
    val destLabel: String,
    val policy: ConflictPolicy,
    val state: JobState = JobState.QUEUED,
    val planned: Boolean = false,
    val totalBytes: Long = 0,
    val doneBytes: Long = 0,
    val totalItems: Int = 0,
    val doneItems: Int = 0,
    /** Failed files plus failed folders. */
    val failedItems: Int = 0,
    val skippedItems: Int = 0,
    val createdAt: Long,
    val finishedAt: Long = 0,
    val error: String? = null,
)

data class TransferItem(
    val id: Long = 0,
    val jobId: Long,
    val rootIndex: Int,
    val srcId: String,
    val srcParentId: String,
    val name: String,
    /** Destination directory of this entry, relative to the job destination ("" = directly inside it). */
    val relDir: String,
    val isDirectory: Boolean,
    val size: Long,
    val srcModified: Long,
    val bytesDone: Long = 0,
    val state: ItemState = ItemState.PENDING,
    val destName: String? = null,
    val conflictResolved: Boolean = false,
    val overwrite: Boolean = false,
    val attempts: Int = 0,
    val error: String? = null,
)

/**
 * Per-job counters. File counters only ever count files; folder failures are reported separately in
 * [failedDirs] so they can never distort file progress.
 *
 * Invariant: [totalFiles] = pending + in-progress + [doneFiles]; failed and skipped files are excluded from
 * [totalFiles] and [totalBytes] and reported on their own.
 */
data class ItemStats(
    val totalBytes: Long, val doneBytes: Long, val totalFiles: Int,
    val doneFiles: Int, val failedFiles: Int, val skippedFiles: Int,
    val failedDirs: Int = 0,
) {
    val pendingFiles: Int get() = totalFiles - doneFiles
    val failedTotal: Int get() = failedFiles + failedDirs
}

data class TransferSettings(
    val concurrency: Int = 2,
    val bufferSizeBytes: Int = 256 * 1024,
    val verifyChecksum: Boolean = false,
)

enum class ConflictAction { SKIP, OVERWRITE, RENAME }
data class Conflict(val jobId: Long, val itemId: Long, val name: String, val source: FsEntry, val existing: FsEntry)
data class ConflictDecision(val action: ConflictAction, val applyToAll: Boolean = false, val cancelJob: Boolean = false)

fun interface ConflictHandler { suspend fun resolve(conflict: Conflict): ConflictDecision }

data class JobProgress(
    val jobId: Long,
    val doneBytes: Long,
    val totalBytes: Long,
    val doneItems: Int,
    val totalItems: Int,
    val bytesPerSecond: Long,
    val etaSeconds: Long?,
    val currentNames: List<String>,
    val waitingForInput: Boolean,
) {
    val fraction: Float get() = if (totalBytes <= 0) 0f else (doneBytes.toDouble() / totalBytes).coerceIn(0.0, 1.0).toFloat()
}

data class RetryPolicy(val maxAttempts: Int = 3, val baseDelayMs: Long = 1_000, val maxDelayMs: Long = 15_000) {
    /** Delay before retry number [attempt] (1-based), doubling each time and capped. */
    fun delayMs(attempt: Int): Long {
        val shift = (attempt - 1).coerceIn(0, 20)
        return minOf(maxDelayMs, baseDelayMs shl shift)
    }
}
