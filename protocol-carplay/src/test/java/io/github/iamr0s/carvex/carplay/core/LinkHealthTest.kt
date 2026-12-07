package io.github.iamr0s.carvex.carplay.core

import org.junit.Assert.*
import org.junit.Test

class LinkHealthTest {
    @Test fun anyOnePathDecidesTheLinkIsGone(){
        assertEquals("control reader stopped",LinkHealth.lostReason(false,0,0,900))
        assertEquals("control silent 20500ms",LinkHealth.lostReason(true,20_500,30,900))
        assertEquals("video stalled 12000ms",LinkHealth.lostReason(true,1_500,12_000,900))
        assertNull(LinkHealth.lostReason(true,2_000,37,900))
    }
    @Test fun noVerdictBeforeTheFirstFrame(){
        assertNull(LinkHealth.lostReason(false,60_000,60_000,0))
    }
}
