package app.sharehop.transfer

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe byte/file accounting for one job run. [sample] must be called from one coroutine
 * (the engine's sampler) and computes an exponentially smoothed throughput.
 */
class ProgressTracker(
    totalBytes: Long, totalFiles: Int, doneBytes: Long, doneFiles: Int,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val smoothing: Double = 0.3,
) {
    private val total = AtomicLong(totalBytes)
    private val done = AtomicLong(doneBytes)
    private val files = AtomicInteger(totalFiles)
    private val filesDone = AtomicInteger(doneFiles)
    private val perItem = ConcurrentHashMap<Long, AtomicLong>()
    private val names = ConcurrentHashMap<Long, String>()
    @Volatile var waitingForInput: Boolean = false

    private var lastTime = clock()
    private var lastBytes = doneBytes
    private var speed = 0.0

    /** Sets the bytes counted for an item (e.g. when an attempt starts from a resume offset or restarts). */
    fun setItemBytes(id: Long, persisted: Long, value: Long, name: String? = null) {
        val a = perItem.computeIfAbsent(id) { AtomicLong(persisted) }
        done.addAndGet(value - a.getAndSet(value))
        if (name != null) names[id] = name
    }

    fun addItemBytes(id: Long, n: Long) {
        perItem[id]?.addAndGet(n)
        done.addAndGet(n)
    }

    fun adjustTotal(delta: Long) { total.addAndGet(delta) }

    fun itemDone(id: Long) { names.remove(id); filesDone.incrementAndGet() }

    /**
     * A failed or skipped FILE stops counting towards the totals so the bar can still reach 100%.
     * [persistedBytes] is what this item contributed to the initial [doneBytes] (its persisted progress at run start);
     * it is used when the item never reported progress in this run. Never call this for folders.
     */
    fun itemDropped(id: Long, size: Long, persistedBytes: Long = 0) {
        names.remove(id)
        val counted = perItem.remove(id)?.get() ?: persistedBytes
        done.addAndGet(-counted)
        total.addAndGet(-maxOf(size, 0L))
        files.decrementAndGet()
    }

    fun sample(): JobProgress {
        val now = clock()
        val bytes = done.get()
        val dt = now - lastTime
        if (dt > 0) {
            val inst = (bytes - lastBytes).coerceAtLeast(0) * 1000.0 / dt
            speed = if (speed == 0.0) inst else smoothing * inst + (1 - smoothing) * speed
            lastTime = now; lastBytes = bytes
        }
        val remaining = (total.get() - bytes).coerceAtLeast(0)
        val eta = if (speed >= 1.0 && remaining > 0) (remaining / speed).toLong() else null
        return JobProgress(0, bytes, total.get(), filesDone.get(), files.get(), speed.toLong(), eta, names.values.sorted().take(3), waitingForInput)
    }
}
