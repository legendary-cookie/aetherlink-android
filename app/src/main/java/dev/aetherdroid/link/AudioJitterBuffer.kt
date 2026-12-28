package dev.aetherdroid.link

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TreeMap

data class AudioFrameHeader(
    val seq: Long,
    val ptsUs: Long,
    val codec: Int,
    val flags: Int,
    val payloadLen: Int,
) {
    val isSilence: Boolean get() = (flags and 0x0001) != 0
}

data class AudioPacket(
    val header: AudioFrameHeader,
    val pcmBytes: ByteArray,
)

data class AudioPlayoutResult(
    val pcmBytes: ByteArray,
    val concealed: Boolean,
    val ptsUs: Long,
    val bufferDepth: Int,
)

enum class AvDriftAction {
    /** Audio lags > 60 ms behind video and extra frames exist — drop 1 stale audio frame. */
    DROP_ONE,
    /** Audio leads > 60 ms ahead of video — hold 1 frame (emit 20 ms silence) so video catches up. */
    HOLD_ONE,
    /** Within +/- 60 ms sync window — normal playout. */
    NORMAL,
}

/**
 * Pure-JVM adaptive jitter buffer & packet-loss concealment engine for `AETH` v1 20 ms
 * 48 kHz stereo S16LE audio streams (DEF-LINK-001).
 */
