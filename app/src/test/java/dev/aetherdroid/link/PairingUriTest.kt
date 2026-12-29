package dev.aetherdroid.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PairingUriTest {
    private val validFp = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    @Test
    fun parsesValidPairingUri() {
        val uri = "aetherlink://pair?h=192.168.88.4&p=47299&c=123456&fp=$validFp&n=Gaming%20PC"
        val parsed = PairingUri.parse(uri)
        assertNotNull(parsed)
        assertEquals("192.168.88.4", parsed?.host)
        assertEquals(47299, parsed?.tlsPort)
        assertEquals("123456", parsed?.code)
        assertEquals(validFp, parsed?.certSha256)
        assertEquals("Gaming PC", parsed?.hostName)
    }

    @Test
    fun rejectsHostInjectionAndInvalidFields() {
        assertNull(PairingUri.parse("aetherlink://pair?h=evil.com/path&p=47299&c=123456&fp=$validFp"))
        assertNull(PairingUri.parse("aetherlink://pair?h=evil.com@192.168.1.1&p=47299&c=123456&fp=$validFp"))
        assertNull(PairingUri.parse("aetherlink://pair?h=192.168.88.4&p=0&c=123456&fp=$validFp"))
        assertNull(PairingUri.parse("aetherlink://pair?h=192.168.88.4&p=47299&c=12345&fp=$validFp"))
        assertNull(PairingUri.parse("aetherlink://pair?h=192.168.88.4&p=47299&c=123456&fp=badpin"))
    }
}
