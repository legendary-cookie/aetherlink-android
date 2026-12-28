package dev.aetherdroid.link

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.io.BufferedInputStream
import java.io.EOFException
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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
 * Decoupled two-thread low-latency synchronized remote audio receiver & Android AudioTrack player (DEF-LINK-001).
 *
 * Architecture:
 * - **Network Ingestion Thread (`AetherLink-AudioNet`):** Reads 24-byte `AETH` framed 48 kHz stereo
 *   S16LE packets from `/api/v1/instances/{id}/stream.audio` or `/api/v1/link/desktop/stream.audio`
 *   using `PinnedTls` and pushes them into a thread-safe `AudioJitterBuffer` with automatic
 *   exponential-backoff reconnect on network interruption.
 * - **Clock-Driven Playout Thread (`AetherLink-AudioOut`):** Independently pops 20 ms frames from
 *   `AudioJitterBuffer` and writes to `AudioTrack` (`PERFORMANCE_MODE_LOW_LATENCY`), so buffered
 *   frames and smooth PLC fade-out concealment continue seamlessly during network stalls without
 *   blocking on TCP reads, while actively correcting A/V clock drift (>60 ms lag drops 1 stale frame;
 *   >60 ms lead holds 1 frame).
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
    private val connected = AtomicBoolean(false)
    private val sourceLabel = AtomicReference("Connecting")
    private val jitterLock = Any()
    private val jitter = AudioJitterBuffer()
    private val resourceLock = Any()
    private var activeConn: HttpURLConnection? = null
    private var netThread: Thread? = null
    private var playoutThread: Thread? = null

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        synchronized(jitterLock) { jitter.reset() }
        netThread = Thread({ runNetworkLoop() }, "AetherLink-AudioNet").apply {
            isDaemon = true
            start()
        }
        playoutThread = Thread({ runPlayoutLoop() }, "AetherLink-AudioOut").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        connected.set(false)
        val connToClose = synchronized(resourceLock) {
            val c = activeConn
            activeConn = null
            c
        }
        runCatching { connToClose?.disconnect() }
        netThread?.interrupt()
        playoutThread?.interrupt()
        netThread = null
        playoutThread = null
    }

    private fun runNetworkLoop() {
        var backoffMs = 300L
        while (running.get()) {
            val ok = runSingleNetworkSession()
            connected.set(false)
            if (!running.get()) break
            if (ok) {
                backoffMs = 300L
            } else {
                sourceLabel.set("Reconnecting")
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

    private fun runSingleNetworkSession(): Boolean {
        var conn: HttpURLConnection? = null
        var gotAnyFrame = false
        try {
            conn = PinnedTls.openAuthenticatedConnection(streamUrl, token, pinnedCertSha256).apply {
                connectTimeout = 5000
                readTimeout = 6000
                requestMethod = "GET"
            }
            synchronized(resourceLock) { activeConn = conn }
            if (conn.responseCode !in 200..299) {
                sourceLabel.set("HTTP ${conn.responseCode}")
                return false
            }
            sourceLabel.set(conn.getHeaderField("X-Aether-Audio-Source") ?: "wasapi")
            connected.set(true)
            synchronized(jitterLock) { jitter.reset() }

            val input = BufferedInputStream(conn.inputStream, 32 * 1024)
            val hdrBuf = ByteArray(AudioJitterBuffer.HEADER_LEN)
            while (running.get()) {
                readFully(input, hdrBuf, AudioJitterBuffer.HEADER_LEN)
                val hdr = AudioJitterBuffer.parseHeader(hdrBuf)
                    ?: throw IllegalStateException("corrupt AETH audio header")
                val payload = ByteArray(hdr.payloadLen)
                if (hdr.payloadLen > 0) {
                    readFully(input, payload, hdr.payloadLen)
                }
                gotAnyFrame = true
                synchronized(jitterLock) {
                    jitter.push(AudioPacket(hdr, payload))
                }
            }
            return gotAnyFrame
        } catch (_: Throwable) {
            return gotAnyFrame
        } finally {
            synchronized(resourceLock) {
                if (activeConn === conn) activeConn = null
            }
            runCatching { conn?.disconnect() }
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

    private fun runPlayoutLoop() {
        var track: AudioTrack? = null
        val silence = ByteArray(AudioJitterBuffer.DEFAULT_FRAME_BYTES)
        var lastStatsMs = System.currentTimeMillis()
        try {
            track = buildAudioTrack().apply { play() }
            while (running.get()) {
                val (vStartUs, vElapsedUs) = videoClockProvider()
                val playout: AudioPlayoutResult?
                val avMs: Long
                val concealed: Int
                val overruns: Int
                synchronized(jitterLock) {
                    // Active A/V drift correction: if audio lags >60 ms behind video clock and extra
                    // frames are queued, skip 1 stale frame to tighten A/V sync.
                    var p = jitter.pop()
                    if (p != null && vStartUs > 0L) {
                        val drift = jitter.computeAvOffsetMs(vStartUs, vElapsedUs)
                        if (drift < -60L && p.bufferDepth >= 2) {
                            p = jitter.pop() ?: p
                        }
                    }
                    playout = p
                    avMs = jitter.computeAvOffsetMs(vStartUs, vElapsedUs)
                    concealed = jitter.concealedLossFrames
                    overruns = jitter.droppedOverrunFrames
                }

                if (playout != null) {
                    val outBytes = if (muted.get()) silence else playout.pcmBytes
                    if (outBytes.isNotEmpty()) {
                        track.write(outBytes, 0, outBytes.size, AudioTrack.WRITE_BLOCKING)
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastStatsMs >= 1000L) {
                        lastStatsMs = now
                        onTelemetry(
                            AudioTelemetry(
                                connected = connected.get(),
                                muted = muted.get(),
                                source = sourceLabel.get(),
                                bufferMs = playout.bufferDepth * AudioJitterBuffer.FRAME_MS,
                                concealedFrames = concealed,
                                overrunDrops = overruns,
                                avOffsetMs = avMs,
                            ),
                        )
                        Log.d(
                            "AetherLinkAudio",
                            "LIVE source=${sourceLabel.get()} buf_ms=${playout.bufferDepth * AudioJitterBuffer.FRAME_MS} av_offset_ms=$avMs plc=$concealed drops=$overruns",
                        )
                    }
                } else {
                    // Priming or disconnected: emit silence at 20 ms cadence without stalling AudioTrack.
                    runCatching { Thread.sleep(AudioJitterBuffer.FRAME_MS.toLong()) }
                }
            }
        } catch (_: Throwable) {
            // Exited via stop() interrupt
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }
}