class AudioJitterBuffer(
    private val targetFrames: Int = 3,
    private val maxFrames: Int = 8,
    private val frameBytes: Int = DEFAULT_FRAME_BYTES,
) {
    companion object {
        const val HEADER_LEN = 24
        const val CODEC_PCM_S16LE_48K_STEREO = 1
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
        const val FRAME_MS = 20
        const val DEFAULT_FRAME_BYTES = 3840
        const val DRIFT_THRESHOLD_MS = 60L

        fun parseHeader(buf: ByteArray): AudioFrameHeader? {
            if (buf.size < HEADER_LEN) return null
            if (buf[0] != 'A'.code.toByte() ||
                buf[1] != 'E'.code.toByte() ||
                buf[2] != 'T'.code.toByte() ||
                buf[3] != 'H'.code.toByte()
            ) {
                return null
            }
            val bb = ByteBuffer.wrap(buf, 4, HEADER_LEN - 4).order(ByteOrder.LITTLE_ENDIAN)
            val seq = bb.int.toLong() and 0xFFFF_FFFFL
            val ptsUs = bb.long
            val codec = bb.short.toInt() and 0xFFFF
            val flags = bb.short.toInt() and 0xFFFF
            val payloadLen = bb.int
            // P2-05: Protocol v1 fixed 20 ms 48 kHz stereo S16LE frame is strictly 3,840 bytes.
            if (codec != CODEC_PCM_S16LE_48K_STEREO || payloadLen != DEFAULT_FRAME_BYTES) {
                return null
            }
            return AudioFrameHeader(seq, ptsUs, codec, flags, payloadLen)
        }
    }

    private val packets = TreeMap<Long, AudioPacket>()
    private var primed = false
    private var nextExpectedSeq: Long = -1L
    private var lastGoodPcm: ByteArray = ByteArray(frameBytes)
    private var consecutiveLoss: Int = 0
    private var lastPlayedPtsUs: Long = 0L

    var droppedOverrunFrames: Int = 0
        private set
    var concealedLossFrames: Int = 0
        private set
    var receivedFrames: Int = 0
        private set

    fun push(packet: AudioPacket) {
        receivedFrames++
        if (primed && nextExpectedSeq >= 0L && packet.header.seq < nextExpectedSeq) {
            // Late out-of-order frame already played past — ignore cleanly.
            return
        }
        packets[packet.header.seq] = packet
        if (!primed && packets.size >= targetFrames) {
            primed = true
            nextExpectedSeq = packets.firstKey()
        }
        // Bound latency strictly: evict oldest frames if depth exceeds maxFrames.
        while (packets.size > maxFrames) {
            val oldest = packets.firstKey()
            packets.remove(oldest)
            droppedOverrunFrames++
            if (primed && oldest >= nextExpectedSeq) {
                nextExpectedSeq = oldest + 1L
            }
        }
    }

    /**
     * Pop the next 20 ms frame for AudioTrack playback.
     * Returns null only while initial jitter target buffer is still priming.
     */
    fun pop(): AudioPlayoutResult? {
        if (!primed) return null
        val exact = packets.remove(nextExpectedSeq)
        if (exact != null) {
            nextExpectedSeq++
            consecutiveLoss = 0
            lastGoodPcm = exact.pcmBytes
            lastPlayedPtsUs = exact.header.ptsUs
            return AudioPlayoutResult(
                pcmBytes = exact.pcmBytes,
                concealed = false,
                ptsUs = exact.header.ptsUs,
                bufferDepth = packets.size,
            )
        }

        // If the buffer jumped forward (e.g. gap > 2 frames) and has enough queued frames, skip ahead cleanly.
        val firstAvail = packets.firstEntry()
        if (firstAvail != null && firstAvail.key > nextExpectedSeq && packets.size >= targetFrames) {
            val skipped = firstAvail.value
            packets.remove(firstAvail.key)
            nextExpectedSeq = firstAvail.key + 1L
            consecutiveLoss = 0
            lastGoodPcm = skipped.pcmBytes
            lastPlayedPtsUs = skipped.header.ptsUs
            return AudioPlayoutResult(
                pcmBytes = skipped.pcmBytes,
                concealed = false,
                ptsUs = skipped.header.ptsUs,
                bufferDepth = packets.size,
            )
        }

        // Smooth packet-loss concealment (attenuate last good frame by 50% per consecutive lost frame).
        consecutiveLoss++
        concealedLossFrames++
        if (packets.isNotEmpty()) {
            nextExpectedSeq++
        }
        val plc = if (consecutiveLoss > 3) {
            ByteArray(frameBytes)
        } else {
            attenuatePcm16(lastGoodPcm, shift = consecutiveLoss)
        }
        lastPlayedPtsUs += FRAME_MS * 1000L
        return AudioPlayoutResult(
            pcmBytes = plc,
            concealed = true,
            ptsUs = lastPlayedPtsUs,
            bufferDepth = packets.size,
        )
    }

    fun peekNextPtsUs(): Long = packets.firstEntry()?.value?.header?.ptsUs ?: lastPlayedPtsUs

    fun currentDepth(): Int = packets.size

    fun computeAvOffsetMs(currentVideoClockUs: Long): Long {
        if (currentVideoClockUs <= 0L || lastPlayedPtsUs <= 0L) return 0L
        return (lastPlayedPtsUs - currentVideoClockUs) / 1000L
    }

    fun computeAvOffsetMs(videoStartClockUs: Long, elapsedVideoUs: Long): Long {
        if (videoStartClockUs <= 0L) return 0L
        return computeAvOffsetMs(videoStartClockUs + elapsedVideoUs.coerceAtLeast(0L))
    }

    /**
     * P1-06: Bidirectional A/V drift decision based on continuously advancing video presentation clock.
     * - Negative drift (`< -60 ms`, audio behind video) with queued depth >= 2 -> `DROP_ONE`
     * - Positive drift (`> +60 ms`, audio ahead of video) -> `HOLD_ONE` (insert 20 ms silence without popping)
     */
    fun decideDriftAction(currentVideoClockUs: Long): AvDriftAction {
        if (currentVideoClockUs <= 0L) return AvDriftAction.NORMAL
        val refAudioPts = peekNextPtsUs()
        if (refAudioPts <= 0L) return AvDriftAction.NORMAL
        val offsetMs = (refAudioPts - currentVideoClockUs) / 1000L
        return when {
            offsetMs < -DRIFT_THRESHOLD_MS && packets.size >= 2 -> AvDriftAction.DROP_ONE
            offsetMs > DRIFT_THRESHOLD_MS -> AvDriftAction.HOLD_ONE
            else -> AvDriftAction.NORMAL
        }
    }

    fun reset() {
        packets.clear()
        primed = false
        nextExpectedSeq = -1L
        consecutiveLoss = 0
        lastGoodPcm = ByteArray(frameBytes)
        lastPlayedPtsUs = 0L
        droppedOverrunFrames = 0
        concealedLossFrames = 0
        receivedFrames = 0
    }

    private fun attenuatePcm16(src: ByteArray, shift: Int): ByteArray {
        val out = ByteArray(src.size)
        var i = 0
        while (i + 1 < src.size) {
            val lo = src[i].toInt() and 0xFF
            val hi = src[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val scaled = sample shr shift
            out[i] = (scaled and 0xFF).toByte()
            out[i + 1] = ((scaled shr 8) and 0xFF).toByte()
            i += 2
        }
        return out
    }
}
