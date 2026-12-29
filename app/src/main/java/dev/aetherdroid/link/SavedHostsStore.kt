package dev.aetherdroid.link

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class SavedHost(
    val hostName: String,
    val hostUrl: String,
    val sessionToken: String,
    val certPin: String,
    val lastConnectedMs: Long,
)

object SavedHostsStore {
    private const val PREFS_NAME = "aetherlink_saved_hosts"
    private const val KEY_HOSTS_JSON = "hosts_json"
    private const val KEY_ACTIVE_URL = "active_url"

    fun parseJson(raw: String?): List<SavedHost> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = mutableListOf<SavedHost>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("host_url", "").trim()
                val token = o.optString("session_token", "").trim()
                if (url.isEmpty() || token.isEmpty()) continue
                out.add(
                    SavedHost(
                        hostName = o.optString("host_name", url).ifBlank { url },
                        hostUrl = url,
                        sessionToken = token,
                        certPin = o.optString("cert_pin", "").trim(),
                        lastConnectedMs = o.optLong("last_connected_ms", 0L),
                    ),
                )
            }
            out.sortedByDescending { it.lastConnectedMs }
        }.getOrDefault(emptyList())
    }

    fun toJson(hosts: List<SavedHost>): String {
        val arr = JSONArray()
        for (h in hosts) {
            arr.put(
                JSONObject().apply {
                    put("host_name", h.hostName)
                    put("host_url", h.hostUrl)
                    put("session_token", h.sessionToken)
                    put("cert_pin", h.certPin)
                    put("last_connected_ms", h.lastConnectedMs)
                },
            )
        }
        return arr.toString()
    }

    fun upsertHost(existing: List<SavedHost>, host: SavedHost): List<SavedHost> {
        val normalized = host.hostUrl.trimEnd('/')
        val filtered = existing.filterNot { it.hostUrl.trimEnd('/') == normalized }
        return (listOf(host.copy(hostUrl = normalized)) + filtered)
            .sortedByDescending { it.lastConnectedMs }
            .take(12)
    }

    fun removeHost(existing: List<SavedHost>, hostUrl: String): List<SavedHost> {
        val normalized = hostUrl.trimEnd('/')
        return existing.filterNot { it.hostUrl.trimEnd('/') == normalized }
    }

    fun loadAll(ctx: Context): List<SavedHost> {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return parseJson(prefs.getString(KEY_HOSTS_JSON, null))
    }

    fun loadLastActive(ctx: Context): SavedHost? {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val all = parseJson(prefs.getString(KEY_HOSTS_JSON, null))
        val activeUrl = prefs.getString(KEY_ACTIVE_URL, null)?.trimEnd('/')
        return all.firstOrNull { it.hostUrl.trimEnd('/') == activeUrl } ?: all.firstOrNull()
    }

    fun saveAndSelect(ctx: Context, host: SavedHost): List<SavedHost> {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updated = upsertHost(parseJson(prefs.getString(KEY_HOSTS_JSON, null)), host)
        prefs.edit()
            .putString(KEY_HOSTS_JSON, toJson(updated))
            .putString(KEY_ACTIVE_URL, host.hostUrl.trimEnd('/'))
            .apply()
        return updated
    }

    fun deleteHost(ctx: Context, hostUrl: String): List<SavedHost> {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updated = removeHost(parseJson(prefs.getString(KEY_HOSTS_JSON, null)), hostUrl)
        val ed = prefs.edit().putString(KEY_HOSTS_JSON, toJson(updated))
        if (prefs.getString(KEY_ACTIVE_URL, null)?.trimEnd('/') == hostUrl.trimEnd('/')) {
            ed.remove(KEY_ACTIVE_URL)
        }
        ed.apply()
        return updated
    }
}
