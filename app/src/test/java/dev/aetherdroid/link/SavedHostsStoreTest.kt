package dev.aetherdroid.link

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
class SavedHostsStoreTest {
    private val testCipher = object : HostCipher {
        override fun encrypt(plaintext: String): String =
            "enc_v1:testiv:" + Base64.getEncoder().encodeToString(plaintext.toByteArray(Charsets.UTF_8))

        override fun decrypt(encoded: String): String? {
            if (!encoded.startsWith("enc_v1:testiv:")) return null
            val b64 = encoded.removePrefix("enc_v1:testiv:")
            return runCatching { String(Base64.getDecoder().decode(b64), Charsets.UTF_8) }.getOrNull()
        }
    }

    @Before
    fun setUp() {
        SavedHostsStore.cipher = testCipher
    }

    @After
    fun tearDown() {
        SavedHostsStore.cipher = AndroidKeystoreHostCipher
    }

    @Test
    fun upsertAndRemoveMaintainMostRecentOrder() {
        val a = SavedHost("PC-A", "https://192.168.1.10:47299/", "tok-a", "pin-a", 100L)
        val b = SavedHost("PC-B", "https://192.168.1.20:47299", "tok-b", "pin-b", 200L)
        val list1 = SavedHostsStore.upsertHost(emptyList(), a)
        val list2 = SavedHostsStore.upsertHost(list1, b)
        assertEquals(listOf("PC-B", "PC-A"), list2.map { it.hostName })
        assertEquals("https://192.168.1.10:47299", list2[1].hostUrl)

        val afterRemove = SavedHostsStore.removeHost(list2, "https://192.168.1.10:47299")
        assertEquals(1, afterRemove.size)
        assertEquals("PC-B", afterRemove[0].hostName)
    }

    @Test
    fun saveAndSelectEncryptsTokensAtRestAndMigratesLegacyPlaintext() {
        val ctx = RuntimeEnvironment.getApplication()
        val host = SavedHost("Gaming PC", "https://192.168.88.4:47299", "super-secret-token", "a".repeat(64), 500L)
        SavedHostsStore.saveAndSelect(ctx, host)

        val prefs = ctx.getSharedPreferences("aetherlink_saved_hosts", Context.MODE_PRIVATE)
        val rawStored = prefs.getString("hosts_json", null)
        assertNotNull(rawStored)
        assertTrue(rawStored!!.startsWith("enc_v1:"))
        assertFalse(rawStored.contains("super-secret-token"))

        val loaded = SavedHostsStore.loadLastActive(ctx)
        assertEquals("super-secret-token", loaded?.sessionToken)

        // Legacy plaintext migration check
        val legacyJson = SavedHostsStore.toJson(listOf(host.copy(sessionToken = "legacy-tok")))
        prefs.edit().putString("hosts_json", legacyJson).apply()
        val migrated = SavedHostsStore.loadAll(ctx)
        assertEquals("legacy-tok", migrated.first().sessionToken)
        val afterMigration = prefs.getString("hosts_json", null)!!
        assertTrue(afterMigration.startsWith("enc_v1:"))
        assertFalse(afterMigration.contains("legacy-tok"))

        SavedHostsStore.deleteHost(ctx, host.hostUrl)
        assertNull(SavedHostsStore.loadLastActive(ctx))
    }

    @Test
    fun corruptEncryptedStoreIsNeverSilentlyOverwritten() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("aetherlink_saved_hosts", Context.MODE_PRIVATE)
        prefs.edit().putString("hosts_json", "enc_v1:badiv:badcipher").apply()

        assertTrue(SavedHostsStore.loadResult(ctx) is SavedHostsLoadResult.DecryptionFailed)
        var threw = false
        try {
            SavedHostsStore.saveAndSelect(
                ctx,
                SavedHost("PC", "https://192.168.88.4:47299", "tok", "a".repeat(64), 1L),
            )
        } catch (_: SavedHostsDecryptionException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals("enc_v1:badiv:badcipher", prefs.getString("hosts_json", null))
    }
}
