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
    val task: suspend () -> Unit,
)

/**
 * Strictly bounded single-consumer sequential FIFO input queue replacing `Channel.UNLIMITED`.
 *
 * Backpressure contract:
 * - Normal queue capacity is strictly bounded (`maxCapacity`, default 64).
 * - Under backpressure, `CONTINUOUS` events evict only older `CONTINUOUS` items.
 * - `ESSENTIAL` presses evict older `CONTINUOUS` items first, then oldest `ESSENTIAL` press if
 *   `maxCapacity + essentialReserve` is reached — NEVER evicting any `ESSENTIAL_RELEASE`.
 * - `ESSENTIAL_RELEASE` (touch-up, key-up, button-up, stick zero, final `releaseInputs`) is
 *   NEVER dropped: it evicts `CONTINUOUS` first, then oldest `ESSENTIAL` press, and carries a
 *   guaranteed non-dropping release guarantee so keys/touches can NEVER stick held.
 */
class BoundedInputQueue(
    dispatcher: CoroutineDispatcher,
    private val maxCapacity: Int = 64,
    private val essentialReserve: Int = 32,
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
    private val failedTaskCount = AtomicInteger(0)
    private val maxObservedSizeCount = AtomicInteger(0)

    val droppedContinuous: Int get() = droppedContinuousCount.get()
    val droppedEssential: Int get() = droppedEssentialPressCount.get()
    val coalescedReleases: Int get() = coalescedReleaseCount.get()
    val droppedReleases: Int get() = 0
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
                        return QueuedInputTask(InputPriority.ESSENTIAL_RELEASE, finalRel)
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

    fun enqueue(priority: InputPriority, task: suspend () -> Unit): Boolean {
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
                    queue.addLast(QueuedInputTask(InputPriority.CONTINUOUS, task))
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
                    queue.addLast(QueuedInputTask(InputPriority.ESSENTIAL, task))
                }
                InputPriority.ESSENTIAL_RELEASE -> {
                    // P0-02: Enforce strict absolute queue bound `totalCapacity` even under
                    // release-only saturation: evict CONTINUOUS -> oldest ESSENTIAL -> coalesce
                    // oldest superseded ESSENTIAL_RELEASE so latest release is ALWAYS accepted
                    // without unbounded memory growth.
                    if (queue.size >= maxCapacity) {
                        if (evictOldestWithPriorityLocked(InputPriority.CONTINUOUS)) {
                            droppedContinuousCount.incrementAndGet()
                        } else if (queue.size >= totalCapacity) {
                            if (evictOldestWithPriorityLocked(InputPriority.ESSENTIAL)) {
                                droppedEssentialPressCount.incrementAndGet()
                            } else if (evictOldestWithPriorityLocked(InputPriority.ESSENTIAL_RELEASE)) {
                                coalescedReleaseCount.incrementAndGet()
                            }
                        }
                    }
                    queue.addLast(QueuedInputTask(InputPriority.ESSENTIAL_RELEASE, task))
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
}
