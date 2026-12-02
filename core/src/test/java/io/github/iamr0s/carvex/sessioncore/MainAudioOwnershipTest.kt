package io.github.iamr0s.carvex.sessioncore

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The ownership decision is what keeps a second main stream from being opened while the receiver
 *  owns main audio, so each transition is pinned here rather than only in the transport tests. */
class MainAudioOwnershipTest {
    @Test fun postCallLoanRequiresAcceptanceAndIsReturnedOnMediaStop()=runBlocking {
        var granted=false
        val loans=mutableListOf<Boolean>()
        val owner=MainAudioOwnership({}, {phone->loans+=phone;granted}, {error("unexpected permanent take")}, {false})
        owner.receiverDeclared(true)
        try{owner.takeOwn(postCallLoan=true);fail("loan refused")}catch(_:MainAudioOwnership.ReceiverHeld){}
        assertFalse(owner.allowsMainSend())
        granted=true
        owner.takeOwn(postCallLoan=true);owner.takeOwn()
        assertTrue(owner.allowsMainSend())
        owner.lastStreamClosed(true)
        assertEquals(listOf(true,true,false),loans)
        assertEquals(MainAudioOwnership.State.THEIRS,owner.state())
    }
    /** 通话结束后先像 iPhone 那样重新声明"主音频属于手机"，被接受就不走借用。 */
    @Test fun postCallReclaimIsPreferredOverALoan()=runBlocking {
        val reclaims=mutableListOf<Boolean>()
        val owner=MainAudioOwnership({}, {error("must not borrow when the reclaim is accepted")},
            {error("reclaim uses its own announcer")}, {phone->reclaims+=phone;true})
        owner.receiverDeclared(true)
        owner.takeOwn(postCallLoan=true)
        assertTrue(owner.allowsMainSend())
        assertEquals(listOf(true),reclaims)
        // 重新声明的永久的持有：宿主停媒体时保留协商结果，不把主音频还回去。
        owner.lastStreamClosed(true)
        assertEquals(MainAudioOwnership.State.OURS,owner.state())
    }
    @Test fun refusedReclaimFallsBackToADeclaredLoan()=runBlocking {
        val calls=mutableListOf<String>()
        val owner=MainAudioOwnership({}, {calls+="loan";true}, {calls+="hold";true}, {calls+="reclaim";false})
        owner.receiverDeclared(true)
        owner.takeOwn(postCallLoan=true)
        assertTrue(owner.allowsMainSend())
        assertEquals(listOf("reclaim","loan"),calls)
        // 借用是要还的：宿主停媒体时把主音频交回车机。
        owner.lastStreamClosed(true)
        assertEquals(MainAudioOwnership.State.THEIRS,owner.state())
    }
    /** 车机以 never(1000) 之类的约束占用主音频（倒车提示音）时，手机不能声明拿回，只能等归还。 */
    @Test fun aReceiverConstraintAboveUserInitiatedIsNeverStolen()=runBlocking {
        val calls=mutableListOf<String>()
        val owner=MainAudioOwnership({}, {calls+="loan";true}, {calls+="hold";true}, {calls+="reclaim";true})
        owner.receiverDeclared(true,constraint=1000)
        try{owner.takeOwn(postCallLoan=true);fail("must keep out")}catch(_:MainAudioOwnership.ReceiverHeld){}
        assertEquals(emptyList<String>(),calls)
        assertFalse(owner.allowsMainSend())
        owner.receiverDeclared(false)
        assertTrue(owner.allowsMainSend())
    }
    /** userInitiated(500) 的占用允许手机拿回；这正是别克日志里车机 take=500 的情形。 */
    @Test fun userInitiatedReceiverTakeStillAllowsThePostCallReclaim()=runBlocking {
        val calls=mutableListOf<String>()
        val owner=MainAudioOwnership({}, {calls+="loan";true}, {calls+="hold";true}, {calls+="reclaim";true})
        owner.receiverDeclared(true,constraint=500)
        owner.takeOwn(postCallLoan=true)
        assertTrue(owner.allowsMainSend())
        assertEquals(listOf("reclaim"),calls)
    }
    @Test fun newReceiverTakeInvalidatesInFlightPostCallLoan()=runBlocking {
        lateinit var owner:MainAudioOwnership
        owner=MainAudioOwnership({}, {owner.receiverDeclared(true);true}, {error("unexpected permanent take")},
            {owner.receiverDeclared(true);true})
        owner.receiverDeclared(true)
        try{owner.takeOwn(postCallLoan=true);fail("newer take must win")}catch(_:MainAudioOwnership.ReceiverHeld){}
        assertFalse(owner.allowsMainSend())
    }
    @Test fun oldSenderCannotTransmitOrReleaseReturnedOwnership()=runBlocking {
        val announce=Announce()
        val owner=ownerWith(announce)
        owner.takeOwn()
        val old=owner.streamEpoch()
        owner.receiverDeclared(true)
        owner.receiverDeclared(false)
        assertFalse(owner.allowsMainSend(old))
        owner.lastStreamClosed(false,old)
        assertTrue(owner.allowsMainSend(owner.streamEpoch()))
        assertEquals(listOf(true),announce.arguments)
    }
    @Test fun takeoverDuringAnAcceptedAnnouncementWins()=runBlocking {
        lateinit var owner:MainAudioOwnership
        owner=MainAudioOwnership({}){owner.receiverDeclared(true);true}
        try{owner.takeOwn();fail("late acknowledgement overrode the car")}catch(_:MainAudioOwnership.ReceiverHeld){}
        assertFalse(owner.allowsMainSend())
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
