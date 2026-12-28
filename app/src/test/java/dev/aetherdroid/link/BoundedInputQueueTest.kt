package dev.aetherdroid.link

import kotlinx.coroutines.asCoroutineDispatcher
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

        queue.enqueue(InputPriority.ESSENTIAL) {
            delivered.add("DOWN-0")
            gate.await(5, TimeUnit.SECONDS)
        }
        for (i in 1..300) {
            queue.enqueue(InputPriority.CONTINUOUS) { delivered.add("MOVE-$i") }
            if (i == 50) queue.enqueue(InputPriority.ESSENTIAL) { delivered.add("KEY-A-DOWN") }
            if (i == 100) queue.enqueue(InputPriority.ESSENTIAL_RELEASE) { delivered.add("KEY-A-UP") }
            if (i == 200) queue.enqueue(InputPriority.ESSENTIAL_RELEASE) { delivered.add("UP-0") }
            if (i == 280) queue.enqueue(InputPriority.ESSENTIAL_RELEASE) { delivered.add("STICK-RELEASE") }
        }
        queue.closeWithRelease { delivered.add("RELEASE-ALL") }
        gate.countDown()
        queue.workerJob.join()

        assertTrue("expected continuous moves to be evicted under backpressure", queue.droppedContinuous > 200)
        assertEquals("zero releases may ever be dropped", 0, queue.droppedReleases)

        val essentials = delivered.filter { !it.startsWith("MOVE-") }
        assertEquals(
            listOf("DOWN-0", "KEY-A-DOWN", "KEY-A-UP", "UP-0", "STICK-RELEASE", "RELEASE-ALL"),
            essentials,
        )
        assertEquals("RELEASE-ALL", delivered.last())
    }

    @Test
    fun extremeEssentialPressFloodStillNeverDropsAnyReleaseTransition() = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val queue = BoundedInputQueue(
            dispatcher = exec.asCoroutineDispatcher(),
            maxCapacity = 8,
            essentialReserve = 8,
            onCloseDispatcher = { exec.shutdown() },
        )

        val delivered = Collections.synchronizedList(mutableListOf<String>())
        val gate = CountDownLatch(1)

        queue.enqueue(InputPriority.ESSENTIAL) {
            delivered.add("BLOCKER")
            gate.await(5, TimeUnit.SECONDS)
        }
        val expectedReleases = mutableListOf<String>()
        for (i in 1..100) {
            queue.enqueue(InputPriority.ESSENTIAL) { delivered.add("PRESS-$i") }
            if (i % 10 == 0) {
                val rel = "RELEASE-$i"
                expectedReleases.add(rel)
                queue.enqueue(InputPriority.ESSENTIAL_RELEASE) { delivered.add(rel) }
            }
        }
        queue.closeWithRelease { delivered.add("FINAL-RELEASE") }
        expectedReleases.add("FINAL-RELEASE")
        gate.countDown()
        queue.workerJob.join()

        assertEquals("ESSENTIAL_RELEASE must NEVER be dropped even under press saturation", 0, queue.droppedReleases)
        assertTrue("oldest presses should be evicted to protect queue bound", queue.droppedEssential > 50)
        val actualReleases = delivered.filter { it.startsWith("RELEASE-") || it == "FINAL-RELEASE" }
        assertEquals(expectedReleases, actualReleases)
    }

    @Test
    fun releaseQueueIsStrictlyBoundedCoalescesDuplicatesAndAlwaysRunsFinalRelease() = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val queue = BoundedInputQueue(
            dispatcher = exec.asCoroutineDispatcher(),
            maxCapacity = 4,
            essentialReserve = 4,
            releaseReserve = 4,
            onCloseDispatcher = { exec.shutdown() },
        )

        val delivered = Collections.synchronizedList(mutableListOf<String>())
        val gate = CountDownLatch(1)

        queue.enqueue(InputPriority.ESSENTIAL) {
            delivered.add("BLOCKER")
            gate.await(5, TimeUnit.SECONDS)
        }
        // Coalesced redundant releases share one slot
        for (i in 1..20) {
            queue.enqueue(InputPriority.ESSENTIAL_RELEASE, "stick-zero") {
                delivered.add("COALESCED-$i")
            }
        }
        // Unique release flood strictly bounded by hardBound (12)
        for (i in 1..40) {
            queue.enqueue(InputPriority.ESSENTIAL_RELEASE, "rel-$i") {
                delivered.add("REL-$i")
            }
        }
        queue.closeWithRelease { delivered.add("FINAL-RELEASE") }
        gate.countDown()
        queue.workerJob.join()

        assertTrue("redundant stick-zero releases must coalesce", queue.coalescedReleases >= 19)
        assertTrue("release flood must respect hardBound", queue.droppedReleases > 0)
        assertTrue(
            "delivered queued items (excluding blocker & final release) must not exceed hardBound",
            delivered.count { it.startsWith("REL-") || it.startsWith("COALESCED-") } <= queue.hardBound,
        )
        assertEquals("FINAL-RELEASE", delivered.last())
    }

    @Test
    fun failedEssentialAndFinalReleasesRetryUntilAcknowledged() = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val queue = BoundedInputQueue(
            dispatcher = exec.asCoroutineDispatcher(),
            onCloseDispatcher = { exec.shutdown() },
        )
        var attempts = 0
        var succeeded = false
        queue.closeWithRelease {
            attempts++
            if (attempts < 3) throw IllegalStateException("transient release failure #$attempts")
            succeeded = true
        }
        queue.workerJob.join()
        assertEquals("final release should retry transient failures", 3, attempts)
        assertTrue("final release should succeed on retry", succeeded)
    }
}
