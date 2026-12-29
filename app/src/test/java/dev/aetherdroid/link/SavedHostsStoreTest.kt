package dev.aetherdroid.link

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SavedHostsStoreTest {
    @Test
    fun upsertAndRemoveRoundtrip() {
        val h1 = SavedHost("Desktop-1", "https://192.168.1.10:47299/", "tok1", "aa".repeat(32), 100L)
        val h2 = SavedHost("Laptop-2", "https://192.168.1.20:47299", "tok2", "bb".repeat(32), 200L)
        val list1 = SavedHostsStore.upsertHost(emptyList(), h1)
        val list2 = SavedHostsStore.upsertHost(list1, h2)
        assertEquals(2, list2.size)
        assertEquals("https://192.168.1.20:47299", list2[0].hostUrl)

        val json = SavedHostsStore.toJson(list2)
        val parsed = SavedHostsStore.parseJson(json)
        assertEquals(2, parsed.size)
        assertEquals("tok1", parsed[1].sessionToken)

        val afterRemove = SavedHostsStore.removeHost(parsed, "https://192.168.1.10:47299")
        assertEquals(1, afterRemove.size)
        assertEquals("Laptop-2", afterRemove[0].hostName)
    }
}
