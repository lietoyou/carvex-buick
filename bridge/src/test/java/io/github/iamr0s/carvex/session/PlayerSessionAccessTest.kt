package io.github.iamr0s.carvex.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSessionAccessTest {
    private class Fixture {
        var opens = 0
        var snapshots = 0
        var closes = 0
        var rebinds = 0
        var clears = 0
        var denySubscribe = false
        var denySnapshot = false
        val logs = mutableListOf<String>()
        val access = PlayerSessionAccess({
            if (denySubscribe) throw SecurityException()
            opens++
            object : PlayerSubscription {
                override fun snapshot() {
                    snapshots++
                    if (denySnapshot) throw SecurityException()
                }
                override fun close() { closes++ }
            }
        }, { rebinds++ }, { clears++ }, logs::add)
    }

    @Test fun coldStartDoesNotNeedBoundCallbackAndLaterBindingKeepsSubscription() {
        val f = Fixture()
        repeat(2) { f.access.check(granted = true, bound = false) }
        f.access.check(granted = true, bound = true)
        assertEquals(1, f.opens)
        assertEquals(3, f.snapshots)
        assertEquals(1, f.rebinds)
        assertEquals(0, f.clears)
        f.access.close()
        f.access.close()
        assertEquals(1, f.closes)
    }

    @Test fun grantMayArriveMidProjectionAndRevocationStopsReadsDespiteStaleBinding() {
        val f = Fixture()
        repeat(2) { f.access.check(false, true) }
        assertEquals(0, f.opens)
        assertEquals(1, f.clears)
        f.access.check(true, false)
        assertEquals(1, f.snapshots)
        f.access.check(false, true)
        assertEquals(1, f.closes)
        assertEquals(2, f.clears)
        f.access.check(true, false)
        assertEquals(2, f.snapshots)
        assertEquals(2, f.rebinds)
    }

    @Test fun deniedQueriesAreRetriedWithoutAnotherBindingEvent() {
        val f = Fixture()
        f.denySubscribe = true
        val retry = f.access.check(true, false)
        f.denySubscribe = false
        f.denySnapshot = true
        f.access.check(true, false)
        assertEquals(1, f.closes)
        f.denySnapshot = false
        val healthy = f.access.check(true, false)
        assertTrue(retry in 1L until healthy)
        assertEquals(1, f.rebinds)
        assertEquals(1, f.clears)
        assertEquals(2, f.opens)
        assertEquals(1, f.logs.count { "query=denied" in it })
        assertTrue(f.logs.last().contains("query=active"))
    }

    @Test fun bindingLossDoesNotClearAReadablePlayer() {
        val f = Fixture()
        f.access.check(true, true)
        repeat(2) { f.access.check(true, false) }
        assertEquals(1, f.opens)
        assertEquals(1, f.rebinds)
        assertEquals(0, f.clears)
        assertEquals(0, f.closes)
    }
}
