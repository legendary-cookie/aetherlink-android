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
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()
    private val queue = ArrayDeque<QueuedInputTask>()
    private var signal = CompletableDeferred<Unit>()
    private var closed = false
    private val droppedContinuousCount = AtomicInteger(0)
    private val droppedEssentialPressCount = AtomicInteger(0)
    private val droppedReleaseCount = AtomicInteger(0)

    val droppedContinuous: Int get() = droppedContinuousCount.get()
    val droppedEssential: Int get() = droppedEssentialPressCount.get()
    val droppedReleases: Int get() = droppedReleaseCount.get()

    val workerJob = scope.launch {
        try {
            while (true) {
                val next = dequeueOrAwait() ?: break
                runCatching { next.task() }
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
                    queue.addLast(QueuedInputTask(InputPriority.ESSENTIAL, task))
                }
                InputPriority.ESSENTIAL_RELEASE -> {
                    if (queue.size >= maxCapacity) {
                        if (evictOldestWithPriorityLocked(InputPriority.CONTINUOUS)) {
                            droppedContinuousCount.incrementAndGet()
                        } else if (queue.size >= maxCapacity + essentialReserve &&
                            evictOldestWithPriorityLocked(InputPriority.ESSENTIAL)
                        ) {
                            droppedEssentialPressCount.incrementAndGet()
                        }
                    }
                    // Releases are ALWAYS accepted so touch-up / key-up / stick-zero can NEVER stick.
                    queue.addLast(QueuedInputTask(InputPriority.ESSENTIAL_RELEASE, task))
                }
            }
            signal.complete(Unit)
            return true
        }
    }

    /**
     * Atomically stop accepting new input, discard stale queued CONTINUOUS moves,
     * enqueue `releaseTask` as the guaranteed LAST release operation, and drain cleanly.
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
            queue.addLast(QueuedInputTask(InputPriority.ESSENTIAL_RELEASE, releaseTask))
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
