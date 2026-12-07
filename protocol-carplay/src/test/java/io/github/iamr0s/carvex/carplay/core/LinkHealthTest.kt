package io.github.iamr0s.carvex.carplay.core

import org.junit.Assert.*
import org.junit.Test

class LinkHealthTest {
    @Test fun hardSignalsDecideImmediately(){
        assertEquals("vehicle bluetooth link gone",LinkHealth().judge(true,false,0,0,900))
        assertEquals("control reader stopped",LinkHealth().judge(false,true,0,0,900))
    }
    @Test fun softSignalNeedsFiveConsecutiveSeconds(){
        val health=LinkHealth()
        repeat(4){assertNull(health.judge(true,true,20_500,30,900))}
        assertEquals("control silent 20500ms (5s)",health.judge(true,true,20_500,30,900))
    }
    @Test fun oneQuietTickClearsTheCount(){
        val health=LinkHealth()
        repeat(4){health.judge(true,true,20_500,30,900)}
        assertNull(health.judge(true,true,2_000,37,900))
        repeat(4){assertNull(health.judge(true,true,20_500,30,900))}
    }
    @Test fun softSignalsWaitForTheFirstFrame(){
        assertNull(LinkHealth().judge(true,true,60_000,60_000,0))
    }
}
