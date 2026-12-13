package app.sharehop.data.db

import app.sharehop.transfer.ItemStats
import app.sharehop.transfer.SourceSpec
import app.sharehop.transfer.TransferItem
import app.sharehop.transfer.TransferJob
import app.sharehop.transfer.TransferStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomTransferStore @Inject constructor(private val dao: TransferDao) : TransferStore {
    override suspend fun createJob(job: TransferJob, sources: List<SourceSpec>): Long {
        val id = dao.insertJob(job.toEntity().copy(id = 0))
        dao.insertSources(sources.map { SourceEntity(id, it.index, it.id, it.name, it.isDirectory) })
        return id
    }
    override suspend fun getJob(id: Long) = dao.job(id)?.toModel()
    override suspend fun updateJob(job: TransferJob) = dao.updateJob(job.toEntity())
    override suspend fun updateProgress(jobId: Long, doneBytes: Long, totalBytes: Long, doneItems: Int, totalItems: Int) = dao.updateProgress(jobId, doneBytes, totalBytes, doneItems, totalItems)
    override suspend fun nextQueuedJobId() = dao.nextQueued()
    override fun observeJobs(): Flow<List<TransferJob>> = dao.observeJobs().map { l -> l.map { it.toModel() } }
    override suspend fun sources(jobId: Long) = dao.sources(jobId).map { SourceSpec(it.index, it.srcId, it.name, it.isDirectory) }

    override suspend fun insertItems(items: List<TransferItem>) = dao.insertItems(items.map { it.toEntity() })
    override suspend fun getItem(id: Long) = dao.item(id)?.toModel()
    override suspend fun updateItem(item: TransferItem) = dao.updateItem(item.toEntity())
    override suspend fun pendingItems(jobId: Long, afterId: Long, limit: Int) = dao.pending(jobId, afterId, limit).map { it.toModel() }
    override suspend fun itemsPage(jobId: Long, afterId: Long, limit: Int) = dao.page(jobId, afterId, limit).map { it.toModel() }
    override suspend fun failedItems(jobId: Long, limit: Int) = dao.failed(jobId, limit).map { it.toModel() }
    override suspend fun stats(jobId: Long): ItemStats = dao.stats(jobId).let {
        ItemStats(it.totalBytes, it.doneBytes, it.totalFiles, it.doneFiles, it.failedFiles, it.skippedFiles, it.failedDirs)
    }
    override suspend fun resetFailedItems(jobId: Long): Int { val n = dao.resetFailed(jobId); dao.requeue(jobId); return n }
    override suspend fun resetInterrupted() = dao.resetRunning()
    override suspend fun deleteJob(id: Long) = dao.deleteJob(id)
    override suspend fun deleteFinished() = dao.deleteFinished()

    private fun TransferJob.toEntity() = JobEntity(id, title, mode, srcFsId, srcParentId, destFsId, destDirId, destLabel, policy, state, planned, totalBytes, doneBytes, totalItems, doneItems, failedItems, skippedItems, createdAt, finishedAt, error)
    private fun JobEntity.toModel() = TransferJob(id, title, mode, srcFsId, srcParentId, destFsId, destDirId, destLabel, policy, state, planned, totalBytes, doneBytes, totalItems, doneItems, failedItems, skippedItems, createdAt, finishedAt, error)
    private fun TransferItem.toEntity() = ItemEntity(id, jobId, rootIndex, srcId, srcParentId, name, relDir, isDirectory, size, srcModified, bytesDone, state, destName, conflictResolved, overwrite, attempts, error)
    private fun ItemEntity.toModel() = TransferItem(id, jobId, rootIndex, srcId, srcParentId, name, relDir, isDirectory, size, srcModified, bytesDone, state, destName, conflictResolved, overwrite, attempts, error)
}
