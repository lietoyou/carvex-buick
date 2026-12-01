package io.github.iamr0s.carvex.sessioncore

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The ownership decision is what keeps a second main stream from being opened while the receiver
 *  owns main audio, so each transition is pinned here rather than only in the transport tests. */
class MainAudioOwnershipTest {
    @Test fun mediaSelectionIsBoundToTheReceiversCurrentPermissionAndAcknowledgment()=runBlocking {
        var accept=false
        var calls=0
        val owner=MainAudioOwnership({}){calls++;accept}
        owner.receiverDeclared(true,500)
        val old=requireNotNull(owner.selectableMediaVersion())
        owner.receiverDeclared(true,1000)
        assertNull(owner.selectableMediaVersion())
        owner.receiverDeclared(true,500)
        try{owner.takeOwn(true,selectionVersion=old);fail("stale selection")}catch(_:MainAudioOwnership.ReceiverHeld){}
        assertEquals(0,calls)
        val current=requireNotNull(owner.selectableMediaVersion())
        try{owner.takeOwn(true,selectionVersion=current);fail("receiver refused")}catch(_:IllegalStateException){}
        assertFalse(owner.allowsMainSend())
        accept=true
        owner.takeOwn(true,selectionVersion=current)
        assertTrue(owner.allowsMainSend());assertNull(owner.selectableMediaVersion())
    }
    @Test fun postCallLoanNeedsReceiverPermissionAndPositiveAckAndCannotOverrideANewerTake()=runBlocking {
        var calls=0
        var race=false
        lateinit var owner:MainAudioOwnership
        owner=MainAudioOwnership({}, {calls++;if(race)owner.receiverDeclared(true,500,1000);race},{error("not a permanent take")})
        suspend fun held(media:Boolean,resume:Boolean){
            try{owner.takeOwn(media,resume);fail("must remain held")}catch(_:MainAudioOwnership.ReceiverHeld){}
            assertFalse(owner.allowsMainSend())
        }
        for(constraint in listOf(null,500,1000)){
            owner.receiverDeclared(true,500,constraint);held(true,true)
        }
        owner.receiverDeclared(true,500,100);held(true,false);held(false,true)
        assertEquals(0,calls)
        held(true,true);assertEquals(1,calls)
        race=true;held(true,true);assertEquals(2,calls)
    }
    @Test fun unconfirmedLoanReturnCannotEnableAnyMainStream()=runBlocking {
        val owner=MainAudioOwnership({}, {borrow->borrow},{error("not a permanent take")})
        owner.receiverDeclared(true,500,100);owner.takeOwn(true,true)
        try{owner.lastStreamClosed(true);fail("must flag refused return")}catch(_:IllegalStateException){}
        assertFalse(owner.allowsMainSend())
        try{owner.takeOwn(true,true);fail("requires a fresh declaration")}catch(_:MainAudioOwnership.ReceiverHeld){}
        owner.receiverDeclared(false);owner.takeOwn(true);assertTrue(owner.allowsMainSend())
    }
    @Test fun onlyEligibleMediaStartsMayTakeBackMainAudio()=runBlocking {
        val calls=mutableListOf<Boolean>()
        val owner=MainAudioOwnership({}){calls+=it;true}
        suspend fun held(){try{owner.takeOwn(mediaStart=true);fail("receiver still holds audio")}catch(_:MainAudioOwnership.ReceiverHeld){}}
        owner.receiverDeclared(true,500)
        held()
        assertTrue(owner.musicKey(true));owner.musicKey(false);held()
        assertTrue(owner.musicKey(true));owner.takeOwn(mediaStart=true)
        assertTrue(owner.allowsMainSend())
        for(constraint in listOf(null,1000)){
            owner.receiverDeclared(true,constraint)
            assertFalse(owner.musicKey(true));held()
        }
        owner.receiverDeclared(true,100)
        try{owner.takeOwn();fail("non-media cannot take")}catch(_:MainAudioOwnership.ReceiverHeld){}
        owner.takeOwn(mediaStart=true)
        assertEquals(listOf(true,true),calls)
    }
    @Test fun takeoverDuringAnAcceptedAnnouncementWins()=runBlocking {
        lateinit var owner:MainAudioOwnership
        owner=MainAudioOwnership({}){owner.receiverDeclared(true,1000);true}
        try{owner.takeOwn();fail("late acknowledgement overrode the car")}catch(_:MainAudioOwnership.ReceiverHeld){}
        assertFalse(owner.allowsMainSend())
    }
    @Test fun refusedMediaTakePreservesTheReceiverAndConsumesThePlayKey()=runBlocking {
        val owner=MainAudioOwnership({}){false}
        owner.receiverDeclared(true,500);owner.musicKey(true)
        try{owner.takeOwn(true);fail("refusal must not accept")}catch(_:IllegalStateException){}
        assertEquals(MainAudioOwnership.State.THEIRS,owner.state())
        try{owner.takeOwn(true);fail("stale play key")}catch(_:MainAudioOwnership.ReceiverHeld){}
    }
    @Test fun transitionBeginIsVisibleBeforeAnnouncementAndFailureIsPreserved()=runBlocking {
        val logs=mutableListOf<String>()
        val failure=java.io.IOException("test")
        val owner=MainAudioOwnership({logs+=it}){
            assertTrue(logs.last().startsWith("MainAudio transition phase=begin phone=true"))
            throw failure
        }
        try{owner.takeOwn();fail("must propagate")}catch(t:java.io.IOException){assertSame(failure,t)}
        assertEquals(MainAudioOwnership.State.UNKNOWN,owner.state())
        assertTrue(logs.last().contains("phase=failed phone=true"))
        assertTrue(logs.last().contains("error=IOException"))
    }
    @Test fun successfulTransitionsHaveBeginEndPairs()=runBlocking {
        val logs=mutableListOf<String>()
        val owner=MainAudioOwnership({logs+=it}){true}
        owner.takeOwn();owner.releaseOwn()
        val transitions=logs.filter{it.startsWith("MainAudio transition")}
        assertEquals(4,transitions.size)
        assertTrue(transitions[0].contains("phase=begin phone=true"))
        assertTrue(transitions[1].contains("phase=end phone=true accepted=true"))
        assertTrue(transitions[2].contains("phase=begin phone=false"))
        assertTrue(transitions[3].contains("phase=end phone=false accepted=true"))
    }
    private class Announce(var accepted:Boolean=true) {
        val calls=AtomicInteger()
        val arguments=mutableListOf<Boolean>()
        suspend fun invoke(phone:Boolean):Boolean{calls.incrementAndGet();arguments.add(phone);return accepted}
    }
    private fun ownerWith(announce:Announce=Announce())=MainAudioOwnership({},announce::invoke)

