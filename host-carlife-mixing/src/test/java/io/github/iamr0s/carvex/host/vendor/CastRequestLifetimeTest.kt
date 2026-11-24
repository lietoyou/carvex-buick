package io.github.iamr0s.carvex.host.vendor

import org.junit.Assert.*
import org.junit.Test

class CastRequestLifetimeTest {
    @Test fun closeBeforeSurfacePreventsPrepareAndNeverStops() {
        val cast = CastRequestLifetime()
        assertTrue(cast.close())
        assertFalse(cast.close())
        val calls = mutableListOf<String>()
        assertThrows(IllegalStateException::class.java) {
            cast.prepare({ calls += "stop" }) { calls += "prepare" }
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun closingAfterPrepareStopsExactlyOnce() {
        val cast = CastRequestLifetime()
        val calls = mutableListOf<String>()
        cast.prepare({ calls += "stop" }) { calls += "prepare" }
        assertTrue(cast.close())
        assertFalse(cast.close())
        assertEquals(listOf("prepare", "stop"), calls)
    }

    @Test fun partialPreparePreservesFailureAndStopsOnClose() {
        val cast = CastRequestLifetime()
        var stops = 0
        val failure = IllegalStateException("lost reply")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            cast.prepare({ stops++ }) { throw failure }
        })
        assertEquals(0, stops)
        cast.close()
        assertEquals(1, stops)
    }

    @Test fun closeDuringPrepareDefersOnlyTheStopUntilReturn() {
        val cast = CastRequestLifetime()
        val calls = mutableListOf<String>()
        cast.prepare({ calls += "stop" }) {
            calls += "prepare"
            assertTrue(cast.close())
            assertTrue(cast.closed)
            assertFalse(cast.close())
            calls += "return"
        }
        assertEquals(listOf("prepare", "return", "stop"), calls)
    }
}
