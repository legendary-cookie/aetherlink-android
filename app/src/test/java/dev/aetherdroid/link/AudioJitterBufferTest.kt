package dev.aetherdroid.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioJitterBufferTest {
    private fun makeHeaderBytes(
        seq: Int,
        ptsUs: Long,
        codec: Int = AudioJitterBuffer.CODEC_PCM_S16LE_48K_STEREO,
        flags: Int = 0,
        payloadLen: Int = AudioJitterBuffer.DEFAULT_FRAME_BYTES,
    ): ByteArray {
        val bb = ByteBuffer.allocate(AudioJitterBuffer.HEADER_LEN).order(ByteOrder.LITTLE_ENDIAN)
        bb.put('A'.code.toByte())
        bb.put('E'.code.toByte())
        bb.put('T'.code.toByte())
        bb.put('H'.code.toByte())
        bb.putInt(seq)
        bb.putLong(ptsUs)
        bb.putShort(codec.toShort())
        bb.putShort(flags.toShort())
        bb.putInt(payloadLen)
        return bb.array()
    }

    private fun makeTonePcm(sampleValue: Short): ByteArray {
        val buf = ByteBuffer.allocate(AudioJitterBuffer.DEFAULT_FRAME_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        repeat(AudioJitterBuffer.DEFAULT_FRAME_BYTES / 2) { buf.putShort(sampleValue) }
        return buf.array()
    }

    @Test
    fun parsesValidHeaderAndRejectsCorruptOrOversizedFrames() {
        val raw = makeHeaderBytes(seq = 7, ptsUs = 1_234_567L, flags = 0x0002)
        val hdr = AudioJitterBuffer.parseHeader(raw)
        assertNotNull(hdr)
        assertEquals(7L, hdr!!.seq)
        assertEquals(1_234_567L, hdr.ptsUs)
        assertEquals(AudioJitterBuffer.DEFAULT_FRAME_BYTES, hdr.payloadLen)

        val badMagic = raw.copyOf().also { it[0] = 'X'.code.toByte() }
        assertNull(AudioJitterBuffer.parseHeader(badMagic))

        val huge = makeHeaderBytes(seq = 8, ptsUs = 0L, payloadLen = 999_999)
        assertNull(AudioJitterBuffer.parseHeader(huge))
    }

    @Test
    fun reordersPacketsConcealsLossWithFadeAndCapsOverrun() {
        val jb = AudioJitterBuffer(targetFrames = 2, maxFrames = 4)

        // Push out-of-order seq 2 then seq 1 -> primes at 2 frames and plays seq 1 first
        val p2 = AudioPacket(AudioFrameHeader(2, 20_000, 1, 0, 3840), makeTonePcm(2000))
        val p1 = AudioPacket(AudioFrameHeader(1, 0, 1, 0, 3840), makeTonePcm(1000))
        jb.push(p2)
        assertNull(jb.pop())
        jb.push(p1)

        val out1 = jb.pop()!!
        assertFalse(out1.concealed)
        assertEquals(0L, out1.ptsUs)

        val out2 = jb.pop()!!
        assertFalse(out2.concealed)
        assertEquals(20_000L, out2.ptsUs)

        // Next pop with empty buffer triggers smooth PLC attenuation (half of 2000 == 1000)
        val plc = jb.pop()!!
        assertTrue(plc.concealed)
        val firstSample = ByteBuffer.wrap(plc.pcmBytes, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short
        assertEquals(1000.toShort(), firstSample)

        // Pushing 8 packets into maxFrames=4 drops oldest excess frames cleanly
        for (seq in 10L..17L) {
            jb.push(AudioPacket(AudioFrameHeader(seq, seq * 20_000, 1, 0, 3840), makeTonePcm(500)))
        }
        assertTrue("overrun drops should trigger", jb.droppedOverrunFrames >= 4)

        // A/V offset calculation reflects difference between audio PTS and video clock
        val latest = jb.pop()!!
        val offset = jb.computeAvOffsetMs(videoStartClockUs = latest.ptsUs - 25_000L, elapsedVideoUs = 5_000L)
        assertEquals(20L, offset)
    }

    @Test
    fun videoClockSnapshotExtrapolatesMonotonicallyBetweenRenderedFrames() {
        val anchor = VideoClockSnapshot(
            serverStartClockUs = 1_000_000L,
            renderedElapsedUs = 500_000L,
            capturedMonoNs = 10_000_000_000L,
        )
        // 250 ms later (before next telemetry tick), video clock smoothly advances +250,000 us
        assertEquals(750_000L, anchor.currentExpectedElapsedUs(10_250_000_000L))
        // Stalled video stream clamps extrapolation to +2s rather than drifting forever
        assertEquals(2_500_000L, anchor.currentExpectedElapsedUs(20_000_000_000L))
    }

    @Test
    fun videoClockHeaderAnchorExcludesPreConnectSetupDelay() {
        // MediaCodec init + TLS handshake takes 250 ms before HTTP response headers arrive.
        val serverStartClockUs = 50_000_000L
        val streamClockBaseNs = 10_250_000_000L
        val firstFrameRenderedNs = 10_300_000_000L // 50 ms after HTTP headers arrived

        val anchor = VideoClockSnapshot.fromHeaderAnchor(
            serverStartClockUs = serverStartClockUs,
            streamClockBaseNs = streamClockBaseNs,
            renderedMonoNs = firstFrameRenderedNs,
        )
        assertEquals(50_000L, anchor.renderedElapsedUs)

        // Audio frame timestamped at serverStartClockUs + 50 ms should measure 0 ms A/V offset
        // rather than -250 ms of pre-connect bias.
        val jb = AudioJitterBuffer(targetFrames = 1, maxFrames = 4)
        jb.push(AudioPacket(AudioFrameHeader(1, serverStartClockUs + 50_000L, 1, 0, 3840), makeTonePcm(100)))
        jb.pop()
        assertEquals(0L, jb.computeAvOffsetMs(anchor.serverStartClockUs, anchor.renderedElapsedUs))
    }

    @Test
    fun normalizedFpsAccountsForActualElapsedWindowDuration() {
        // 30 fps stream firing window at 1033 ms (31 frames) or 1066 ms (32 frames) normalizes to 30 fps
        assertEquals(30, H264StreamPlayer.computeNormalizedFps(31, 1033L))
        assertEquals(30, H264StreamPlayer.computeNormalizedFps(32, 1066L))
        assertEquals(60, H264StreamPlayer.computeNormalizedFps(62, 1033L))
        assertEquals(0, H264StreamPlayer.computeNormalizedFps(0, 1000L))
        assertEquals(0, H264StreamPlayer.computeNormalizedFps(30, 0L))
    }
}
