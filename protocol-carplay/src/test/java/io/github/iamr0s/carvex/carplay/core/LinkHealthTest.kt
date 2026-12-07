package io.github.iamr0s.carvex.carplay.core

import org.junit.Assert.*
import org.junit.Test

class LinkHealthTest {
    private fun judge(h:LinkHealth,reader:Boolean?=true,bt:Boolean=true,expected:Boolean=true,
                      silent:Long=2_000,video:Long=37,frames:Long=900)=
        h.judge(reader,bt,expected,silent,video,frames)

    @Test fun vehicleIsGoneOnlyWhenBothBtAndCarplayAreDown(){
        assertEquals("vehicle gone: bluetooth and carplay link lost",
            judge(LinkHealth(),reader=true,bt=false,silent=21_000))
        assertEquals("vehicle gone: bluetooth and carplay link lost",
            judge(LinkHealth(),reader=false,bt=false,silent=0))
    }
    @Test fun establishingSessionIsNeverJudgedAsGone(){
        assertNull("handshake: bluetooth may still be connecting and the reader not started",
            judge(LinkHealth(),reader=false,bt=false,silent=0,frames=0))
        assertNull(judge(LinkHealth(),reader=false,bt=false,silent=25_000,frames=0))
    }
    @Test fun lostBluetoothAloneIsNotAVerdict(){
        assertNull("carplay still alive, bluetooth handoff is expected to drop it",
            judge(LinkHealth(),reader=true,bt=false,silent=1_500))
    }
    @Test fun handedOffBluetoothIsIgnoredEntirely(){
        assertNull(judge(LinkHealth(),reader=true,bt=false,expected=false,silent=1_500))
    }
    @Test fun carplaySilenceAloneStaysRetryable(){
        val health=LinkHealth()
        repeat(4){assertNull(judge(health,silent=20_500))}
        assertEquals("control silent 20500ms (5s)",judge(health,silent=20_500))
    }
    @Test fun readerStopDecidesAtOnce(){
        assertEquals("control reader stopped",judge(LinkHealth(),reader=false,bt=true,silent=0))
    }
    @Test fun oneQuietTickClearsTheCount(){
        val health=LinkHealth()
        repeat(4){judge(health,silent=20_500)}
        assertNull(judge(health,silent=2_000))
        repeat(4){assertNull(judge(health,silent=20_500))}
    }
    @Test fun softSignalsWaitForTheFirstFrame(){
        assertNull(judge(LinkHealth(),silent=60_000,video=60_000,frames=0))
    }
}
