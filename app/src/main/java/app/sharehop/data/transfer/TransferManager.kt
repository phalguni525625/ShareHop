package app.sharehop.data.transfer

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.hilt.work.HiltWorker
import app.sharehop.core.model.FsEntry
import app.sharehop.data.settings.SettingsRepository
import app.sharehop.di.ApplicationScope
import app.sharehop.transfer.ConflictPolicy
import app.sharehop.transfer.JobState
import app.sharehop.transfer.SourceSpec
import app.sharehop.transfer.TransferEngine
import app.sharehop.transfer.TransferJob
import app.sharehop.transfer.TransferMode
import app.sharehop.transfer.TransferStore
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

data class TransferRequest(
    val title: String, val mode: TransferMode,
    val srcFsId: String, val srcParentId: String, val entries: List<FsEntry>,
    val destFsId: String, val destDirId: String, val destLabel: String,
    val policy: ConflictPolicy? = null,
)

@Singleton
class TransferManager @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val store: TransferStore,
    private val engine: TransferEngine,
    private val settings: SettingsRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val work get() = WorkManager.getInstance(ctx)
    val jobs = store.observeJobs()
    val progress = engine.progress

    fun onAppStart() {
        scope.launch {
            store.resetInterrupted()
            if (store.nextQueuedJobId() != null) kick()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { java.io.File(ctx.cacheDir, "open").deleteRecursively() }
        }
    }

    suspend fun enqueue(r: TransferRequest): Long {
        val policy = r.policy ?: settings.settings.first().defaultPolicy
        val id = store.createJob(
            TransferJob(
                title = r.title, mode = r.mode, srcFsId = r.srcFsId, srcParentId = r.srcParentId, destFsId = r.destFsId,
                destDirId = r.destDirId, destLabel = r.destLabel, policy = policy, createdAt = System.currentTimeMillis(),
            ),
            r.entries.mapIndexed { i, e -> SourceSpec(i, e.id, e.name, e.isDirectory) },
        )
        kick()
        return id
    }

    /** One chained worker drains the queue; APPEND_OR_REPLACE guarantees a run starts after the current one ends. */
    fun kick() {
        val req = OneTimeWorkRequestBuilder<TransferWorker>().setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
        work.enqueueUniqueWork("transfer-runner", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }

    fun pause(id: Long) = scope.launch { engine.pause(id) }
    fun cancel(id: Long) = scope.launch { engine.cancel(id) }
    fun resume(id: Long) = scope.launch { store.getJob(id)?.let { if (it.state == JobState.PAUSED) { store.updateJob(it.copy(state = JobState.QUEUED)); kick() } } }
    fun retryFailed(id: Long) = scope.launch { if (store.resetFailedItems(id) > 0) kick() }
    fun remove(id: Long) = scope.launch { store.deleteJob(id) }
    fun clearFinished() = scope.launch { store.deleteFinished() }
    suspend fun failures(id: Long) = store.failedItems(id, 50)
}

@HiltWorker
class TransferWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted params: WorkerParameters,
    private val store: TransferStore,
    private val engine: TransferEngine,
) : CoroutineWorker(appContext, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = info("Preparing transfer", -1)

    private fun info(text: String, percent: Int): ForegroundInfo {
        val n = Notifications.build(appContext, "ShareHop transfers", text, percent)
        return if (android.os.Build.VERSION.SDK_INT >= 29)
            ForegroundInfo(Notifications.ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(Notifications.ID, n)
    }

    override suspend fun doWork(): Result = coroutineScope {
        // Starting a foreground service can be refused (e.g. background start restrictions); the engine still runs.
        try { setForeground(getForegroundInfo()) } catch (_: Exception) { }
        val ticker = launch {
            engine.progress.collect { m ->
                val p = m.values.firstOrNull() ?: return@collect
                val pct = (p.fraction * 100).toInt()
                val text = if (p.waitingForInput) "Waiting for your decision" else "${p.doneItems}/${p.totalItems} files · $pct%"
                try { setForeground(info(text, pct)) } catch (_: Exception) { }
            }
        }
        try {
            while (true) {
                val id = store.nextQueuedJobId() ?: break
                engine.runJob(id)
            }
        } finally { ticker.cancel() }
        Result.success()
    }
}
