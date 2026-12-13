package app.sharehop.transfer

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Simple thread-safe store for tests and previews. */
class InMemoryTransferStore : TransferStore {
    private val lock = Any()
    private var nextJob = 1L
    private var nextItem = 1L
    private val jobs = MutableStateFlow<Map<Long, TransferJob>>(emptyMap())
    private val srcs = HashMap<Long, List<SourceSpec>>()
    private val items = LinkedHashMap<Long, TransferItem>()

    override suspend fun createJob(job: TransferJob, sources: List<SourceSpec>): Long = synchronized(lock) {
        val id = nextJob++
        jobs.value = jobs.value + (id to job.copy(id = id)); srcs[id] = sources; id
    }
    override suspend fun getJob(id: Long) = jobs.value[id]
    override suspend fun updateJob(job: TransferJob) { synchronized(lock) { jobs.value = jobs.value + (job.id to job) } }
    override suspend fun updateProgress(jobId: Long, doneBytes: Long, totalBytes: Long, doneItems: Int, totalItems: Int) {
        synchronized(lock) { jobs.value[jobId]?.let { jobs.value = jobs.value + (jobId to it.copy(doneBytes = doneBytes, totalBytes = totalBytes, doneItems = doneItems, totalItems = totalItems)) } }
    }
    override suspend fun nextQueuedJobId() = jobs.value.values.filter { it.state == JobState.QUEUED }.minByOrNull { it.id }?.id
    override fun observeJobs(): Flow<List<TransferJob>> = jobs.map { m -> m.values.sortedByDescending { it.id } }
    override suspend fun sources(jobId: Long) = synchronized(lock) { srcs[jobId].orEmpty() }

    override suspend fun insertItems(items: List<TransferItem>) = synchronized(lock) {
        items.forEach { val id = nextItem++; this.items[id] = it.copy(id = id) }
    }
    override suspend fun getItem(id: Long) = synchronized(lock) { items[id] }
    override suspend fun updateItem(item: TransferItem) { synchronized(lock) { items[item.id] = item } }
    override suspend fun pendingItems(jobId: Long, afterId: Long, limit: Int) = synchronized(lock) {
        items.values.filter { it.jobId == jobId && it.id > afterId && (it.state == ItemState.PENDING || it.state == ItemState.IN_PROGRESS) }.sortedBy { it.id }.take(limit)
    }
    override suspend fun itemsPage(jobId: Long, afterId: Long, limit: Int) = synchronized(lock) {
        items.values.filter { it.jobId == jobId && it.id > afterId }.sortedBy { it.id }.take(limit)
    }
    override suspend fun failedItems(jobId: Long, limit: Int) = synchronized(lock) {
        items.values.filter { it.jobId == jobId && it.state == ItemState.FAILED }.take(limit)
    }
    override suspend fun stats(jobId: Long): ItemStats = synchronized(lock) {
        val files = items.values.filter { it.jobId == jobId && !it.isDirectory }
        val live = files.filter { it.state in setOf(ItemState.PENDING, ItemState.IN_PROGRESS, ItemState.DONE) }
        ItemStats(
            live.sumOf { maxOf(it.size, 0L) }, live.sumOf { it.bytesDone }, live.size,
            files.count { it.state == ItemState.DONE }, files.count { it.state == ItemState.FAILED }, files.count { it.state == ItemState.SKIPPED },
            failedDirs = items.values.count { it.jobId == jobId && it.isDirectory && it.state == ItemState.FAILED },
        )
    }
    override suspend fun resetFailedItems(jobId: Long): Int = synchronized(lock) {
        var n = 0
        items.replaceAll { _, it -> if (it.jobId == jobId && it.state == ItemState.FAILED) { n++; it.copy(state = ItemState.PENDING, error = null, attempts = 0) } else it }
        jobs.value[jobId]?.let { jobs.value = jobs.value + (jobId to it.copy(state = JobState.QUEUED, error = null)) }
        n
    }
    override suspend fun resetInterrupted(): Int = synchronized(lock) {
        val running = jobs.value.values.filter { it.state == JobState.RUNNING }
        running.forEach { jobs.value = jobs.value + (it.id to it.copy(state = JobState.QUEUED)) }
        running.size
    }
    override suspend fun deleteJob(id: Long) { synchronized(lock) { jobs.value = jobs.value - id; srcs.remove(id); items.values.removeAll { it.jobId == id } } }
    override suspend fun deleteFinished() { synchronized(lock) { jobs.value.values.filter { it.state.isFinished }.forEach { j -> jobs.value = jobs.value - j.id; srcs.remove(j.id); items.values.removeAll { it.jobId == j.id } } } }
}
