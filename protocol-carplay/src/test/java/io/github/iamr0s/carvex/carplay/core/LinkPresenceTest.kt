package io.github.iamr0s.carvex.carplay.core

import org.junit.Assert.*
import org.junit.Test

class LinkPresenceTest {
    @Test fun healthyNeedsAllThreeAtOnce(){
        val p=LinkPresence()
        p.observe(wifi=true,bluetooth=true,carplay=false)
        assertFalse(p.allHealthy)
        p.observe(wifi=true,bluetooth=false,carplay=true)
        assertFalse(p.allHealthy)
        p.observe(wifi=true,bluetooth=true,carplay=true)
        assertTrue(p.allHealthy)
    }
    @Test fun healthyStaysOnceSeen(){
        val p=LinkPresence()
        p.observe(true,true,true)
        p.observe(false,false,false)
        assertTrue("曾经三条齐过，就仍然允许判离车",p.allHealthy)
    }
    @Test fun neverHealthyBlocksTheLeavingVerdict(){
        val health=LinkHealth()
        val gone=health.judge(true,false,true,21_000,12_000,900,wifiPresent=false,wifiExpected=true,healthy=false)
        assertNull("没同时正常过，不许判离车",gone)
    }
    @Test fun healthyAllowsTheLeavingVerdict(){
        val health=LinkHealth()
        assertEquals("vehicle gone: bluetooth and carplay link lost; car wifi gone",
            health.judge(true,false,true,21_000,12_000,900,wifiPresent=false,wifiExpected=true,healthy=true))
    }
}
