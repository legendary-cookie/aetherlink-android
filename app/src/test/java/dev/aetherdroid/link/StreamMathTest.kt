package dev.aetherdroid.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class StreamMathTest {
    @Test
    fun fitModeNeverCrops16by9OnS22Ultra19by9Landscape() {
        // S22 Ultra landscape viewport (~2316 x 1080) showing 1280 x 720 Android game
        val box = StreamMath.computeVideoBox(2316f, 1080f, 1280, 720, DisplayScaleMode.Fit)
        assertTrue("top must not be negative (no cropping)", box.top >= -0.01f)
        assertTrue("bottom must fit inside container", box.top + box.height <= 1080.01f)
        assertEquals(1920f, box.width, 0.5f)
        assertEquals(1080f, box.height, 0.5f)
        assertEquals(198f, box.left, 0.5f)
        assertEquals(0f, box.top, 0.5f)
    }

    @Test
    fun fillModeCoversEntireUltrawideViewport() {
        val box = StreamMath.computeVideoBox(2316f, 1080f, 1280, 720, DisplayScaleMode.Fill)
        assertTrue(box.width >= 2315.9f)
        assertTrue(box.height >= 1079.9f)
    }

    @Test
    fun mapScreenToGuestRejectsLetterboxAndMapsCenterAccurately() {
        val box = StreamMath.computeVideoBox(2316f, 1080f, 1280, 720, DisplayScaleMode.Fit)
        // Left letterbox bar is 0..198px
        assertNull(StreamMath.mapScreenToGuest(50f, 540f, box, 1280, 720))
        // Exact center of viewport -> (640, 360)
        val center = StreamMath.mapScreenToGuest(1158f, 540f, box, 1280, 720)
        assertNotNull(center)
        assertEquals(640, center!!.first)
        assertEquals(360, center.second)
    }

    @Test
    fun analogStickClampsKnobToCircleAndAppliesDeadzone() {
        val dead = StreamMath.computeAnalogVector(3f, 4f, maxRadius = 100f, deadzone = 0.14f)
        assertEquals(0f, dead.normX, 1e-4f)
        assertEquals(0f, dead.normY, 1e-4f)

        val diag = StreamMath.computeAnalogVector(300f, 300f, maxRadius = 100f, deadzone = 0.14f)
        assertEquals(100f, hypot(diag.knobDx, diag.knobDy), 0.1f)
        assertEquals(1f, hypot(diag.normX, diag.normY), 0.01f)
    }

    @Test
    fun zoomedDesktopTapInvertsScaleAndPanAndRejectsLetterbox() {
        val box = StreamMath.computeVideoBox(2000f, 1000f, 1280, 720, DisplayScaleMode.Fit)
        // At 1x scale, left letterbox tap returns null (never clamped to edge!)
        assertNull(StreamMath.mapZoomedScreenToNorm(10f, 500f, 2000f, 1000f, box, 1f, 0f, 0f))

        // At 2x scale panned +200px right, screen point (1200, 500) maps back to exact center (0.5, 0.5)
        val pt = StreamMath.mapZoomedScreenToNorm(1200f, 500f, 2000f, 1000f, box, 2f, 200f, 0f)
        assertNotNull(pt)
        assertEquals(0.5f, pt!!.first, 0.005f)
        assertEquals(0.5f, pt.second, 0.005f)
    }

    @Test
    fun transportPolicyAllowsHttpsLoopbackAndTailscaleButBlocksCleartextPublic() {
        assertTrue(StreamMath.isTransportAllowed("https://remote.aetherdroid.dev"))
        assertTrue(StreamMath.isTransportAllowed("http://127.0.0.1:47290"))
        assertTrue(StreamMath.isTransportAllowed("http://localhost:47290"))
        assertTrue(StreamMath.isTransportAllowed("http://100.85.14.94:47290"))
        assertTrue(!StreamMath.isTransportAllowed("http://192.168.1.50:47290"))
        assertTrue(!StreamMath.isTransportAllowed("http://example.com:47290"))
    }
}
