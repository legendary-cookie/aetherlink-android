package dev.aetherdroid.link

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class RemoteInstance(
    val id: String,
    val name: String,
    val state: String,
    val mode: String,
    val vcpus: Int,
    val ramMb: Int,
    val ramRssMb: Double,
    val width: Int,
    val height: Int,
)

data class PairResult(
    val deviceId: String,
    val role: String,
    val sessionToken: String,
)

data class PingStats(
    val rttMs: Long,
    val hwEncoder: String,
)

data class TouchPointPayload(
    val pointerId: Int,
    val x: Int,
    val y: Int,
    val action: String,
    val pressure: Int = 1024,
)

data class RemoteMonitor(
    val index: Int,
    val name: String,
    val width: Int,
    val height: Int,
    val primary: Boolean,
)

class AetherLinkClient(
    private val hostUrl: String,
    private val authToken: String,
    private val pinnedCertSha256: String? = null,
) {
    fun instanceH264Url(id: String, bitrate: Int, size: String? = null): String {
        val base = "$hostUrl/api/v1/instances/$id/stream.h264?bitrate=$bitrate"
        return if (size != null) "$base&size=$size" else base
    }

    fun instanceAudioUrl(id: String): String =
        "$hostUrl/api/v1/instances/$id/stream.audio"

    fun desktopH264Url(monitor: Int, width: Int, height: Int, fps: Int, bitrate: Int): String =
        "$hostUrl/api/v1/link/desktop/stream.h264?monitor=$monitor&width=$width&height=$height&fps=$fps&bitrate=$bitrate"

    fun desktopAudioUrl(): String =
        "$hostUrl/api/v1/link/desktop/stream.audio"

    suspend fun ping(): PingStats = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        val resp = JSONObject(request("GET", "/api/v1/ping", null))
        val rtt = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
        PingStats(rttMs = rtt, hwEncoder = resp.optString("hw_encoder", "auto"))
    }

    suspend fun completePairing(code: String, deviceName: String): PairResult =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("code", code)
                put("device_name", deviceName)
                put("platform", "android")
            }
            val resp = JSONObject(request("POST", "/api/v1/link/complete", payload.toString(), auth = false))
            val dev = resp.getJSONObject("device")
            PairResult(
                deviceId = dev.getString("device_id"),
                role = dev.getString("role"),
                sessionToken = resp.getString("session_token"),
            )
        }

    suspend fun listInstances(): List<RemoteInstance> = withContext(Dispatchers.IO) {
        val arr = JSONArray(request("GET", "/api/v1/instances", null))
        buildList {
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                val cfg = item.getJSONObject("config")
                val met = item.getJSONObject("metrics")
                val disp = cfg.optJSONObject("display")
                add(
                    RemoteInstance(
                        id = cfg.getString("id"),
                        name = cfg.getString("name"),
                        state = met.getString("state"),
                        mode = cfg.getString("mode"),
                        vcpus = cfg.getInt("vcpus"),
                        ramMb = cfg.getInt("ram_mb"),
                        ramRssMb = met.optDouble("ram_rss_mb", 0.0),
                        width = disp?.optInt("width", 1280) ?: 1280,
                        height = disp?.optInt("height", 720) ?: 720,
                    ),
                )
            }
        }
    }

    suspend fun listMonitors(): List<RemoteMonitor> = withContext(Dispatchers.IO) {
        val arr = JSONArray(request("GET", "/api/v1/link/monitors", null))
        buildList {
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                add(
                    RemoteMonitor(
                        index = m.optInt("index", i),
                        name = m.optString("name", "Monitor ${i + 1}"),
                        width = m.optInt("width", 1920),
                        height = m.optInt("height", 1080),
                        primary = m.optBoolean("primary", i == 0),
                    ),
                )
            }
        }
    }

    suspend fun controlInstance(id: String, action: String) = withContext(Dispatchers.IO) {
        request("POST", "/api/v1/instances/$id/$action", "{}")
    }

    suspend fun batchStart(ids: List<String>, intervalSecs: Int = 5) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("ids", JSONArray(ids))
            put("interval_secs", intervalSecs)
        }
        request("POST", "/api/v1/instances/batch/start", body.toString())
    }

    suspend fun batchStop() = withContext(Dispatchers.IO) {
        request("POST", "/api/v1/instances/batch/stop", "{}")
    }

    suspend fun batchRestart(ids: List<String>, intervalSecs: Int = 3) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("ids", JSONArray(ids))
            put("interval_secs", intervalSecs)
        }
        request("POST", "/api/v1/instances/batch/restart", body.toString())
    }

    suspend fun sendTap(id: String, x: Int, y: Int) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("pointer_id", 0)
            put("x", x)
            put("y", y)
            put("action", "tap")
        }
        request("POST", "/api/v1/instances/$id/touch", body.toString())
    }

    suspend fun sendMultiTouch(id: String, touches: List<TouchPointPayload>) =
        withContext(Dispatchers.IO) {
            val arr = JSONArray()
            for (t in touches) {
                arr.put(
                    JSONObject().apply {
                        put("pointer_id", t.pointerId.coerceIn(0, 9))
                        put("x", t.x)
                        put("y", t.y)
                        put("action", t.action)
                        put("pressure", if (t.action == "up") 0 else t.pressure)
                    }
                )
            }
            val body = JSONObject().apply { put("touches", arr) }
            request("POST", "/api/v1/instances/$id/touch", body.toString())
        }

    suspend fun releaseInputs(id: String): Boolean = withContext(Dispatchers.IO) {
        val raw = request("POST", "/api/v1/instances/$id/release-inputs", "{}")
        val obj = runCatching { JSONObject(raw) }.getOrNull()
        // R2-P2-02: Require explicit `released == true` acknowledgement so malformed/empty
        // responses throw and trigger BoundedInputQueue's release retry.
        val ok = obj != null && obj.optBoolean("released", false)
        if (!ok) {
            throw IllegalStateException("Remote host did not acknowledge input release for $id")
        }
        true
    }

    suspend fun sendSwipe(id: String, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 180) =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("x1", x1)
                put("y1", y1)
                put("x2", x2)
                put("y2", y2)
                put("duration_ms", durationMs)
            }
            request("POST", "/api/v1/instances/$id/swipe", body.toString())
        }

    suspend fun sendKey(id: String, keycode: Int) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply { put("keycode", keycode) }
        request("POST", "/api/v1/instances/$id/key", body.toString())
    }

    suspend fun sendClipboard(id: String, text: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply { put("text", text) }
        request("POST", "/api/v1/instances/$id/clipboard", body.toString())
    }

    suspend fun sendGamepad(
        id: String,
        sequence: Int,
        buttons: Int,
        lx: Int,
        ly: Int,
        rx: Int = 0,
        ry: Int = 0,
        lt: Int = 0,
        rt: Int = 0,
    ) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("sequence", sequence)
            put("controller_id", 0)
            put("buttons", buttons)
            put("lx", lx)
            put("ly", ly)
            put("rx", rx)
            put("ry", ry)
            put("lt", lt)
            put("rt", rt)
            put("client_ts_ms", (System.currentTimeMillis() and 0xFFFF).toInt())
        }
        request("POST", "/api/v1/instances/$id/gamepad", body.toString())
    }

    suspend fun reportStreamQuality(
        instanceId: String,
        rttMs: Int,
        packetLoss: Float,
    ): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("instance_id", instanceId)
            put("rtt_ms", rttMs)
            put("packet_loss", packetLoss.toDouble())
        }
        JSONObject(request("POST", "/api/v1/link/quality", body.toString()))
    }

    suspend fun sendDesktopClick(monitor: Int, nx: Float, ny: Float) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("monitor", monitor)
            put("nx", nx.toDouble())
            put("ny", ny.toDouble())
        }
        request("POST", "/api/v1/link/desktop/click", body.toString())
    }

    suspend fun sendDesktopInput(
        monitor: Int,
        action: String,
        nx: Float = 0.5f,
        ny: Float = 0.5f,
        wheelDelta: Int = 0,
        text: String? = null,
        hotkey: String? = null,
    ) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("monitor", monitor)
            put("action", action)
            put("nx", nx.toDouble())
            put("ny", ny.toDouble())
            if (wheelDelta != 0) put("wheel_delta", wheelDelta)
            if (text != null) put("text", text)
            if (hotkey != null) put("hotkey", hotkey)
        }
        request("POST", "/api/v1/link/desktop/input", body.toString())
    }

    suspend fun fetchThumbnailJpeg(id: String, quality: Int = 72): Bitmap? =
        fetchImage("/api/v1/instances/$id/screen.jpg?q=$quality")

    suspend fun fetchDesktopFrame(): Bitmap? = fetchImage("/api/v1/link/desktop/screen.png")

    private suspend fun fetchImage(path: String): Bitmap? = withContext(Dispatchers.IO) {
        val conn = PinnedTls.openAuthenticatedConnection("$hostUrl$path", authToken, pinnedCertSha256).apply {
            requestMethod = "GET"
            connectTimeout = 3000
            readTimeout = 4500
        }
        try {
            if (conn.responseCode == 200) BitmapFactory.decodeStream(conn.inputStream) else null
        } finally {
            conn.disconnect()
        }
    }

    private fun request(method: String, path: String, body: String?, auth: Boolean = true): String {
        val conn = PinnedTls.openAuthenticatedConnection(
            "$hostUrl$path",
            authToken,
            pinnedCertSha256,
            includeAuth = auth,
        ).apply {
            requestMethod = method
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 4000
            readTimeout = 6000
            if (body != null) {
                doOutput = true
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) throw IllegalStateException("HTTP $code: $text")
            text
        } finally {
            conn.disconnect()
        }
    }
}
