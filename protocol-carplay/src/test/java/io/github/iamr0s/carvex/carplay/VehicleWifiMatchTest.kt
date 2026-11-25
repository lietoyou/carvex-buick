package io.github.iamr0s.carvex.carplay

import org.junit.Assert.*
import org.junit.Test

class VehicleWifiMatchTest {
    private val peer=listOf("fe80::1234:56ff:feab:cdef")
    @Test fun channelIsOnlyAScanHint() {
        assertEquals(5805,VehicleWifiMatch.preferredMhz(161))
        assertEquals(2462,VehicleWifiMatch.preferredMhz(11))
        assertEquals(2484,VehicleWifiMatch.preferredMhz(14))
        for(c in listOf(null,0,15,37,150,255))assertNull(VehicleWifiMatch.preferredMhz(c))
    }
    @Test fun onlyANewStartCanSubmitAnotherRequest() {
        val start=VehicleWifiRequest()
        assertFalse(start.used)
        start.claim()
        assertTrue(start.used)
        assertThrows(VehicleWifiUnavailable::class.java){start.claim()}
        VehicleWifiRequest().claim()
    }
    @Test fun visibleNameWinsWithoutProbing() {
        assertTrue(VehicleWifiMatch.matches("target","\"target\"",peer,false){error("unexpected probe")})
        assertFalse(VehicleWifiMatch.matches("target","another",peer,true){error("wrong SSID")})
    }
    @Test fun hiddenNameRequiresSpecificReachableCurrentLinkPeer() {
        for(name in listOf(null,"<unknown ssid>","\"<unknown ssid>\"")){
            assertTrue(VehicleWifiMatch.matches("target",name,peer,true){true})
            assertFalse(VehicleWifiMatch.matches("target",name,peer,true){false})
            assertFalse(VehicleWifiMatch.matches("target",name,peer,false){error("unauthenticated")})
        }
        for(ip in listOf("fe80::1","fd00::1","192.168.1.1","example.invalid","::1"))
            assertFalse(VehicleWifiMatch.matches("target",null,listOf(ip),true){error("generic address")})
    }
}
