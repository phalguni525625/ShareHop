package app.sharehop.transfer

import kotlinx.coroutines.flow.Flow

/** Persistence used by [TransferEngine]. Implemented with Room in the app and in memory for tests. */
interface TransferStore {
    suspend fun createJob(job: TransferJob, sources: List<SourceSpec>): Long
    suspend fun getJob(id: Long): TransferJob?
    suspend fun updateJob(job: TransferJob)
    /** Updates only the progress counters, so a periodic flush can never overwrite a concurrent state change (pause/cancel). */
    suspend fun updateProgress(jobId: Long, doneBytes: Long, totalBytes: Long, doneItems: Int, totalItems: Int)
    suspend fun nextQueuedJobId(): Long?
    fun observeJobs(): Flow<List<TransferJob>>
    suspend fun sources(jobId: Long): List<SourceSpec>

    suspend fun insertItems(items: List<TransferItem>)
    suspend fun getItem(id: Long): TransferItem?
    suspend fun updateItem(item: TransferItem)
    /** Items still to do (PENDING or IN_PROGRESS) with id > [afterId], ordered by id. */
    suspend fun pendingItems(jobId: Long, afterId: Long, limit: Int): List<TransferItem>
    /** All items with id > [afterId], ordered by id. */
    suspend fun itemsPage(jobId: Long, afterId: Long, limit: Int): List<TransferItem>
    suspend fun failedItems(jobId: Long, limit: Int): List<TransferItem>
    suspend fun stats(jobId: Long): ItemStats

    /** FAILED items back to PENDING and the job back to QUEUED. Returns the number of items reset. */
    suspend fun resetFailedItems(jobId: Long): Int
    /** Called at process start: RUNNING jobs become QUEUED so they are resumed safely. */
    suspend fun resetInterrupted(): Int
    suspend fun deleteJob(id: Long)
    suspend fun deleteFinished()
}
