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
    fun releaseOnlySaturationRespectsStrictAbsoluteQueueBoundAndDeliversFinalReleaseLast() = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val maxCap = 8
        val reserve = 8
        val totalBound = maxCap + reserve
        val delivered = Collections.synchronizedList(mutableListOf<String>())
        val queue = BoundedInputQueue(
            dispatcher = exec.asCoroutineDispatcher(),
            maxCapacity = maxCap,
            essentialReserve = reserve,
            fallbackReleaseAll = { delivered.add("FALLBACK-RELEASE-ALL") },
            onCloseDispatcher = { exec.shutdown() },
        )

        val gate = CountDownLatch(1)

        queue.enqueue(InputPriority.ESSENTIAL) {
            delivered.add("BLOCKER")
            gate.await(5, TimeUnit.SECONDS)
        }
        // Saturate with 200 DISTINCT release identities while consumer is blocked (R2-P1-03 regression)
        for (i in 1..200) {
            assertTrue(queue.enqueue(InputPriority.ESSENTIAL_RELEASE, releaseKey = "key-$i") { delivered.add("REL-$i") })
        }
        // Reserve dedicated final release slot without growing queue past totalBound
        queue.closeWithRelease { delivered.add("FINAL-RELEASE-ALL") }
        gate.countDown()
        queue.workerJob.join()

        assertTrue(
            "queue must NEVER exceed maxCapacity + essentialReserve ($totalBound), observed ${queue.maxObservedSize}",
            queue.maxObservedSize <= totalBound,
        )
        assertTrue("distinct release saturation must collapse into guaranteed fallbackReleaseAll", delivered.contains("FALLBACK-RELEASE-ALL"))
        assertTrue("coalescedReleases must reflect collapsed releases", queue.coalescedReleases > 150)
        assertEquals("zero silent drops when fallbackReleaseAll guarantees release", 0, queue.droppedReleases)
        assertEquals("FINAL-RELEASE-ALL", delivered.last())
    }

    @Test
    fun distinctReleasesWithoutFallbackAreHonestlyCountedNotSilentlyEvicted() = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val queue = BoundedInputQueue(
            dispatcher = exec.asCoroutineDispatcher(),
            maxCapacity = 4,
            essentialReserve = 4,
            onCloseDispatcher = { exec.shutdown() },
        )
        val delivered = Collections.synchronizedList(mutableListOf<String>())
        val gate = CountDownLatch(1)
        queue.enqueue(InputPriority.ESSENTIAL) {
            delivered.add("BLOCKER")
            gate.await(5, TimeUnit.SECONDS)
        }
        // 8 distinct releases fill totalBound=8; 9th distinct release with no fallback returns false & increments droppedReleases
        for (i in 1..12) {
            queue.enqueue(InputPriority.ESSENTIAL_RELEASE, releaseKey = "btn-$i") { delivered.add("REL-$i") }
        }
        // Same-key release DOES coalesce cleanly in place
        assertTrue(queue.enqueue(InputPriority.ESSENTIAL_RELEASE, releaseKey = "btn-1") { delivered.add("REL-1-UPDATED") })
        queue.close()
        gate.countDown()
        queue.workerJob.join()

        assertTrue("queue must stay <= 8", queue.maxObservedSize <= 8)
        assertEquals("4 excess distinct releases without fallback must be honestly counted", 4, queue.droppedReleases)
        assertEquals("1 matching-key release must coalesce cleanly", 1, queue.coalescedReleases)
        assertTrue(delivered.contains("REL-1-UPDATED"))
    }

    @Test
    fun failedReleaseTaskIsRetriedAndCounted() = runBlocking {
        val exec = Executors.newSingleThreadExecutor()
        val queue = BoundedInputQueue(
            dispatcher = exec.asCoroutineDispatcher(),
            maxCapacity = 8,
            essentialReserve = 8,
            onCloseDispatcher = { exec.shutdown() },
        )
        var attempts = 0
        queue.enqueue(InputPriority.ESSENTIAL_RELEASE) {
            attempts++
            if (attempts == 1) throw IllegalStateException("transient release error")
        }
        queue.close()
        queue.workerJob.join()

        assertEquals(2, attempts)
        assertEquals(1, queue.failedTasks)
    }
}
