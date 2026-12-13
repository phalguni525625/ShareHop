package app.sharehop.transfer

import app.sharehop.core.fs.FileSystem
import app.sharehop.core.fs.FileSystemProvider
import app.sharehop.core.fs.Names
import app.sharehop.core.fs.PathSafety
import app.sharehop.core.model.FsEntry
import app.sharehop.core.model.FsException
import app.sharehop.core.model.toFsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs transfer jobs: plans them, copies files with streaming I/O and bounded parallelism,
 * persists progress through [TransferStore] and can resume after interruption.
 *
 * Guarantees:
 *  - A file is only reported DONE after commit() and a size check (plus optional SHA-256 read-back).
 *  - Pause/interruption keep resumable partial files; cancel and permanent failure remove them.
 *  - MOVE deletes a source only after its copy was verified.
 *  - File counters/bytes only ever describe files; folder failures are tracked separately (see [ItemStats]).
 *
 * Threading: all blocking stream reads/writes run inside ONE `withContext(io)` per file (not per chunk), so
 * the caller's dispatcher (WorkManager's Default pool, or a test thread) is never blocked and never ends
 * up on the Android main thread. FileSystem suspend functions switch to their own IO dispatcher internally.
 */
class TransferEngine(
    private val store: TransferStore,
    private val fsProvider: FileSystemProvider,
    private val settingsProvider: suspend () -> TransferSettings,
    private val conflictHandler: ConflictHandler,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val retry: RetryPolicy = RetryPolicy(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** How often [progress] is published (every 4th tick also flushes counters to the store). Tests use a short interval. */
    private val progressIntervalMs: Long = 500,
) {
    private enum class Stop { PAUSE, CANCEL }
    private class ActiveRun { @Volatile var job: Job? = null; @Volatile var stop: Stop? = null }

    private class RunCtx(val job: TransferJob, val src: FileSystem, val dst: FileSystem, val cfg: TransferSettings, val tracker: ProgressTracker, val run: ActiveRun) {
        val dirCache = ConcurrentHashMap<String, String>()
        val dirMutex = Mutex()
        val askMutex = Mutex()
        @Volatile var sticky: ConflictAction? = null

        suspend fun ensureDir(relDir: String): String {
            if (relDir.isEmpty()) return job.destDirId
            dirCache[relDir]?.let { return it }
            return dirMutex.withLock {
                var acc = ""; var cur = job.destDirId
                for (seg in relDir.split('/')) {
                    acc = PathSafety.join(acc, seg)
                    cur = dirCache[acc] ?: dst.createDirectory(cur, seg).id.also { dirCache[acc] = it }
                }
                cur
            }
        }
    }

    private val active = ConcurrentHashMap<Long, ActiveRun>()
    private val _progress = MutableStateFlow<Map<Long, JobProgress>>(emptyMap())
    val progress: StateFlow<Map<Long, JobProgress>> = _progress.asStateFlow()

    suspend fun pause(jobId: Long) = requestStop(jobId, Stop.PAUSE)
    suspend fun cancel(jobId: Long) = requestStop(jobId, Stop.CANCEL)

    private suspend fun requestStop(jobId: Long, stop: Stop) {
        val run = active[jobId]
        if (run != null) {
            run.stop = stop
            run.job?.cancel(CancellationException("stop requested: $stop"))
            return
        }
        val job = store.getJob(jobId) ?: return
        if (job.state.isFinished) return
        if (stop == Stop.CANCEL) finishCancelled(jobId) else store.updateJob(job.copy(state = JobState.PAUSED))
    }

    /** Runs [jobId] until it completes, fails, is paused or cancelled. Rethrows cancellation of the caller. */
    suspend fun runJob(jobId: Long) {
        val run = ActiveRun()
        if (active.putIfAbsent(jobId, run) != null) return
        try {
            val job = store.getJob(jobId) ?: return
            if (job.state != JobState.QUEUED && job.state != JobState.RUNNING) return
            try {
                withContext(CoroutineName("transfer-$jobId")) {
                    run.job = currentCoroutineContext()[Job]
                    if (run.stop != null) throw CancellationException("stopped before start")
                    execute(jobId, run)
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    when (run.stop) {
                        Stop.CANCEL -> finishCancelled(jobId)
                        Stop.PAUSE -> store.getJob(jobId)?.let { store.updateJob(it.copy(state = JobState.PAUSED)) }
                        null -> { // interrupted by the system or app: stay resumable
                            store.getJob(jobId)?.let { store.updateJob(it.copy(state = JobState.QUEUED)) }
                            throw e
                        }
                    }
                }
            }
        } finally {
            active.remove(jobId)
            _progress.update { it - jobId }
        }
    }

    private suspend fun finishCancelled(jobId: Long) {
        var after = 0L
        while (true) {
            val page = store.itemsPage(jobId, after, 200)
            if (page.isEmpty()) break
            for (i in page) {
                if (i.state == ItemState.PENDING || i.state == ItemState.IN_PROGRESS) store.updateItem(i.copy(state = ItemState.CANCELLED))
                after = i.id
            }
        }
        val st = store.stats(jobId)
        store.getJob(jobId)?.let {
            store.updateJob(it.copy(state = JobState.CANCELLED, finishedAt = clock(), doneBytes = st.doneBytes, doneItems = st.doneFiles, failedItems = st.failedTotal, skippedItems = st.skippedFiles))
        }
    }

    private suspend fun execute(jobId: Long, run: ActiveRun) = coroutineScope {
        var job = store.getJob(jobId) ?: return@coroutineScope
        job = job.copy(state = JobState.RUNNING, error = null, finishedAt = 0).also { store.updateJob(it) }
        val s = settingsProvider()
        val cfg = s.copy(concurrency = s.concurrency.coerceIn(1, 8), bufferSizeBytes = s.bufferSizeBytes.coerceIn(1024, 4 * 1024 * 1024))
        val src: FileSystem; val dst: FileSystem
        try {
            src = fsProvider.get(job.srcFsId); dst = fsProvider.get(job.destFsId)
            if (!job.planned) {
                Planner(store, src).plan(job, store.sources(jobId))
                val st = store.stats(jobId)
                job = job.copy(planned = true, totalBytes = st.totalBytes, totalItems = st.totalFiles).also { store.updateJob(it) }
            }
        } catch (e: CancellationException) { throw e } catch (t: Throwable) {
            store.updateJob(job.copy(state = JobState.FAILED, error = t.toFsException().message, finishedAt = clock()))
            return@coroutineScope
        }
        val st = store.stats(jobId)
        val tracker = ProgressTracker(st.totalBytes, st.totalFiles, st.doneBytes, st.doneFiles, clock)
        val ctx = RunCtx(job, src, dst, cfg, tracker, run)
        val sampler = launch {
            var n = 0
            while (isActive) {
                delay(progressIntervalMs)
                val p = tracker.sample()
                _progress.update { it + (jobId to p.copy(jobId = jobId)) }
                // Counters only: a full-row update here could overwrite a concurrent pause/cancel.
                if (++n % 4 == 0) store.updateProgress(jobId, p.doneBytes, p.totalBytes, p.doneItems, p.totalItems)
            }
        }
        try {
            val queue = Channel<TransferItem>(cfg.concurrency)   // bounded: backpressure on the store reader
            val producer = launch {
                var after = 0L
                while (true) {
                    val page = store.pendingItems(jobId, after, 100)
                    if (page.isEmpty()) break
                    for (i in page) { queue.send(i); after = i.id }
                }
                queue.close()
            }
            val workers = List(cfg.concurrency) { launch { for (item in queue) processItem(ctx, item) } }
            workers.joinAll(); producer.join()
        } finally { sampler.cancel() }
        finalizeJob(ctx)
    }

    private suspend fun processItem(ctx: RunCtx, first: TransferItem) {
        // What stats() counted for this item when the run started; needed to keep aggregate progress exact.
        val counted = first.bytesDone
        var item = first
        var attempt = 0
        while (true) {
            try {
                transferOne(ctx, item, counted)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val fe = t.toFsException()
                attempt++
                val latest = store.getItem(first.id) ?: return
                if (fe.retryable && attempt < retry.maxAttempts) {
                    store.updateItem(latest.copy(attempts = latest.attempts + 1, error = fe.message))
                    delay(retry.delayMs(attempt))
                    item = store.getItem(first.id) ?: return
                    continue
                }
                store.updateItem(latest.copy(state = ItemState.FAILED, error = fe.message, bytesDone = 0))
                if (!latest.isDirectory) {
                    discardPartialQuietly(ctx, latest)
                    ctx.tracker.itemDropped(latest.id, latest.size, counted)
                }
                return
            }
        }
    }

    private suspend fun discardPartialQuietly(ctx: RunCtx, item: TransferItem) {
        withContext(NonCancellable) {
            try { ctx.dst.discardPartial(ctx.ensureDir(item.relDir), item.destName ?: item.name) } catch (_: Throwable) { }
        }
    }

    private suspend fun transferOne(ctx: RunCtx, first: TransferItem, counted: Long) {
        var item = first
        val job = ctx.job; val src = ctx.src; val dst = ctx.dst; val tracker = ctx.tracker

        if (item.isDirectory) {
            // Folders carry no byte/file accounting; their failures are surfaced via stats().failedDirs.
            ctx.ensureDir(PathSafety.join(item.relDir, item.name))
            store.updateItem(item.copy(state = ItemState.DONE))
            return
        }

        val srcEntry = src.stat(item.srcId) ?: throw FsException.NotFound(item.name)
        val changed = srcEntry.size != item.size ||
            (item.srcModified != 0L && srcEntry.modifiedMillis != 0L && srcEntry.modifiedMillis != item.srcModified)
        if (changed) {
            // The source changed after (part of) it was transferred: discard that progress from the aggregate.
            tracker.adjustTotal(maxOf(srcEntry.size, 0L) - maxOf(item.size, 0L))
            tracker.setItemBytes(item.id, counted, 0, item.name)
            item = item.copy(size = srcEntry.size, srcModified = srcEntry.modifiedMillis, bytesDone = 0)
            store.updateItem(item)
        }

        val destDir = ctx.ensureDir(item.relDir)
        var targetName = item.destName ?: item.name
        var overwrite = item.overwrite
        val resolvedBefore = item.conflictResolved
        if (!resolvedBefore) {
            val existing = dst.findChild(destDir, targetName)
            if (existing != null) {
                val selfCopy = job.srcFsId == job.destFsId && existing.id == item.srcId
                val action = if (selfCopy) ConflictAction.RENAME else decide(ctx, item, srcEntry, existing)
                when (action) {
                    ConflictAction.SKIP -> {
                        store.updateItem(item.copy(state = ItemState.SKIPPED, bytesDone = 0, error = "Skipped: already exists"))
                        tracker.itemDropped(item.id, item.size, counted)
                        return
                    }
                    ConflictAction.OVERWRITE -> {
                        if (existing.isDirectory) throw FsException.AlreadyExists(targetName)
                        overwrite = true
                    }
                    ConflictAction.RENAME -> {
                        targetName = Names.uniqueName(targetName) { dst.findChild(destDir, it) != null }
                        overwrite = false
                    }
                }
            }
            item = item.copy(destName = targetName, overwrite = overwrite, conflictResolved = true, state = ItemState.IN_PROGRESS)
            store.updateItem(item)
        } else {
            overwrite = true   // the name was decided by an earlier attempt/run; a partial file under it is ours
        }

        // Fast path: same-share move without copying bytes.
        if (job.mode == TransferMode.MOVE && job.srcFsId == job.destFsId && dst.capabilities.canMoveWithin && item.bytesDone == 0L && !resolvedBefore && !overwrite) {
            val moved = try { dst.moveWithin(item.srcId, item.srcParentId, destDir, targetName) } catch (_: FsException) { null }
            if (moved != null) {
                tracker.setItemBytes(item.id, counted, maxOf(item.size, 0), item.name)
                store.updateItem(item.copy(state = ItemState.DONE, bytesDone = maxOf(item.size, 0)))
                tracker.itemDone(item.id)
                return
            }
        }

        val resumeFrom = if (ctx.cfg.verifyChecksum) 0L else item.bytesDone
        val session = dst.beginWrite(destDir, targetName, overwrite, srcEntry.size, resumeFrom)
        var written = session.startOffset
        tracker.setItemBytes(item.id, counted, written, item.name)
        val digest = if (ctx.cfg.verifyChecksum) MessageDigest.getInstance("SHA-256") else null
        try {
            // One dispatcher switch per file: the loop below performs blocking reads/writes.
            withContext(io) {
                var lastPersist = clock()
                src.openRead(item.srcId, written).use { input ->
                    val buf = ByteArray(ctx.cfg.bufferSizeBytes)
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        session.output.write(buf, 0, n)
                        digest?.update(buf, 0, n)
                        written += n
                        tracker.addItemBytes(item.id, n.toLong())
                        if (clock() - lastPersist > 2_000) { store.updateItem(item.copy(bytesDone = written)); lastPersist = clock() }
                    }
                }
            }
            if (srcEntry.size >= 0 && written != srcEntry.size) throw FsException.Incomplete(srcEntry.size, written)
            val committed = session.commit()
            val finalSize = dst.stat(committed.id)?.size ?: -1L
            if (finalSize >= 0 && finalSize != written) {
                runCatching { dst.delete(committed.id) }
                throw FsException.Verification("size mismatch ($finalSize != $written)")
            }
            if (digest != null) {
                val check = MessageDigest.getInstance("SHA-256")
                withContext(io) {
                    dst.openRead(committed.id).use { input ->
                        val buf = ByteArray(ctx.cfg.bufferSizeBytes)
                        while (true) { ensureActive(); val n = input.read(buf); if (n < 0) break; check.update(buf, 0, n) }
                    }
                }
                if (!MessageDigest.isEqual(digest.digest(), check.digest())) {
                    runCatching { dst.delete(committed.id) }
                    throw FsException.Verification("checksum mismatch")
                }
            }
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                val stopReason = ctx.run.stop
                val keep = dst.capabilities.canResume && when {
                    t is CancellationException -> stopReason != Stop.CANCEL
                    else -> t.toFsException().let { it.retryable && it !is FsException.Verification && it !is FsException.Incomplete }
                }
                try { session.abort(keep) } catch (_: Throwable) { }
                val persisted = if (keep) written else 0L
                if (!keep) tracker.setItemBytes(item.id, counted, 0)
                store.updateItem(item.copy(bytesDone = persisted, state = if (t is CancellationException && stopReason == Stop.CANCEL) ItemState.CANCELLED else ItemState.IN_PROGRESS))
            }
            throw t
        }

        var note: String? = null
        if (job.mode == TransferMode.MOVE) {
            try { src.delete(item.srcId) } catch (e: FsException) { note = "Copied, but the source could not be removed" }
        }
        store.updateItem(item.copy(state = ItemState.DONE, bytesDone = written, error = note))
        tracker.itemDone(item.id)
    }

    private suspend fun decide(ctx: RunCtx, item: TransferItem, source: FsEntry, existing: FsEntry): ConflictAction {
        ctx.sticky?.let { return it }
        return when (ctx.job.policy) {
            ConflictPolicy.SKIP -> ConflictAction.SKIP
            ConflictPolicy.OVERWRITE -> ConflictAction.OVERWRITE
            ConflictPolicy.RENAME -> ConflictAction.RENAME
            ConflictPolicy.ASK -> ctx.askMutex.withLock {
                ctx.sticky ?: run {
                    ctx.tracker.waitingForInput = true
                    val d = try { conflictHandler.resolve(Conflict(ctx.job.id, item.id, item.name, source, existing)) } finally { ctx.tracker.waitingForInput = false }
                    if (d.cancelJob) { cancel(ctx.job.id); throw CancellationException("cancelled by user") }
                    if (d.applyToAll) ctx.sticky = d.action
                    d.action
                }
            }
        }
    }

    private suspend fun finalizeJob(ctx: RunCtx) {
        val job = ctx.job
        val rootAllDone = HashMap<Int, Boolean>()
        var after = 0L
        while (true) {
            val page = store.itemsPage(job.id, after, 200)
            if (page.isEmpty()) break
            for (i in page) { rootAllDone[i.rootIndex] = (rootAllDone[i.rootIndex] ?: true) && i.state == ItemState.DONE; after = i.id }
        }
        if (job.mode == TransferMode.MOVE) {
            for (s in store.sources(job.id)) {
                if (s.isDirectory && rootAllDone[s.index] == true) try { ctx.src.delete(s.id) } catch (_: FsException) { }
            }
        }
        val st = store.stats(job.id)
        val state = if (st.failedTotal > 0) JobState.COMPLETED_WITH_ERRORS else JobState.COMPLETED
        val summary = if (st.failedTotal > 0) failureSummary(job.id, st) else null
        store.getJob(job.id)?.let {
            store.updateJob(it.copy(
                state = state, finishedAt = clock(), error = summary,
                doneBytes = st.doneBytes, totalBytes = st.totalBytes, doneItems = st.doneFiles, totalItems = st.totalFiles,
                failedItems = st.failedTotal, skippedItems = st.skippedFiles,
            ))
        }
    }

    private suspend fun failureSummary(jobId: Long, st: ItemStats): String {
        val parts = buildList {
            if (st.failedFiles > 0) add("${st.failedFiles} file(s)")
            if (st.failedDirs > 0) add("${st.failedDirs} folder(s)")
        }
        val first = store.failedItems(jobId, 1).firstOrNull()
        return parts.joinToString(" and ") + " failed" + (first?.let { ". First: ${it.name} — ${it.error ?: "error"}" } ?: "")
    }
}
