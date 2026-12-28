package dev.aetherdroid.link

import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Local Wi-Fi HTTPS SHA-256 certificate pinning helper (DEF-LINK-002).
 *
 * When a 64-character hex SHA-256 certificate fingerprint is configured (obtained during
 * pairing or host discovery), HTTPS connections strictly verify that the peer's leaf X.509
 * DER certificate matches the pinned SHA-256 digest in constant time, allowing encrypted
 * self-signed local Wi-Fi connections without weakening TLS to trust-all.
 */
object PinnedTls {
    fun normalizePin(raw: String?): String? {
        val cleaned = raw?.trim()?.replace(":", "")?.replace(" ", "")?.lowercase().orEmpty()
        if (cleaned.length != 64 || !cleaned.all { it in '0'..'9' || it in 'a'..'f' }) {
            return null
        }
        return cleaned
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }

    fun matchesPin(certDer: ByteArray, rawPin: String?): Boolean {
        val expected = normalizePin(rawPin) ?: return false
        return constantTimeEquals(sha256Hex(certDer), expected)
    }

    fun openConnection(urlString: String, rawPin: String? = null): HttpURLConnection {
        if (!StreamMath.isTransportAllowed(urlString)) {
            throw SecurityException(
                "Cleartext HTTP is only allowed over loopback (ADB USB) or Tailscale WireGuard (100.64.0.0/10); use HTTPS with certificate pinning for local Wi-Fi.",
            )
        }
        val uri = URI(urlString.trim())
        val pinProvided = !rawPin.isNullOrBlank()
        val pin = normalizePin(rawPin)
        // P2-02: Never silently downgrade a malformed non-blank pin to default CA trust.
        if (pinProvided && pin == null) {
            throw SecurityException("Malformed TLS SHA-256 certificate fingerprint; expected 64 hex characters.")
        }
        // P1-03: Whenever a certificate pin is configured, require HTTPS strictly (never silently ignore pin on HTTP).
        if (pinProvided && !uri.scheme.equals("https", ignoreCase = true)) {
            throw SecurityException("TLS certificate pin requires an https:// host URL.")
        }
        val conn = uri.toURL().openConnection() as HttpURLConnection
        // P1-03: Disable automatic HTTP redirects so cross-origin/HTTP redirects cannot bypass transport validation.
        conn.instanceFollowRedirects = false
        if (conn is HttpsURLConnection && pin != null) {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    val leaf = chain?.firstOrNull()
                        ?: throw CertificateException("Empty server certificate chain")
                    if (!matchesPin(leaf.encoded, pin)) {
                        throw CertificateException(
                            "Server certificate SHA-256 fingerprint mismatch (pinning check failed)",
                        )
                    }
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ssl = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(tm), SecureRandom())
            }
            conn.sslSocketFactory = ssl.socketFactory
            // Certificate identity is cryptographically pinned to exact leaf DER SHA-256;
            // allow IP-literal LAN connections whose fingerprint matches the host pin.
            conn.hostnameVerifier = HostnameVerifier { _, session ->
                val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }
                    .getOrNull()
                leaf != null && matchesPin(leaf.encoded, pin)
            }
        }
        return conn
    }

    /**
     * P1-02: Centralized authenticated connection builder shared by JSON REST, image polling,
     * H.264 video streaming, and synchronized audio streaming — always attaches a fresh
     * `X-Aether-Nonce` UUID whenever bearer authorization is present.
     */
    fun openAuthenticatedConnection(
        urlString: String,
        bearerToken: String,
        rawPin: String? = null,
        includeAuth: Boolean = true,
    ): HttpURLConnection {
        val conn = openConnection(urlString, rawPin)
        if (includeAuth && bearerToken.isNotBlank()) {
            conn.setRequestProperty("Authorization", "Bearer $bearerToken")
            conn.setRequestProperty("X-Aether-Nonce", UUID.randomUUID().toString())
        }
        return conn
    }
}
