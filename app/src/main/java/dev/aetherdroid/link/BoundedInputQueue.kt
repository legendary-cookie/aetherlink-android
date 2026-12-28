package dev.aetherdroid.link

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger

enum class InputPriority {
    /** Key/button/touch release, stick recenter, and final release-all — NEVER dropped under any backpressure. */
    ESSENTIAL_RELEASE,
    /** Key/button press and touch down transitions — preserved ahead of continuous traffic. */
    ESSENTIAL,
    /** Continuous pointer drags and analog stick updates — safely coalesced/evicted under backpressure. */
    CONTINUOUS,
}

private data class QueuedInputTask(
    val priority: InputPriority,
    val releaseKey: String? = null,
    val task: suspend () -> Unit,
)

/**
 * Strictly bounded single-consumer sequential FIFO input queue replacing `Channel.UNLIMITED`.
 *
 * Backpressure contract (P0-02 / R2-P1-03):
 * - Normal queue capacity is strictly bounded (`maxCapacity`, default 64); absolute queue capacity
 *   is strictly bounded to `maxCapacity + essentialReserve` (default 96) with a separate O(1) slot
 *   for `closeWithRelease`.
 * - Under backpressure, `CONTINUOUS` events evict only older `CONTINUOUS` items.
 * - `ESSENTIAL` presses evict older `CONTINUOUS` items first, then oldest `ESSENTIAL` press —
 *   NEVER evicting any `ESSENTIAL_RELEASE`.
 * - Under release-only saturation (`queue.size >= totalCapacity`):
 *   1. If `releaseKey != null` matches an existing queued `ESSENTIAL_RELEASE`, that identical
 *      release identity is coalesced in place (zero lost release identities).
 *   2. Else if `fallbackReleaseAll != null`, accumulated releases collapse into a single guaranteed
 *      `fallbackReleaseAll` task so NO held key/button/pointer can stick while staying strictly O(1).
 *   3. Else (distinct releases with no `fallbackReleaseAll`), the excess release is honestly
 *      rejected and counted in `droppedReleases` instead of silently discarding an older identity.
 */
