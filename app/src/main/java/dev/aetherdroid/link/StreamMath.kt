package dev.aetherdroid.link

import java.net.URI
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class DisplayScaleMode(val label: String) {
    Fit("Fit"),
    Fill("Fill"),
    Native("1:1"),
    Zoom("Zoom"),
}

data class VideoBox(
    val width: Float,
    val height: Float,
    val left: Float,
    val top: Float,
)

data class AnalogVector(
    val knobDx: Float,
    val knobDy: Float,
    val normX: Float,
    val normY: Float,
)

object StreamMath {
    /**
     * Computes exact pixel bounds for rendering a video stream inside a viewport container.
     * In Fit mode, width <= containerW and height <= containerH is mathematically guaranteed
     * (zero top/bottom cropping on 19.3:9 / 20:9 ultrawide phones displaying 16:9 games).
     */
    fun computeVideoBox(
        containerW: Float,
        containerH: Float,
        videoW: Int,
        videoH: Int,
        mode: DisplayScaleMode,
        zoomFactor: Float = 1.0f,
    ): VideoBox {
        val cw = containerW.coerceAtLeast(1f)
        val ch = containerH.coerceAtLeast(1f)
        val vw = videoW.coerceAtLeast(1).toFloat()
        val vh = videoH.coerceAtLeast(1).toFloat()

        val baseScale = when (mode) {
            DisplayScaleMode.Fit -> min(cw / vw, ch / vh)
            DisplayScaleMode.Fill -> max(cw / vw, ch / vh)
            DisplayScaleMode.Native -> min(1f, min(cw / vw, ch / vh))
            DisplayScaleMode.Zoom -> min(cw / vw, ch / vh) * zoomFactor.coerceIn(1.0f, 3.0f)
        }
        val drawW = vw * baseScale
        val drawH = vh * baseScale
        val left = (cw - drawW) / 2f
        val top = (ch - drawH) / 2f
        return VideoBox(width = drawW, height = drawH, left = left, top = top)
    }

    /**
     * Maps a screen tap coordinate inside the container to exact guest pixel coordinates.
     * Returns null if the tap falls outside the active video area (e.g. black letterbox bars).
     */
    fun mapScreenToGuest(
        tapX: Float,
        tapY: Float,
        box: VideoBox,
        videoW: Int,
        videoH: Int,
    ): Pair<Int, Int>? {
        if (tapX < box.left || tapX >= box.left + box.width ||
            tapY < box.top || tapY >= box.top + box.height
        ) {
            return null
        }
        val maxX = (videoW - 1).coerceAtLeast(0)
        val maxY = (videoH - 1).coerceAtLeast(0)
        val gx = (((tapX - box.left) / box.width.coerceAtLeast(1f)) * videoW).toInt().coerceIn(0, maxX)
        val gy = (((tapY - box.top) / box.height.coerceAtLeast(1f)) * videoH).toInt().coerceIn(0, maxY)
        return gx to gy
    }

    /**
     * Clamps raw finger displacement from stick center into a smooth circular thumbstick motion
     * with radial deadzone filtering.
     */
    fun computeAnalogVector(
        rawDx: Float,
        rawDy: Float,
        maxRadius: Float,
        deadzone: Float = 0.14f,
    ): AnalogVector {
        val r = maxRadius.coerceAtLeast(1f)
        val dist = hypot(rawDx, rawDy)
        val clampedDist = min(dist, r)
        val knobDx = if (dist > 0.001f) (rawDx / dist) * clampedDist else 0f
        val knobDy = if (dist > 0.001f) (rawDy / dist) * clampedDist else 0f
        val normMag = (clampedDist / r).coerceIn(0f, 1f)
        if (normMag <= deadzone) {
            return AnalogVector(knobDx, knobDy, 0f, 0f)
        }
        val scaled = ((normMag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        val nx = (knobDx / clampedDist.coerceAtLeast(0.001f)) * scaled
        val ny = (knobDy / clampedDist.coerceAtLeast(0.001f)) * scaled
        return AnalogVector(knobDx, knobDy, nx, ny)
    }

    /**
     * Applies the inverse of Compose's centered graphicsLayer(scaleX/scaleY, translationX/Y)
     * and maps a screen tap strictly inside the visible video box to normalized [0..1] desktop coords.
     * Rejects letterbox/out-of-bounds taps by returning null (P1-04).
     */
    fun mapZoomedScreenToNorm(
        tapX: Float,
        tapY: Float,
        containerW: Float,
        containerH: Float,
        box: VideoBox,
        scale: Float,
        panX: Float,
        panY: Float,
    ): Pair<Float, Float>? {
        val safeScale = scale.coerceAtLeast(0.1f)
        val cx = containerW / 2f
        val cy = containerH / 2f
        // Forward transform: screen = center + (orig - center) * scale + pan
        // Inverse transform: orig = center + (screen - center - pan) / scale
        val origX = cx + (tapX - cx - panX) / safeScale
        val origY = cy + (tapY - cy - panY) / safeScale
        if (origX < box.left || origX > box.left + box.width ||
            origY < box.top || origY > box.top + box.height
        ) {
            return null
        }
        val nx = ((origX - box.left) / box.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val ny = ((origY - box.top) / box.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
        return nx to ny
    }

    /**
     * Enforces secure transport policy (P1-01 / P1-03):
     * - Parses strictly via `java.net.URI`, rejecting userinfo (`user@host`), missing/ambiguous
     *   authorities, and schemes other than `http`/`https`.
     * - Always allows `https://` with a valid host.
     * - Allows cleartext `http://` ONLY for exact loopback (`127.0.0.1`, `localhost`, `::1`) or
     *   strict IPv4 Tailscale WireGuard CGNAT (`100.64.0.0/10`, canonical decimal octets).
     */
    fun isTransportAllowed(url: String): Boolean {
        val uri = try {
            URI(url.trim())
        } catch (_: Throwable) {
            return false
        }
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        if (uri.rawUserInfo != null) return false
        val port = uri.port
        if (port != -1 && port !in 1..65535) return false
        val rawHost = uri.host?.lowercase() ?: return false
        if (rawHost.isBlank()) return false

        val host = rawHost.removePrefix("[").removeSuffix("]")
        // R2-P2-03: Reject ambiguous numeric/octal IPv4 literals (e.g. 0144.64.0.1 or decimal integer hosts)
        // uniformly for BOTH http and https before allowing the destination.
        val looksAllNumeric = host.all { it in '0'..'9' || it == '.' }
        if (looksAllNumeric) {
            val parts = host.split('.')
            val validCanonicalIpv4 = parts.size == 4 && parts.all { p ->
                p.isNotEmpty() &&
                    p.all { it in '0'..'9' } &&
                    (p.length == 1 || !p.startsWith('0')) &&
                    (p.toIntOrNull()?.let { it in 0..255 } == true)
            }
            if (!validCanonicalIpv4) return false
        }
        if (scheme == "https") return true

        if (host == "127.0.0.1" || host == "localhost" || host == "::1") return true
        // Strict canonical decimal IPv4 check for Tailscale WireGuard CGNAT: 100.64.0.0/10
        val parts = host.split('.')
        if (parts.size == 4) {
            val a = parts[0].toIntOrNull()
            val b = parts[1].toIntOrNull()
            val c = parts[2].toIntOrNull()
            val d = parts[3].toIntOrNull()
            if (a == 100 && b != null && b in 64..127 && c != null && c in 0..255 && d != null && d in 0..255) {
                return true
            }
        }
        return false
    }
}
