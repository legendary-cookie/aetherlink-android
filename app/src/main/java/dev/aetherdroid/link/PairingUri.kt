package dev.aetherdroid.link

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class PairingUriPayload(
    val host: String,
    val tlsPort: Int,
    val code: String,
    val certSha256: String,
    val hostName: String,
)

object PairingUri {
    private val sixDigits = Regex("^\\d{6}$")
    private val hex64 = Regex("^[0-9a-fA-F]{64}$")

    fun parse(raw: String): PairingUriPayload? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("aetherlink://pair?")) return null
        val query = trimmed.removePrefix("aetherlink://pair?")
        val params = mutableMapOf<String, String>()
        for (pair in query.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val k = pair.substring(0, idx)
            val v = runCatching {
                URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
            }.getOrDefault(pair.substring(idx + 1))
            params[k] = v
        }
        val host = params["h"]?.trim().orEmpty()
        val port = params["p"]?.toIntOrNull() ?: 0
        val code = params["c"]?.trim().orEmpty()
        val fp = params["fp"]?.trim()?.lowercase().orEmpty()
        val name = params["n"]?.trim().orEmpty().ifEmpty { host }
        if (host.isEmpty() || port !in 1..65535) return null
        if (!sixDigits.matches(code)) return null
        if (!hex64.matches(fp)) return null
        return PairingUriPayload(
            host = host,
            tlsPort = port,
            code = code,
            certSha256 = fp,
            hostName = name,
        )
    }
}
