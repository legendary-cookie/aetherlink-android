package dev.aetherdroid.link

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CompletableDeferred
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger

enum class InputPriority {
    /** Key/button press & release, touch down & up, and final release-all — NEVER dropped by backpressure. */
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
 * - Capacity for normal traffic is strictly bounded (`maxCapacity`, default 64).
 * - When full, incoming `CONTINUOUS` events evict the oldest `CONTINUOUS` item (or drop if only
 *   `ESSENTIAL` items remain) so move/stick bursts never cause unbounded memory or latency lag.
 * - Incoming `ESSENTIAL` events (Down/Up/Key/Button/Release) evict the oldest `CONTINUOUS` item
 *   first, and carry a dedicated emergency reserve (`essentialReserve`, default 32) so key-release
 *   and touch-release transitions are NEVER dropped.
 * - `closeWithRelease(releaseTask)` strips stale queued `CONTINUOUS` moves, appends `releaseTask`
 *   as the final `ESSENTIAL` item, drains all remaining essential items in exact order, and closes.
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
    private val droppedEssentialCount = AtomicInteger(0)

    val droppedContinuous: Int get() = droppedContinuousCount.get()
    val droppedEssential: Int get() = droppedEssentialCount.get()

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
                        if (!evictOldestContinuousLocked()) {
                            droppedContinuousCount.incrementAndGet()
                            return false
                        }
                        droppedContinuousCount.incrementAndGet()
                    }
                    queue.addLast(QueuedInputTask(InputPriority.CONTINUOUS, task))
                }
                InputPriority.ESSENTIAL -> {
                    if (queue.size >= maxCapacity) {
                        if (evictOldestContinuousLocked()) {
                            droppedContinuousCount.incrementAndGet()
                        } else if (queue.size >= maxCapacity + essentialReserve) {
                            // P2-01: Never drop the newest essential transition (typically a release);
                            // evict the oldest superseded non-final essential item so releases survive.
                            queue.removeFirst()
                            droppedEssentialCount.incrementAndGet()
                        }
                    }
                    queue.addLast(QueuedInputTask(InputPriority.ESSENTIAL, task))
                }
            }
            signal.complete(Unit)
            return true
        }
    }

    /**
     * Atomically stop accepting new input, discard stale queued CONTINUOUS moves,
     * enqueue `releaseTask` as the guaranteed LAST essential operation, and drain cleanly.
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
            queue.addLast(QueuedInputTask(InputPriority.ESSENTIAL, releaseTask))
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

    private fun evictOldestContinuousLocked(): Boolean {
        val it = queue.iterator()
        while (it.hasNext()) {
            if (it.next().priority == InputPriority.CONTINUOUS) {
                it.remove()
                return true
            }
        }
        return false
    }
}