    @Test fun unknownWithholdsMainOutputUntilOwnershipIsSettled()=runBlocking {
        val announce=Announce()
        val owner=ownerWith(announce)
        assertEquals(MainAudioOwnership.State.UNKNOWN,owner.state())
        assertFalse("unknown must not send main audio",owner.allowsMainSend())
        owner.takeOwn()
        assertEquals(MainAudioOwnership.State.OURS,owner.state())
        assertTrue(owner.allowsMainSend())
        assertEquals(listOf(true),announce.arguments)
    }
    @Test fun receiverHeldMainSuppressesSetupAndNeverAnnounces()=runBlocking {
        val announce=Announce()
        val owner=ownerWith(announce)
        owner.receiverDeclared(true)
        assertEquals(MainAudioOwnership.State.THEIRS,owner.state())
        assertFalse(owner.allowsMainSend())
        val refused=try{owner.takeOwn();null}catch(t:IllegalStateException){t}
        assertNotNull("receiver-held main audio must suppress a new main SETUP",refused)
        assertEquals("a suppressed SETUP must not touch the control session",0,announce.calls.get())
        assertEquals(MainAudioOwnership.State.THEIRS,owner.state())
    }
    @Test fun receiverWithoutMainAudioStreamIsOursWithoutAnnouncement(){
        val announce=Announce()
        val owner=ownerWith(announce)
        owner.receiverAdvertised(false)
        assertEquals(MainAudioOwnership.State.OURS,owner.state())
        assertTrue(owner.allowsMainSend())
        assertEquals(0,announce.calls.get())
    }
    @Test fun advertisedMainStreamKeepsUnknownUntilWeAnnounce()=runBlocking {
        val announce=Announce()
        val owner=ownerWith(announce)
        owner.receiverAdvertised(true)
        assertEquals("an advertised main stream is not an ownership decision",MainAudioOwnership.State.UNKNOWN,owner.state())
        assertFalse(owner.allowsMainSend())
        owner.takeOwn()
        assertTrue(owner.allowsMainSend())
        assertEquals(1,announce.calls.get())
    }
    @Test fun receiverReleasingOwnershipRestoresMainOutputWithoutAnnouncing()=runBlocking {
        val announce=Announce()
        val owner=ownerWith(announce)
        owner.receiverDeclared(true)
        assertFalse(owner.allowsMainSend())
        owner.receiverDeclared(false)
        assertEquals(MainAudioOwnership.State.OURS,owner.state())
        assertTrue(owner.allowsMainSend())
        assertEquals("the receiver's own declaration needs no announcement from us",0,announce.calls.get())
        owner.takeOwn()
        assertEquals("already accepted: takeOwn must not announce twice",0,announce.calls.get())
    }
    @Test fun receiverTakingOverClearsOurAnnouncedHold()=runBlocking {
        val announce=Announce()
        val owner=ownerWith(announce)
        owner.takeOwn()
        assertTrue(owner.ownHoldAccepted())
        owner.receiverDeclared(true)
        assertEquals(MainAudioOwnership.State.THEIRS,owner.state())
        assertFalse("a hold the receiver took over is gone",owner.ownHoldAccepted())
        assertFalse(owner.allowsMainSend())
    }
    @Test fun rejectedAnnouncementLeavesUnknownAndCanBeRetried()=runBlocking {
        val announce=Announce(accepted=false)
        val owner=ownerWith(announce)
        val refused=try{owner.takeOwn();null}catch(t:IllegalStateException){t}
        assertNotNull("a rejected announcement must fail loudly instead of sending",refused)
        assertEquals(MainAudioOwnership.State.UNKNOWN,owner.state())
        assertFalse(owner.allowsMainSend())
        announce.accepted=true
        owner.takeOwn()
        assertEquals(MainAudioOwnership.State.OURS,owner.state())
        assertTrue(owner.allowsMainSend())
        assertEquals(2,announce.calls.get())
    }
    @Test fun releasingOwnHoldReturnsToUnknownAndDoesNotAnnounceTwice()=runBlocking {
        val announce=Announce()
        val owner=ownerWith(announce)
        owner.takeOwn()
        owner.releaseOwn()
        assertEquals(MainAudioOwnership.State.UNKNOWN,owner.state())
        assertFalse(owner.allowsMainSend())
        assertEquals(listOf(true,false),announce.arguments)
        owner.releaseOwn()
        assertEquals("an already released hold must not announce again",2,announce.calls.get())
    }
    @Test fun takeoverThenReleaseRequiresAFreshAnnouncement()=runBlocking {
        val announce=Announce()
        val owner=ownerWith(announce)
        owner.takeOwn()
        owner.receiverDeclared(true)
        owner.receiverDeclared(false)
        assertEquals(MainAudioOwnership.State.OURS,owner.state())
        assertTrue(owner.ownHoldAccepted())
        assertEquals(1,announce.calls.get())
    }
}
