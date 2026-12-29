package dev.aetherdroid.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LanDiscoveryTest {
    private val validFp = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    @Test
    fun parsesValidBeacon() {
        val json = """{"host_name":"DESKTOP-TB2N34G","tls_port":47299,"cert_sha256":"$validFp","version":"0.9.0","instance_count":2}"""
        val host = LanDiscovery.parseBeacon("192.168.88.4", json)
        assertNotNull(host)
        assertEquals("DESKTOP-TB2N34G", host?.hostName)
        assertEquals(47299, host?.tlsPort)
        assertEquals(2, host?.instanceCount)
    }

    @Test
    fun rejectsMalformedOrNonHexFingerprint() {
        val badFp = "zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz"
        val json = """{"host_name":"PC","tls_port":47299,"cert_sha256":"$badFp","version":"0.9.0","instance_count":1}"""
        assertNull(LanDiscovery.parseBeacon("192.168.88.4", json))
        assertNull(LanDiscovery.parseBeacon("192.168.88.4", "not-json"))
        assertNull(LanDiscovery.parseBeacon("192.168.88.4", """{"host_name":"","tls_port":47299,"cert_sha256":"$validFp"}"""))
    }
}
