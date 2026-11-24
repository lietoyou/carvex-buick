package io.github.iamr0s.carvex.carplay

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PublishedControlTest {
    @Test fun directSocketDoesNotWaitForAnUnseenServiceOrInvitation() = runBlocking {
        val calls = mutableListOf<String>()
        val result = openPublishedControl(true, null as String?, { calls += "published" },
            { wait -> assertFalse(wait); calls += "observed"; null },
            { data, direct -> assertNull(data); assertTrue(direct); calls += "connect"; 1 })
        assertEquals(1 to null, result)
        assertEquals(listOf("published", "connect", "observed"), calls)
    }

    @Test fun unreachableDirectSocketFallsBackToDiscoveredAddressAndPort() = runBlocking {
        val attempts = mutableListOf<Boolean>()
        val result = openPublishedControl(true, null as String?, {}, { assertTrue(it); "srv" },
            { data, direct -> attempts += direct; if(direct) throw IOException(); data })
        assertEquals("srv" to "srv", result)
        assertEquals(listOf(true, false), attempts)
    }

    @Test fun noStartRequiresDiscoveryAndCachedMetadataIsNotBrowsedAgain() = runBlocking {
        for(cached in listOf(null, "cached")) {
            val result = openPublishedControl(false, cached, {}, { assertNull(cached); assertTrue(it); "srv" },
                { data, direct -> assertFalse(direct); requireNotNull(data) })
            assertEquals(cached ?: "srv", result.second)
        }
    }

    @Test fun observedConflictAndFailedPublicationAreTerminal() {
        assertThrows(SecurityException::class.java) { runBlocking {
            openPublishedControl(true, null as String?, {}, { throw SecurityException() }, { _, _ -> 1 })
        } }
        assertThrows(IOException::class.java) { runBlocking {
            openPublishedControl(true, null as String?, { throw IOException() },
                { error("discovery before publication") }, { _, _ -> error("connected before publication") })
        } }
    }
}
