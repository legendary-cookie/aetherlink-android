package dev.aetherdroid.link

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.io.BufferedInputStream
import java.io.EOFException
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicBoolean

data class AudioTelemetry(
    val connected: Boolean = false,
    val muted: Boolean = false,
    val source: String = "Connecting",
    val bufferMs: Int = 0,
    val concealedFrames: Int = 0,
    val overrunDrops: Int = 0,
    val avOffsetMs: Long = 0,
)

/**
 * Low-latency synchronized remote audio receiver & Android AudioTrack player (DEF-LINK-001).
 * Connects to `/api/v1/instances/{id}/stream.audio` or `/api/v1/link/desktop/stream.audio`,
 * parses 24-byte `AETH` framed 48 kHz stereo S16LE packets, buffers through `AudioJitterBuffer`,
 * and renders via `AudioTrack` (`PERFORMANCE_MODE_LOW_LATENCY`).
 */
class AudioStreamPlayer(
    private val streamUrl: String,
    private val token: String,
    private val pinnedCertSha256: String? = null,
    private val videoClockProvider: () -> Pair<Long, Long> = { 0L to 0L },
    private val onTelemetry: (AudioTelemetry) -> Unit = {},
) {
    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private var worker: Thread? = null

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        worker = Thread({ runLoop() }, "AetherLink-Audio").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        worker?.interrupt()
        worker = null
    }

    private fun runLoop() {
        var backoffMs = 300L
        while (running.get()) {
            val ok = runSingleSession()
            if (!running.get()) break
            if (ok) {
                backoffMs = 300L
            } else {
                runCatching { Thread.sleep(backoffMs) }
                backoffMs = (backoffMs * 2L).coerceAtMost(4000L)
            }
        }
    }

    private fun readFully(input: BufferedInputStream, dst: ByteArray, len: Int) {
        var off = 0
        while (off < len) {
            val n = input.read(dst, off, len - off)
            if (n <= 0) throw EOFException("audio stream EOF")
            off += n
        }
    }

    private fun buildAudioTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            AudioJitterBuffer.SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(AudioJitterBuffer.DEFAULT_FRAME_BYTES * 4)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val fmt = AudioFormat.Builder()
            .setSampleRate(AudioJitterBuffer.SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        return AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
    }

    private fun runSingleSession(): Boolean {
        var conn: HttpURLConnection? = null
        var track: AudioTrack? = null
        var gotAnyFrame = false
        try {
            conn = PinnedTls.openConnection(streamUrl, pinnedCertSha256).apply {
                connectTimeout = 5000
                readTimeout = 8000
                requestMethod = "GET"
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            if (conn.responseCode !in 200..299) {
                onTelemetry(AudioTelemetry(connected = false, muted = muted.get(), source = "HTTP ${conn.responseCode}"))
                return false
            }
            val sourceLabel = conn.getHeaderField("X-Aether-Audio-Source") ?: "wasapi"
            val input = BufferedInputStream(conn.inputStream, 32 * 1024)
            val jitter = AudioJitterBuffer()
            track = buildAudioTrack().apply { play() }

            val hdrBuf = ByteArray(AudioJitterBuffer.HEADER_LEN)
            val silence = ByteArray(AudioJitterBuffer.DEFAULT_FRAME_BYTES)
            var lastStatsMs = System.currentTimeMillis()

            while (running.get()) {
                readFully(input, hdrBuf, AudioJitterBuffer.HEADER_LEN)
                val hdr = AudioJitterBuffer.parseHeader(hdrBuf)
                    ?: throw IllegalStateException("corrupt AETH audio header")
                val payload = ByteArray(hdr.payloadLen)
                if (hdr.payloadLen > 0) {
                    readFully(input, payload, hdr.payloadLen)
                }
                gotAnyFrame = true
                jitter.push(AudioPacket(hdr, payload))

                val playout = jitter.pop()
                if (playout != null) {
                    val outBytes = if (muted.get()) silence else playout.pcmBytes
                    if (outBytes.isNotEmpty()) {
                        track.write(outBytes, 0, outBytes.size, AudioTrack.WRITE_BLOCKING)
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastStatsMs >= 1000L) {
                        lastStatsMs = now
                        val (vStartUs, vElapsedUs) = videoClockProvider()
                        val avMs = jitter.computeAvOffsetMs(vStartUs, vElapsedUs)
                        onTelemetry(
                            AudioTelemetry(
                                connected = true,
                                muted = muted.get(),
                                source = sourceLabel,
                                bufferMs = playout.bufferDepth * AudioJitterBuffer.FRAME_MS,
                                concealedFrames = jitter.concealedLossFrames,
                                overrunDrops = jitter.droppedOverrunFrames,
                                avOffsetMs = avMs,
                            ),
                        )
                        Log.d(
                            "AetherLinkAudio",
                            "LIVE source=$sourceLabel buf_ms=${playout.bufferDepth * AudioJitterBuffer.FRAME_MS} av_offset_ms=$avMs plc=${jitter.concealedLossFrames} drops=${jitter.droppedOverrunFrames}",
                        )
                    }
                }
            }
            return gotAnyFrame
        } catch (_: Throwable) {
            onTelemetry(AudioTelemetry(connected = false, muted = muted.get(), source = "Reconnecting"))
            return gotAnyFrame
        } finally {
            runCatching { conn?.disconnect() }
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }
}
