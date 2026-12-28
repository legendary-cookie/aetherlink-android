package dev.aetherdroid.link

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BoundedInputQueueTest {
    @Test
    fun floodOfContinuousMovesDropsMovesButPreserves100PercentOfEssentialAndFinalRelease() = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val queue = BoundedInputQueue(
            dispatcher = exec.asCoroutineDispatcher(),
            maxCapacity = 16,
            essentialReserve = 16,
            onCloseDispatcher = { exec.shutdown() },
        )

        val delivered = Collections.synchronizedList(mutableListOf<String>())
        val gate = CountDownLatch(1)

        // Block the single consumer on item 0 while we flood 300 CONTINUOUS moves + 8 ESSENTIAL transitions
        queue.enqueue(InputPriority.ESSENTIAL) {
            delivered.add("DOWN-0")
            gate.await(5, TimeUnit.SECONDS)
        }
        for (i in 1..300) {
            queue.enqueue(InputPriority.CONTINUOUS) { delivered.add("MOVE-$i") }
            if (i == 50) queue.enqueue(InputPriority.ESSENTIAL) { delivered.add("KEY-A-DOWN") }
            if (i == 100) queue.enqueue(InputPriority.ESSENTIAL) { delivered.add("KEY-A-UP") }
            if (i == 200) queue.enqueue(InputPriority.ESSENTIAL) { delivered.add("UP-0") }
            if (i == 280) queue.enqueue(InputPriority.ESSENTIAL) { delivered.add("STICK-RELEASE") }
        }
        queue.closeWithRelease { delivered.add("RELEASE-ALL") }
        gate.countDown()
        queue.workerJob.join()

        assertTrue("expected continuous moves to be evicted under backpressure", queue.droppedContinuous > 200)
        assertEquals("zero essential transitions may ever be dropped", 0, queue.droppedEssential)

        val essentials = delivered.filter { !it.startsWith("MOVE-") }
        assertEquals(
            listOf("DOWN-0", "KEY-A-DOWN", "KEY-A-UP", "UP-0", "STICK-RELEASE", "RELEASE-ALL"),
            essentials,
        )
        assertEquals("RELEASE-ALL", delivered.last())
    }
}
