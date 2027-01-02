package dev.aetherdroid.link

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Monotonic rendered-frame video clock anchor updated on EVERY released video frame (P2-04).
 * Allows the 20 ms audio playout loop to extrapolate the video presentation clock smoothly
 * between rendered frames without 1-second telemetry sawtooth drift.
 */
data class VideoClockSnapshot(
    val serverStartClockUs: Long = 0L,
    val renderedElapsedUs: Long = 0L,
    val capturedMonoNs: Long = 0L,
) {
    fun currentExpectedElapsedUs(nowMonoNs: Long = System.nanoTime()): Long {
        if (serverStartClockUs <= 0L || capturedMonoNs <= 0L) return 0L
        val deltaUs = (nowMonoNs - capturedMonoNs).coerceIn(0L, 2_000_000_000L) / 1000L
        return renderedElapsedUs + deltaUs
    }

    companion object {
        /**
         * Anchors rendered elapsed time strictly to [streamClockBaseNs] (captured when the HTTP
         * response headers carrying `X-Aether-Stream-Clock-Us` arrive) rather than pre-codec/pre-TLS
         * `sessionStartNs`, preventing `connectMs` from biasing downstream A/V sync.
         */
        fun fromHeaderAnchor(
            serverStartClockUs: Long,
            streamClockBaseNs: Long,
            renderedMonoNs: Long,
        ): VideoClockSnapshot {
            val elapsedUs = (renderedMonoNs - streamClockBaseNs).coerceAtLeast(0L) / 1000L
            return VideoClockSnapshot(
                serverStartClockUs = serverStartClockUs,
                renderedElapsedUs = elapsedUs,
                capturedMonoNs = renderedMonoNs,
            )
        }
    }
}

data class StreamTelemetry(
    val codec: String = "Connecting",
    val fps: Int = 0,
    val decodeMs: Long = 0,
    val width: Int = 1280,
    val height: Int = 720,
    val connected: Boolean = false,
    val recoveryCount: Int = 0,
    val connectMs: Long = 0,
    val firstFrameMs: Long = 0,
    val bitrateKbps: Int = 0,
    val droppedFrames: Int = 0,
    val decoderName: String = "",
    val streamClockUs: Long = 0L,
    val streamElapsedUs: Long = 0L,
    val decodedFrames: Long = 0L,
)

/**
 * Clean-room tiered decoder recovery state machine mirroring `aetherdroid_link::streaming::DecoderRecoveryMachine`:
 * 1..2 -> flush & await next IDR, 3..4 -> restart MediaCodec, 5+ -> exponential reconnect backoff (250..5000 ms).
 */
internal class CodecRecoveryPolicy(private val maxAttempts: Int = 8) {
    enum class Action { FLUSH_AND_WAIT_IDR, RESTART_DECODER, RECONNECT_BACKOFF, GIVE_UP }

    private var consecutiveErrors = 0
    var totalRecoveries: Int = 0
        private set

    fun onFrameDecoded() {
        consecutiveErrors = 0
    }

    fun onError(): Pair<Action, Long> {
        consecutiveErrors++
        totalRecoveries++
        if (consecutiveErrors > maxAttempts) return Action.GIVE_UP to 0L
        return when (consecutiveErrors) {
            1, 2 -> Action.FLUSH_AND_WAIT_IDR to 0L
            3, 4 -> Action.RESTART_DECODER to 0L
            else -> {
                val shift = (consecutiveErrors - 5).coerceAtMost(4)
                val backoff = (250L shl shift).coerceAtMost(5000L)
                Action.RECONNECT_BACKOFF to backoff
            }
        }
    }
}

/**
 * Hardware-accelerated Annex-B H.264 stream decoder backed by Android MediaCodec -> SurfaceView.
 * Parses incoming NAL units (SPS/PPS + IDR/P slices) directly from AetherDroid's HTTP H.264 stream
 * with zero PNG/JPEG polling overhead and <5 ms hardware decode latency on Qualcomm/Exynos/Snapdragon GPUs.
 */
