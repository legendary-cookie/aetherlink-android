package dev.aetherdroid.link

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SavedHost(
    val hostName: String,
    val hostUrl: String,
    val sessionToken: String,
    val certPin: String,
    val lastConnectedMs: Long,
)

interface HostCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(encoded: String): String?
}

object AndroidKeystoreHostCipher : HostCipher {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "aetherlink_saved_hosts_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFIX = "enc_v1:"
    private const val TAG_BITS = 128

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ct, Base64.NO_WRAP)
        return "$PREFIX$ivB64:$ctB64"
    }

    override fun decrypt(encoded: String): String? {
        if (!encoded.startsWith(PREFIX)) return null
        val parts = encoded.removePrefix(PREFIX).split(':', limit = 2)
        if (parts.size != 2) return null
        return runCatching {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }
}

class SavedHostsDecryptionException(message: String) : RuntimeException(message)

sealed class SavedHostsLoadResult {
    data class Ok(val hosts: List<SavedHost>) : SavedHostsLoadResult()
    data class DecryptionFailed(val reason: String) : SavedHostsLoadResult()
}

object SavedHostsStore {
    private const val PREFS_NAME = "aetherlink_saved_hosts"
    private const val KEY_HOSTS_JSON = "hosts_json"
    private const val KEY_ACTIVE_URL = "active_url"

    @Volatile
    internal var cipher: HostCipher = AndroidKeystoreHostCipher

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

    fun loadResult(ctx: Context): SavedHostsLoadResult {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_HOSTS_JSON, null) ?: return SavedHostsLoadResult.Ok(emptyList())
        if (raw.startsWith("enc_v1:")) {
            val decrypted = cipher.decrypt(raw)
                ?: return SavedHostsLoadResult.DecryptionFailed(
                    "Unable to decrypt saved hosts; Keystore key may have been invalidated.",
                )
            return SavedHostsLoadResult.Ok(parseJson(decrypted))
        }
        val legacy = parseJson(raw)
        if (legacy.isNotEmpty()) {
            runCatching { cipher.encrypt(toJson(legacy)) }.getOrNull()?.let { enc ->
                prefs.edit().putString(KEY_HOSTS_JSON, enc).apply()
            }
        }
        return SavedHostsLoadResult.Ok(legacy)
    }

    private fun readHosts(ctx: Context, throwOnDecryptFailure: Boolean = false): List<SavedHost> {
        return when (val res = loadResult(ctx)) {
            is SavedHostsLoadResult.Ok -> res.hosts
            is SavedHostsLoadResult.DecryptionFailed -> {
                if (throwOnDecryptFailure) {
                    throw SavedHostsDecryptionException(res.reason)
                }
                emptyList()
            }
        }
    }

    fun resetCorruptStore(ctx: Context) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_HOSTS_JSON)
            .remove(KEY_ACTIVE_URL)
            .apply()
    }

    fun loadAll(ctx: Context): List<SavedHost> = readHosts(ctx)

    fun loadLastActive(ctx: Context): SavedHost? {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val all = readHosts(ctx)
        val activeUrl = prefs.getString(KEY_ACTIVE_URL, null)?.trimEnd('/')
        return all.firstOrNull { it.hostUrl.trimEnd('/') == activeUrl } ?: all.firstOrNull()
    }

    fun saveAndSelect(ctx: Context, host: SavedHost): List<SavedHost> {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updated = upsertHost(readHosts(ctx, throwOnDecryptFailure = true), host)
        // Fail closed: never persist plaintext session tokens if Keystore encryption fails.
        val encrypted = cipher.encrypt(toJson(updated))
        prefs.edit()
            .putString(KEY_HOSTS_JSON, encrypted)
            .putString(KEY_ACTIVE_URL, host.hostUrl.trimEnd('/'))
            .apply()
        return updated
    }

    fun deleteHost(ctx: Context, hostUrl: String): List<SavedHost> {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updated = removeHost(readHosts(ctx, throwOnDecryptFailure = true), hostUrl)
        val encrypted = cipher.encrypt(toJson(updated))
        val ed = prefs.edit().putString(KEY_HOSTS_JSON, encrypted)
        if (prefs.getString(KEY_ACTIVE_URL, null)?.trimEnd('/') == hostUrl.trimEnd('/')) {
            ed.remove(KEY_ACTIVE_URL)
        }
        ed.apply()
        return updated
    }
}
