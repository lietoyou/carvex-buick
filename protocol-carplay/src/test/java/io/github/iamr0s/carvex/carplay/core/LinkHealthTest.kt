package io.github.iamr0s.carvex.carplay.core

import org.junit.Assert.*
import org.junit.Test

class LinkHealthTest {
    private fun judge(h:LinkHealth,reader:Boolean?=true,bt:Boolean=true,expected:Boolean=true,
                      silent:Long=2_000,video:Long=37,frames:Long=900)=
        h.judge(reader,bt,expected,silent,video,frames)

    @Test fun vehicleIsGoneOnlyWhenBothBtAndCarplayAreDown(){
        assertEquals("vehicle gone: bluetooth and carplay link lost",
            judge(LinkHealth(),reader=true,bt=false,silent=21_000,video=12_000))
        assertEquals("vehicle gone: bluetooth and carplay link lost",
            judge(LinkHealth(),reader=false,bt=false,silent=0))
    }
    @Test fun establishingSessionIsNeverJudgedAsGone(){
        assertNull("handshake: bluetooth may still be connecting and the reader not started",
            judge(LinkHealth(),reader=false,bt=false,silent=0,frames=0))
        assertNull(judge(LinkHealth(),reader=false,bt=false,silent=25_000,frames=0))
    }
    @Test fun allThreeChannelsMustBeGone(){
        val gone=LinkHealth().judge(true,false,true,21_000,12_000,900,wifiPresent=false,wifiExpected=true)
        assertEquals("vehicle gone: bluetooth and carplay link lost; car wifi gone",gone)
    }
    @Test fun survivingWifiKeepsTheSessionAlive(){
        assertNull("car wifi still there, so nobody left",
            LinkHealth().judge(true,false,true,21_000,12_000,900,wifiPresent=true,wifiExpected=true))
        assertNull("bluetooth still there",
            LinkHealth().judge(true,true,true,21_000,12_000,900,wifiPresent=false,wifiExpected=true))
    }
    @Test fun usbSessionsFallBackToTwoConditions(){
        assertEquals("vehicle gone: bluetooth and carplay link lost",
            LinkHealth().judge(true,false,true,21_000,12_000,900,wifiPresent=false,wifiExpected=false))
    }
    @Test fun lostBluetoothAloneIsNotAVerdict(){
        assertNull("carplay still alive, bluetooth handoff is expected to drop it",
            judge(LinkHealth(),reader=true,bt=false,silent=1_500))
    }
    @Test fun handedOffBluetoothIsIgnoredEntirely(){
        assertNull(judge(LinkHealth(),reader=true,bt=false,expected=false,silent=1_500))
    }
    @Test fun silenceAloneIsNotALostLink(){
        // 音乐暂停、画面静止时车机可能长时间不说话，但我们还在正常发帧，不能判死。
        val health=LinkHealth()
        repeat(10){assertNull(judge(health,silent=20_500,video=37))}
    }
    @Test fun videoStallAloneIsNotALostLink(){
        val health=LinkHealth()
        repeat(10){assertNull(judge(health,silent=1_500,video=30_000))}
    }
    @Test fun bothSoftSignalsForFiveSecondsDecide(){
        val health=LinkHealth()
        repeat(4){assertNull(judge(health,silent=20_500,video=12_000))}
        assertEquals("link idle: control silent 20500ms, video 12000ms (5s)",
            judge(health,silent=20_500,video=12_000))
    }
    @Test fun readerStopDecidesAtOnce(){
        assertEquals("control reader stopped",judge(LinkHealth(),reader=false,bt=true,silent=0))
    }
    @Test fun oneQuietTickClearsTheCount(){
        val health=LinkHealth()
        repeat(4){judge(health,silent=20_500,video=12_000)}
        assertNull(judge(health,silent=2_000,video=37))
        repeat(4){assertNull(judge(health,silent=20_500,video=12_000))}
    }
    @Test fun softSignalsWaitForTheFirstFrame(){
        assertNull(judge(LinkHealth(),silent=60_000,video=60_000,frames=0))
    }
}