class H264StreamPlayer(
    private val streamUrl: String,
    private val token: String,
    private val surface: Surface,
    private val width: Int,
    private val height: Int,
    private val onStats: (StreamTelemetry) -> Unit,
    private val onFallbackNeeded: () -> Unit,
    private val pinnedCertSha256: String? = null,
    private val onVideoClockAnchor: (VideoClockSnapshot) -> Unit = {},
) {
    companion object {
        /** DEF-SEC-010: Hard cap on unframed Annex-B NAL accumulation to prevent OOM on corrupt streams. */
        internal const val MAX_NAL_BYTES = 4 * 1024 * 1024

        /** Normalize frame count over actual elapsed window duration so 30 fps doesn't read as 31 fps at 1033 ms. */
        internal fun computeNormalizedFps(frameCount: Int, elapsedMs: Long): Int {
            if (frameCount <= 0 || elapsedMs <= 0L) return 0
            return ((frameCount.toLong() * 1000L + elapsedMs / 2L) / elapsedMs).toInt()
        }
    }
    private class CodecRecoveryActionException(
        val action: CodecRecoveryPolicy.Action,
        val backoffMs: Long,
        cause: Throwable,
    ) : Exception(cause)

    private val running = AtomicBoolean(false)
    private val everRendered = AtomicBoolean(false)
    private val generation = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile
    private var worker: Thread? = null
    @Volatile
    private var activeConn: HttpURLConnection? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val myGen = generation.incrementAndGet()
        worker = Thread({ runLoop(myGen) }, "AetherLink-H264").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        generation.incrementAndGet()
        running.set(false)
        val connToClose = activeConn
        activeConn = null
        runCatching { connToClose?.disconnect() }
        val w = worker
        worker = null
        w?.interrupt()
        if (w != null && Thread.currentThread() !== w) {
            runCatching { w.join(1500L) }
        }
    }

    private val recovery = CodecRecoveryPolicy()

    private fun isSessionActive(myGen: Long): Boolean =
        running.get() && generation.get() == myGen

    private fun runLoop(myGen: Long) {
        try {
            while (isSessionActive(myGen)) {
                val backoffMs = runSingleSession(myGen)
                if (backoffMs < 0L || !isSessionActive(myGen)) break
                if (backoffMs > 0L) {
                    runCatching { Thread.sleep(backoffMs) }
                }
            }
        } finally {
            if (generation.get() == myGen) {
                running.set(false)
            }
        }
    }

    private fun configureLowLatencyFormat(): MediaFormat {
        return MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_PRIORITY, 0) // Real-time decoder priority
            setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
            if (Build.VERSION.SDK_INT >= 30) {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
        }
    }

    private fun runSingleSession(myGen: Long): Long {
        var codec: MediaCodec? = null
        var conn: HttpURLConnection? = null
        var anyFrameRendered = false
        try {
            if (!StreamMath.isTransportAllowed(streamUrl)) {
                onFallbackNeeded()
                return -1L
            }
            val sessionStartNs = System.nanoTime()
            val format = configureLowLatencyFormat()
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val hwName = runCatching { codec.name }.getOrDefault("MediaCodec")
            codec.configure(format, surface, null, 0)
            codec.start()

            conn = PinnedTls.openAuthenticatedConnection(streamUrl, token, pinnedCertSha256).apply {
                connectTimeout = 5000
                readTimeout = 8000
                requestMethod = "GET"
            }
            activeConn = conn
            if (!isSessionActive(myGen)) return -1L
            if (conn.responseCode !in 200..299) {
                if (!everRendered.get()) onFallbackNeeded()
                return -1L
            }
            val serverStreamClockUs = conn.getHeaderField("X-Aether-Stream-Clock-Us")?.toLongOrNull() ?: 0L
            val streamClockBaseNs = System.nanoTime()
            val connectMs = ((streamClockBaseNs - sessionStartNs) / 1_000_000L).coerceAtLeast(1L)

            val input = BufferedInputStream(conn.inputStream, 64 * 1024)
            val nalBuf = ByteArrayOutputStream(64 * 1024)
            val readBuf = ByteArray(16 * 1024)
            var frameCount = 0
            var totalDecodedFrames = 0L
            var bytesInWindow = 0L
            var droppedFrames = 0
            var firstFrameMs = 0L
            var fpsWindowStart = System.currentTimeMillis()
            var lastLogMs = fpsWindowStart
            var lastFps = 0
            var lastDecodeMs = 0L
            var curW = width
            var curH = height
            var awaitingIdr = false
            val info = MediaCodec.BufferInfo()

            fun flushNal(nal: ByteArray) {
                if (nal.size < 5) return
                val nalType = nal[4].toInt() and 0x1F
                if (awaitingIdr && nalType != 5 && nalType != 7 && nalType != 8) {
                    droppedFrames++
                    return
                }
                val flags = if (nalType == 7 || nalType == 8) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                val tSubmit = System.nanoTime()
                val dec = codec ?: return
                try {
                    val inIdx = dec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val ib = dec.getInputBuffer(inIdx)
                        ib?.clear()
                        ib?.put(nal)
                        dec.queueInputBuffer(inIdx, 0, nal.size, System.nanoTime() / 1000L, flags)
                        // P2-10: Clear awaitingIdr ONLY AFTER an actual IDR slice (type 5) is
                        // successfully queued into MediaCodec (SPS/PPS keep awaitingIdr = true).
                        if (awaitingIdr && nalType == 5) {
                            awaitingIdr = false
                        }
                    } else {
                        droppedFrames++
                    }
                    while (isSessionActive(myGen)) {
                        val outIdx = dec.dequeueOutputBuffer(info, 2_000)
                        when {
                            outIdx >= 0 -> {
                                dec.releaseOutputBuffer(outIdx, true)
                                val renderedMonoNs = System.nanoTime()
                                if (!anyFrameRendered) {
                                    firstFrameMs = ((renderedMonoNs - sessionStartNs) / 1_000_000L).coerceAtLeast(1L)
                                }
                                anyFrameRendered = true
                                everRendered.set(true)
                                totalDecodedFrames++
                                recovery.onFrameDecoded()
                                if (serverStreamClockUs > 0L) {
                                    onVideoClockAnchor(
                                        VideoClockSnapshot.fromHeaderAnchor(
                                            serverStartClockUs = serverStreamClockUs,
                                            streamClockBaseNs = streamClockBaseNs,
                                            renderedMonoNs = renderedMonoNs,
                                        ),
                                    )
                                }
                                lastDecodeMs = ((renderedMonoNs - tSubmit) / 1_000_000L).coerceAtLeast(1L)
                                frameCount++
                                val now = System.currentTimeMillis()
                                if (now - fpsWindowStart >= 1000L) {
                                    val elapsedMs = (now - fpsWindowStart).coerceAtLeast(1L)
                                    lastFps = computeNormalizedFps(frameCount, elapsedMs)
                                    val kbps = ((bytesInWindow * 8L) / elapsedMs).toInt()
                                    frameCount = 0
                                    bytesInWindow = 0L
                                    fpsWindowStart = now
                                    onStats(
                                        StreamTelemetry(
                                            codec = "H.264 HW",
                                            fps = lastFps,
                                            decodeMs = lastDecodeMs,
                                            width = curW,
                                            height = curH,
                                            connected = true,
                                            recoveryCount = recovery.totalRecoveries,
                                            connectMs = connectMs,
                                            firstFrameMs = firstFrameMs,
                                            bitrateKbps = kbps,
                                            droppedFrames = droppedFrames,
                                            decoderName = hwName,
                                            streamClockUs = serverStreamClockUs,
                                            streamElapsedUs = (System.nanoTime() - streamClockBaseNs).coerceAtLeast(0L) / 1000L,
                                            decodedFrames = totalDecodedFrames,
                                        )
                                    )
                                    if (now - lastLogMs >= 2000L) {
                                        lastLogMs = now
                                        Log.i(
                                            "AetherLinkStream",
                                            "LIVE decoder=$hwName res=${curW}x${curH} fps=$lastFps kbps=$kbps connect_ms=$connectMs first_frame_ms=$firstFrameMs decode_ms=$lastDecodeMs drops=$droppedFrames recoveries=${recovery.totalRecoveries} decoded_frames=$totalDecodedFrames",
                                        )
                                    }
                                } else if (frameCount == 1 && lastFps == 0) {
                                    onStats(
                                        StreamTelemetry(
                                            codec = "H.264 HW",
                                            fps = 0,
                                            decodeMs = lastDecodeMs,
                                            width = curW,
                                            height = curH,
                                            connected = true,
                                            recoveryCount = recovery.totalRecoveries,
                                            connectMs = connectMs,
                                            firstFrameMs = firstFrameMs,
                                            bitrateKbps = 0,
                                            droppedFrames = droppedFrames,
                                            decoderName = hwName,
                                            streamClockUs = serverStreamClockUs,
                                            streamElapsedUs = (System.nanoTime() - streamClockBaseNs).coerceAtLeast(0L) / 1000L,
                                            decodedFrames = totalDecodedFrames,
                                        )
                                    )
                                }
                            }
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                val of = dec.outputFormat
                                curW = of.getInteger(MediaFormat.KEY_WIDTH)
                                curH = of.getInteger(MediaFormat.KEY_HEIGHT)
                            }
                            else -> break
                        }
                    }
                } catch (ce: MediaCodec.CodecException) {
                    val (action, backoffMs) = recovery.onError()
                    if (ce.isTransient || action == CodecRecoveryPolicy.Action.FLUSH_AND_WAIT_IDR) {
                        runCatching { dec.flush() }
                        awaitingIdr = true
                    } else {
                        throw CodecRecoveryActionException(action, backoffMs, ce)
                    }
                }
            }

            // Strict Annex-B start-code boundary scanner supporting BOTH 3-byte (00 00 01) and 4-byte (00 00 00 01) start codes
            // with bounded NAL buffer cap (4 MiB) and full-NAL discard until next valid start code (DEF-SEC-010 #4 / P2-10).
            val maxNalBytes = MAX_NAL_BYTES
            var zeroCount = 0
            var discardingOversizedNal = false
            val startTime = System.currentTimeMillis()
            while (isSessionActive(myGen)) {
                val n = input.read(readBuf)
                if (n <= 0) break
                bytesInWindow += n.toLong()
                for (i in 0 until n) {
                    val b = readBuf[i].toInt() and 0xFF
                    if (discardingOversizedNal) {
                        if (b == 0) {
                            zeroCount++
                        } else if (b == 1 && zeroCount >= 2) {
                            discardingOversizedNal = false
                            nalBuf.reset()
                            nalBuf.write(0)
                            nalBuf.write(0)
                            nalBuf.write(0)
                            nalBuf.write(1)
                            zeroCount = 0
                        } else {
                            zeroCount = 0
                        }
                        continue
                    }
                    if (b == 0) {
                        zeroCount++
                        nalBuf.write(b)
                    } else if (b == 1 && zeroCount >= 2) {
                        val scZeros = zeroCount.coerceAtMost(3)
                        val all = nalBuf.toByteArray()
                        val cut = (all.size - scZeros).coerceAtLeast(0)
                        if (cut > 4) {
                            flushNal(all.copyOfRange(0, cut))
                        }
                        nalBuf.reset()
                        nalBuf.write(0)
                        nalBuf.write(0)
                        nalBuf.write(0)
                        nalBuf.write(1)
                        zeroCount = 0
                    } else {
                        zeroCount = 0
                        nalBuf.write(b)
                    }
                    if (nalBuf.size() > maxNalBytes) {
                        nalBuf.reset()
                        // P2-10: Preserve trailing `zeroCount` across the overflow transition so
                        // a 00 00 01 start code spanning the exact overflow byte is never missed!
                        discardingOversizedNal = true
                        awaitingIdr = true
                        droppedFrames++
                    }
                }
                if (!anyFrameRendered && System.currentTimeMillis() - startTime > 3000L) {
                    if (!everRendered.get()) {
                        onFallbackNeeded()
                        return -1L
                    }
                    return 400L
                }
            }
            if (!anyFrameRendered && isSessionActive(myGen)) {
                if (!everRendered.get()) {
                    onFallbackNeeded()
                    return -1L
                }
                return 400L
            }
            return if (isSessionActive(myGen)) 400L else -1L
        } catch (ce: CodecRecoveryActionException) {
            if (!isSessionActive(myGen)) return -1L
            return when (ce.action) {
                CodecRecoveryPolicy.Action.GIVE_UP -> {
                    onFallbackNeeded()
                    -1L
                }
                CodecRecoveryPolicy.Action.FLUSH_AND_WAIT_IDR,
                CodecRecoveryPolicy.Action.RESTART_DECODER -> 200L
                CodecRecoveryPolicy.Action.RECONNECT_BACKOFF -> ce.backoffMs
            }
        } catch (_: Throwable) {
            if (isSessionActive(myGen)) {
                if (!everRendered.get()) {
                    onFallbackNeeded()
                    return -1L
                }
                val (action, backoffMs) = recovery.onError()
                return when (action) {
                    CodecRecoveryPolicy.Action.GIVE_UP -> {
                        onFallbackNeeded()
                        -1L
                    }
                    CodecRecoveryPolicy.Action.FLUSH_AND_WAIT_IDR,
                    CodecRecoveryPolicy.Action.RESTART_DECODER -> 200L
                    CodecRecoveryPolicy.Action.RECONNECT_BACKOFF -> backoffMs
                }
            }
            return -1L
        } finally {
            if (activeConn === conn) {
                activeConn = null
            }
            runCatching { conn?.disconnect() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
    }
}
