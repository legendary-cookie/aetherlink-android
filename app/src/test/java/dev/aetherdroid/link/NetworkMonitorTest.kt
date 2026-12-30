package dev.aetherdroid.link

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NetworkMonitorTest {
    @Test
    fun startStopLifecycleAndDebounceWorkCleanly() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        var count = 0
        val monitor = NetworkMonitor(ctx, debounceMs = 200L) { count += 1 }
        assertFalse(monitor.isRegistered())
        assertTrue(monitor.start())
        assertTrue(monitor.isRegistered())

        monitor.notifyDebounced(1_000L)
        monitor.notifyDebounced(1_050L) // debounced
        monitor.notifyDebounced(1_250L) // outside debounce window
        assertEquals(2, count)

        monitor.stop()
        assertFalse(monitor.isRegistered())
        monitor.notifyDebounced(2_000L) // ignored when stopped
        assertEquals(2, count)
    }
}
