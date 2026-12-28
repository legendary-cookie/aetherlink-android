package dev.aetherdroid.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

class PinnedTlsTest {
    @Test
    fun normalizesAndVerifiesSha256CertificatePins() {
        val fakeCert = "aetherdroid-test-cert-der".toByteArray()
        val digest = PinnedTls.sha256Hex(fakeCert)
        assertEquals(64, digest.length)

        val colonFormatted = digest.chunked(2).joinToString(":").uppercase()
        assertEquals(digest, PinnedTls.normalizePin(colonFormatted))
        assertTrue(PinnedTls.matchesPin(fakeCert, colonFormatted))
        assertFalse(PinnedTls.matchesPin("tampered-cert".toByteArray(), colonFormatted))
        assertNull(PinnedTls.normalizePin("not-a-valid-pin"))

        var threw = false
        try {
            PinnedTls.openConnection("https://192.168.1.10:47291/api/v1/health", "bad-pin-typo")
        } catch (_: SecurityException) {
            threw = true
        }
        assertTrue("malformed non-blank TLS pin must fail closed", threw)
    }

    @Test
    fun enforcesStrictUriTransportNoRedirectsPinRequiresHttpsAndUniqueNonces() {
        val validPin = PinnedTls.sha256Hex("valid-cert".toByteArray())

        // P1-03 / R2-P2-03: Reject userinfo spoofing, octal/numeric IPv4, out-of-range ports, and LAN cleartext HTTP
        assertFalse(StreamMath.isTransportAllowed("http://127.0.0.1@evil.example/api"))
        assertFalse(StreamMath.isTransportAllowed("http://100.64.0.1@evil.example/api"))
        assertFalse(StreamMath.isTransportAllowed("http://0144.64.0.1:47290/api"))
        assertFalse(StreamMath.isTransportAllowed("https://0144.64.0.1:47291/api"))
        assertFalse(StreamMath.isTransportAllowed("https://192.168.1.10:70000/api"))
        assertFalse(StreamMath.isTransportAllowed("http://192.168.1.10:47290/api"))
        assertTrue(StreamMath.isTransportAllowed("http://127.0.0.1:47290/api"))
        assertTrue(StreamMath.isTransportAllowed("http://100.100.10.2:47290/api"))
        assertTrue(StreamMath.isTransportAllowed("https://192.168.1.10:47291/api"))

        // P1-03: Pin with cleartext HTTP must fail closed
        var pinOnHttpFailed = false
        try {
            PinnedTls.openConnection("http://127.0.0.1:47290/api/v1/health", validPin)
        } catch (_: SecurityException) {
            pinOnHttpFailed = true
        }
        assertTrue("TLS pin configured with http:// must fail closed", pinOnHttpFailed)

        // P1-02 & P1-03: Authenticated helper disables redirects and sends Authorization + fresh unique X-Aether-Nonce on the wire
        val httpsConn = PinnedTls.openAuthenticatedConnection("https://192.168.1.10:47291/api/v1/instances/1/stream.h264", "tok-123", validPin)
        assertFalse("automatic HTTP redirects must be disabled on HTTPS", httpsConn.instanceFollowRedirects)
        assertFalse("X-Aether-Nonce must be attached on HTTPS stream connection", httpsConn.getRequestProperty("X-Aether-Nonce").isNullOrBlank())
        httpsConn.disconnect()

        val capturedHeaders = CopyOnWriteArrayList<Map<String, String>>()
        val server = ServerSocket(0)
        val acceptThread = Thread {
            repeat(2) {
                runCatching {
                    server.accept().use { sock ->
                        val br = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val hdrs = mutableMapOf<String, String>()
                        br.readLine() // request line
                        while (true) {
                            val line = br.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                hdrs[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                            }
                        }
                        capturedHeaders.add(hdrs)
                        sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray())
                        sock.getOutputStream().flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        try {
            val c1 = PinnedTls.openAuthenticatedConnection("http://127.0.0.1:${server.localPort}/api/v1/instances/1/stream.h264", "tok-123")
            assertFalse("automatic HTTP redirects must be disabled", c1.instanceFollowRedirects)
            assertEquals(200, c1.responseCode)
            c1.disconnect()

            val c2 = PinnedTls.openAuthenticatedConnection("http://127.0.0.1:${server.localPort}/api/v1/instances/1/stream.audio", "tok-123")
            assertFalse("automatic HTTP redirects must be disabled", c2.instanceFollowRedirects)
            assertEquals(200, c2.responseCode)
            c2.disconnect()

            acceptThread.join(2000L)
            assertEquals(2, capturedHeaders.size)
            assertEquals("Bearer tok-123", capturedHeaders[0]["authorization"])
            assertEquals("Bearer tok-123", capturedHeaders[1]["authorization"])
            val n1 = capturedHeaders[0]["x-aether-nonce"]
            val n2 = capturedHeaders[1]["x-aether-nonce"]
            assertTrue("stream requests must transmit non-blank X-Aether-Nonce", !n1.isNullOrBlank() && !n2.isNullOrBlank())
            assertTrue("each authenticated stream request must transmit a unique nonce", n1 != n2)
        } finally {
            runCatching { server.close() }
        }
    }
}
