package dev.aetherdroid.link

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class RemoteInstance(
    val id: String,
    val name: String,
    val state: String,
    val mode: String,
    val vcpus: Int,
    val ramMb: Int,
)

data class PairResult(
    val deviceId: String,
    val role: String,
    val sessionToken: String,
)

class AetherLinkClient(
    private val hostUrl: String,
    private val authToken: String,
) {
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
                add(
                    RemoteInstance(
                        id = cfg.getString("id"),
                        name = cfg.getString("name"),
                        state = met.getString("state"),
                        mode = cfg.getString("mode"),
                        vcpus = cfg.getInt("vcpus"),
                        ramMb = cfg.getInt("ram_mb"),
                    ),
                )
            }
        }
    }

    suspend fun controlInstance(id: String, action: String) = withContext(Dispatchers.IO) {
        request("POST", "/api/v1/instances/$id/$action", "{}")
    }

    suspend fun sendTap(id: String, x: Int, y: Int) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("kind", "down")
            put("pointer_id", 0)
            put("x", x)
            put("y", y)
        }
        request("POST", "/api/v1/instances/$id/touch", body.toString())
    }

    suspend fun fetchFrame(id: String): Bitmap? = withContext(Dispatchers.IO) {
        val conn = (URL("$hostUrl/api/v1/instances/$id/screen.png").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $authToken")
            connectTimeout = 3000
            readTimeout = 4000
        }
        try {
            if (conn.responseCode == 200) BitmapFactory.decodeStream(conn.inputStream) else null
        } finally {
            conn.disconnect()
        }
    }

    private fun request(method: String, path: String, body: String?, auth: Boolean = true): String {
        val conn = (URL("$hostUrl$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            if (auth && authToken.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $authToken")
            }
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 4000
            readTimeout = 6000
            if (body != null) {
                doOutput = true
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        return try {
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            stream?.bufferedReader()?.readText().orEmpty()
        } finally {
            conn.disconnect()
        }
    }
}
