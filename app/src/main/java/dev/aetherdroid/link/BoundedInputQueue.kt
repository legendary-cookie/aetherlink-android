package dev.aetherdroid.link

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
    val coalesceKey: String? = null,
    val task: suspend () -> Unit,
)

/**
 * Strictly bounded single-consumer sequential FIFO input queue replacing `Channel.UNLIMITED` (P2-02).
 *
 * Backpressure contract:
 * - Total pending queue size is strictly bounded by `maxCapacity + essentialReserve + releaseReserve`
 *   (no unbounded growth under any priority).
 * - Under backpressure, `CONTINUOUS` events evict only older `CONTINUOUS` items.
 * - `ESSENTIAL` presses evict older `CONTINUOUS` items first, then oldest `ESSENTIAL` press up to
 *   `maxCapacity + essentialReserve` — NEVER evicting any `ESSENTIAL_RELEASE`.
 * - `ESSENTIAL_RELEASE` supports `coalesceKey` deduplication (replacing stale queued releases for
 *   the same key/control) and evicts `CONTINUOUS` -> `ESSENTIAL` -> oldest `ESSENTIAL_RELEASE`
 *   at the hard `releaseReserve` ceiling, while `closeWithRelease` holds a dedicated final slot
 *   guaranteed to execute last on shutdown.
 */
class BoundedInputQueue(
    dispatcher: CoroutineDispatcher,
    private val maxCapacity: Int = 64,
    private val essentialReserve: Int = 32,
    private val releaseReserve: Int = 16,
    private val onCloseDispatcher: () -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()
    private val queue = ArrayDeque<QueuedInputTask>()
    private var finalReleaseTask: (suspend () -> Unit)? = null
    private var signal = CompletableDeferred<Unit>()
    private var closed = false
    private val droppedContinuousCount = AtomicInteger(0)
    private val droppedEssentialPressCount = AtomicInteger(0)
    private val droppedReleaseCount = AtomicInteger(0)
    private val coalescedReleaseCount = AtomicInteger(0)

    val droppedContinuous: Int get() = droppedContinuousCount.get()
    val droppedEssential: Int get() = droppedEssentialPressCount.get()
    val droppedReleases: Int get() = droppedReleaseCount.get()
    val coalescedReleases: Int get() = coalescedReleaseCount.get()
    val hardBound: Int get() = maxCapacity + essentialReserve + releaseReserve

    val workerJob = scope.launch {
        try {
            while (true) {
                val next = dequeueOrAwait() ?: break
                if (next.priority == InputPriority.ESSENTIAL_RELEASE) {
                    // P2-02: Retry failed essential/final releases (up to 3 attempts) so transient
                    // network/unacknowledged release errors do not silently leave inputs stuck held.
                    val delaysMs = longArrayOf(0L, 40L, 100L)
                    for (attempt in delaysMs.indices) {
                        if (delaysMs[attempt] > 0L) delay(delaysMs[attempt])
                        val res = runCatching { next.task() }
                        if (res.isSuccess) break
                    }
                } else {
                    runCatching { next.task() }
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
                val finalTask = finalReleaseTask
                if (finalTask != null) {
                    finalReleaseTask = null
                    return QueuedInputTask(InputPriority.ESSENTIAL_RELEASE, "final-release", finalTask)
                }
                if (closed) {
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

    fun enqueue(
        priority: InputPriority,
        coalesceKey: String? = null,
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
                    queue.addLast(QueuedInputTask(InputPriority.CONTINUOUS, coalesceKey, task))
                }
                InputPriority.ESSENTIAL -> {
                    if (queue.size >= maxCapacity) {
                        if (evictOldestWithPriorityLocked(InputPriority.CONTINUOUS)) {
                            droppedContinuousCount.incrementAndGet()
                        } else if (queue.size >= maxCapacity + essentialReserve) {
                            // Only evict an older ESSENTIAL press, NEVER an ESSENTIAL_RELEASE!
                            if (evictOldestWithPriorityLocked(InputPriority.ESSENTIAL)) {
                                droppedEssentialPressCount.incrementAndGet()
                            } else {
                                droppedEssentialPressCount.incrementAndGet()
                                return false
                            }
                        }
                    }
                    queue.addLast(QueuedInputTask(InputPriority.ESSENTIAL, coalesceKey, task))
                }
                InputPriority.ESSENTIAL_RELEASE -> {
                    // Coalesce redundant queued releases for the same control/key first.
                    if (coalesceKey != null && removeMatchingReleaseLocked(coalesceKey)) {
                        coalescedReleaseCount.incrementAndGet()
                    }
                    if (queue.size >= maxCapacity) {
                        if (evictOldestWithPriorityLocked(InputPriority.CONTINUOUS)) {
                            droppedContinuousCount.incrementAndGet()
                        } else if (queue.size >= maxCapacity + essentialReserve &&
                            evictOldestWithPriorityLocked(InputPriority.ESSENTIAL)
                        ) {
                            droppedEssentialPressCount.incrementAndGet()
                        } else if (queue.size >= hardBound) {
                            // Strictly enforce hard upper bound by evicting oldest release before appending newest.
                            if (evictOldestWithPriorityLocked(InputPriority.ESSENTIAL_RELEASE)) {
                                droppedReleaseCount.incrementAndGet()
                            } else {
                                droppedReleaseCount.incrementAndGet()
                                return false
                            }
                        }
                    }
                    queue.addLast(QueuedInputTask(InputPriority.ESSENTIAL_RELEASE, coalesceKey, task))
                }
            }
            signal.complete(Unit)
            return true
        }
    }

    /**
     * Atomically stop accepting new input, discard stale queued CONTINUOUS moves,
     * reserve the dedicated final release slot (guaranteed even if queue is at hardBound),
     * and drain cleanly.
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
            finalReleaseTask = releaseTask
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

    private fun removeMatchingReleaseLocked(key: String): Boolean {
        val it = queue.iterator()
        while (it.hasNext()) {
            val item = it.next()
            if (item.priority == InputPriority.ESSENTIAL_RELEASE && item.coalesceKey == key) {
                it.remove()
                return true
            }
        }
        return false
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
