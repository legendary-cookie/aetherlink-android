package dev.aetherdroid.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
