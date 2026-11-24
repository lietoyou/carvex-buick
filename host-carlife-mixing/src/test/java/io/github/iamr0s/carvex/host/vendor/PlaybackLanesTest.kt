package io.github.iamr0s.carvex.host.vendor

import org.junit.Assert.*
import org.junit.Test

class PlaybackLanesTest {
    @Test fun sharedPlaybackStaysLiveUntilBothSourcesStop(){
        val l=PlaybackLanes(true)
        assertEquals(listOf(1,2,1),(1..3).map(l::lane))
        assertTrue(l.pcm(1));assertTrue(l.state(3,true));assertTrue(l.state(1,false))
        assertFalse(l.state(3,false));assertFalse(l.state(2,false))
    }
    @Test fun upstreamRoutingRemainsSeparate(){
        val l=PlaybackLanes(false)
        assertEquals(listOf(1,2,3),(1..3).map(l::lane))
        assertFalse(l.pcm(1));assertTrue(l.state(3,true));assertFalse(l.state(1,false))
    }
}