class BoundedInputQueue(
    dispatcher: CoroutineDispatcher,
    private val maxCapacity: Int = 64,
    private val essentialReserve: Int = 32,
    private val fallbackReleaseAll: (suspend () -> Unit)? = null,
    private val onCloseDispatcher: () -> Unit = {},
) {
    private val totalCapacity: Int = (maxCapacity.coerceAtLeast(1) + essentialReserve.coerceAtLeast(1))
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()
    private val queue = ArrayDeque<QueuedInputTask>()
    private var pendingFinalRelease: (suspend () -> Unit)? = null
    private var signal = CompletableDeferred<Unit>()
    private var closed = false
    private val droppedContinuousCount = AtomicInteger(0)
    private val droppedEssentialPressCount = AtomicInteger(0)
    private val coalescedReleaseCount = AtomicInteger(0)
    private val droppedReleaseCount = AtomicInteger(0)
    private val failedTaskCount = AtomicInteger(0)
    private val maxObservedSizeCount = AtomicInteger(0)

    val droppedContinuous: Int get() = droppedContinuousCount.get()
    val droppedEssential: Int get() = droppedEssentialPressCount.get()
    val coalescedReleases: Int get() = coalescedReleaseCount.get()
    val droppedReleases: Int get() = droppedReleaseCount.get()
    val failedTasks: Int get() = failedTaskCount.get()
    val maxObservedSize: Int get() = maxObservedSizeCount.get()

    val workerJob = scope.launch {
        try {
            while (true) {
                val next = dequeueOrAwait() ?: break
                val res = runCatching { next.task() }
                if (res.isFailure) {
                    failedTaskCount.incrementAndGet()
                    // P2-06: Retry failed essential release once before counting failure.
                    if (next.priority == InputPriority.ESSENTIAL_RELEASE) {
                        runCatching { next.task() }
                    }
                }
            }
        } finally {
            scope.cancel()
            onCloseDispatcher()
        }
    }

    private suspend fun dequeueOrAwait(): QueuedInputTask? {
        while (true) {
            val waitSignal: CompletableDeferred<Unit>
            synchronized(lock) {
                if (queue.isNotEmpty()) {
                    return queue.removeFirst()
                }
                if (closed) {
                    val finalRel = pendingFinalRelease
                    if (finalRel != null) {
                        pendingFinalRelease = null
                        return QueuedInputTask(InputPriority.ESSENTIAL_RELEASE, "final_release", finalRel)
                    }
                    return null
                }
                if (signal.isCompleted) {
                    signal = CompletableDeferred()
                }
                waitSignal = signal
            }
            waitSignal.await()
        }
    }

    private fun recordQueueHighWaterLocked() {
        val sz = queue.size
        var cur = maxObservedSizeCount.get()
        while (sz > cur && !maxObservedSizeCount.compareAndSet(cur, sz)) {
            cur = maxObservedSizeCount.get()
        }
    }

    fun enqueue(
        priority: InputPriority,
        releaseKey: String? = null,
        task: suspend () -> Unit,
    ): Boolean {
        synchronized(lock) {
            if (closed) return false
            when (priority) {
                InputPriority.CONTINUOUS -> {
                    if (queue.size >= maxCapacity) {
                        if (!evictOldestWithPriorityLocked(InputPriority.CONTINUOUS)) {
                            droppedContinuousCount.incrementAndGet()
                            return false
                        }
                        droppedContinuousCount.incrementAndGet()
                    }
                    queue.addLast(QueuedInputTask(InputPriority.CONTINUOUS, null, task))
                }
                InputPriority.ESSENTIAL -> {
                    if (queue.size >= maxCapacity) {
                        if (evictOldestWithPriorityLocked(InputPriority.CONTINUOUS)) {
                            droppedContinuousCount.incrementAndGet()
                        } else if (queue.size >= totalCapacity) {
                            // Only evict an older ESSENTIAL press, NEVER an ESSENTIAL_RELEASE!
                            if (evictOldestWithPriorityLocked(InputPriority.ESSENTIAL)) {
                                droppedEssentialPressCount.incrementAndGet()
                            } else {
                                droppedEssentialPressCount.incrementAndGet()
                                return false
                            }
                        }
                    }
                    queue.addLast(QueuedInputTask(InputPriority.ESSENTIAL, null, task))
                }
                InputPriority.ESSENTIAL_RELEASE -> {
                    // R2-P1-03: Preserve distinct release identities under strict absolute cap:
                    // (1) evict CONTINUOUS, (2) evict ESSENTIAL press, (3) coalesce matching releaseKey,
                    // (4) collapse into guaranteed fallbackReleaseAll, else (5) honestly reject & count.
                    if (queue.size >= maxCapacity) {
                        if (evictOldestWithPriorityLocked(InputPriority.CONTINUOUS)) {
                            droppedContinuousCount.incrementAndGet()
                        } else if (queue.size >= totalCapacity) {
                            if (evictOldestWithPriorityLocked(InputPriority.ESSENTIAL)) {
                                droppedEssentialPressCount.incrementAndGet()
                            } else if (releaseKey != null && evictMatchingReleaseKeyLocked(releaseKey)) {
                                coalescedReleaseCount.incrementAndGet()
                            } else if (fallbackReleaseAll != null) {
                                val removed = removeAllReleasesLocked()
                                coalescedReleaseCount.addAndGet(removed + 1)
                                queue.addLast(
                                    QueuedInputTask(
                                        InputPriority.ESSENTIAL_RELEASE,
                                        "__release_all__",
                                        fallbackReleaseAll,
                                    ),
                                )
                                recordQueueHighWaterLocked()
                                signal.complete(Unit)
                                return true
                            } else {
                                droppedReleaseCount.incrementAndGet()
                                return false
                            }
                        }
                    }
                    queue.addLast(QueuedInputTask(InputPriority.ESSENTIAL_RELEASE, releaseKey, task))
                }
            }
            recordQueueHighWaterLocked()
            signal.complete(Unit)
            return true
        }
    }

    /**
     * Atomically stop accepting new input, discard stale queued CONTINUOUS moves,
     * reserve the dedicated `pendingFinalRelease` slot (strictly O(1), independent of `queue` cap),
     * and drain cleanly so `releaseTask` ALWAYS executes last.
     */
    fun closeWithRelease(releaseTask: suspend () -> Unit) {
        synchronized(lock) {
            if (closed) return
            closed = true
            val it = queue.iterator()
            while (it.hasNext()) {
                if (it.next().priority == InputPriority.CONTINUOUS) {
                    it.remove()
                    droppedContinuousCount.incrementAndGet()
                }
            }
            pendingFinalRelease = releaseTask
            signal.complete(Unit)
        }
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            signal.complete(Unit)
        }
    }

    private fun evictOldestWithPriorityLocked(target: InputPriority): Boolean {
        val it = queue.iterator()
        while (it.hasNext()) {
            if (it.next().priority == target) {
                it.remove()
                return true
            }
        }
        return false
    }

    private fun evictMatchingReleaseKeyLocked(key: String): Boolean {
        val it = queue.iterator()
        while (it.hasNext()) {
            val item = it.next()
            if (item.priority == InputPriority.ESSENTIAL_RELEASE && item.releaseKey == key) {
                it.remove()
                return true
            }
        }
        return false
    }

    private fun removeAllReleasesLocked(): Int {
        var removed = 0
        val it = queue.iterator()
        while (it.hasNext()) {
            if (it.next().priority == InputPriority.ESSENTIAL_RELEASE) {
                it.remove()
                removed++
            }
        }
        return removed
    }
}
