package dev.aetherdroid.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

        // P2-05: Strict v1 fixed 3,840-byte payload length enforcement
        val wrongSmall = makeHeaderBytes(seq = 9, ptsUs = 0L, payloadLen = 100)
        assertNull(AudioJitterBuffer.parseHeader(wrongSmall))
        val wrongLarge = makeHeaderBytes(seq = 10, ptsUs = 0L, payloadLen = 4096)
        assertNull(AudioJitterBuffer.parseHeader(wrongLarge))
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

        // P2-05: reset() must clear session timing & statistics completely
        jb.reset()
        assertEquals(0, jb.currentDepth())
        assertEquals(0, jb.droppedOverrunFrames)
        assertEquals(0, jb.concealedLossFrames)
        assertEquals(0, jb.receivedFrames)
        assertEquals(0L, jb.computeAvOffsetMs(1_000_000L))
    }

    @Test
    fun bidirectionalAvDriftCorrectionAndContinuousVideoClock() {
        val jb = AudioJitterBuffer(targetFrames = 2, maxFrames = 6)
        val basePts = 2_000_000L
        for (i in 0..3) {
            jb.push(AudioPacket(AudioFrameHeader(i + 1L, basePts + i * 20_000L, 1, 0, 3840), makeTonePcm(800)))
        }

        // Video ahead of audio by 100 ms (audio lags -100 ms) -> DROP_ONE
        assertEquals(AvDriftAction.DROP_ONE, jb.decideDriftAction(basePts + 100_000L))
        // Audio ahead of video by 100 ms (audio leads +100 ms) -> HOLD_ONE
        assertEquals(AvDriftAction.HOLD_ONE, jb.decideDriftAction(basePts - 100_000L))
        // Within +/-60 ms window -> NORMAL
        assertEquals(AvDriftAction.NORMAL, jb.decideDriftAction(basePts + 25_000L))

        // Continuous video presentation clock advances monotonically between telemetry updates (P1-06)
        val tel = StreamTelemetry(videoClockAnchorUs = 1_500_000L, videoAnchorMonoNs = 10_000_000_000L)
        assertEquals(1_550_000L, tel.currentVideoClockUs(10_050_000_000L))
        assertEquals(1_750_000L, tel.currentVideoClockUs(10_250_000_000L))
    }

    @Test
    fun audioStreamPlayerStopTerminatesBlockedNetworkReadPromptly() {
        val server = ServerSocket(0)
        val headersFlushed = CountDownLatch(1)
        val serverThread = Thread {
            runCatching {
                val sock = server.accept()
                // Read client HTTP request completely before flushing 200 OK headers so client
                // enters a real blocked payload read on the audio body (R2-P2-05).
                val br = sock.getInputStream().bufferedReader()
                while (true) {
                    val line = br.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val out = sock.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.aetherdroid.audio-pcm\r\nX-Aether-Audio-Source: test\r\n\r\n".toByteArray())
                out.flush()
                headersFlushed.countDown()
                Thread.sleep(10_000L)
                sock.close()
            }
        }.apply { isDaemon = true; start() }

        val player = AudioStreamPlayer(
            streamUrl = "http://127.0.0.1:${server.localPort}/api/v1/link/desktop/stream.audio",
            token = "test-token",
        )
        try {
            player.start()
            assertTrue("expected player to receive HTTP headers and block on body read", headersFlushed.await(3, TimeUnit.SECONDS))
            Thread.sleep(50L) // Ensure worker has entered readFully() on the stalled body
            val t0 = System.nanoTime()
            player.stop(awaitTimeoutMs = 1500L)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("both audio worker threads must have terminated after stop()", player.areWorkersStopped())
            assertTrue("stop() must terminate stalled read promptly (took ${elapsedMs}ms)", elapsedMs < 1200L)
        } finally {
            runCatching { server.close() }
            serverThread.interrupt()
        }
    }
}
