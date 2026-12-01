package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.pcm.PcmFormat
import io.github.iamr0s.carvex.sessioncore.MainAudioOwnership
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class HostAudioFollowerTest {
    private class Wire(val category:Int):AutoCloseable { override fun close(){} }
    private class Rig(val scope:CoroutineScope) {
        val events=mutableListOf<String>()
        val pcm=PcmFormat(44100,2)
        val data=ByteArray(8)
        val firstNonzero=mutableListOf<PcmFormat>()
        val recovery=mutableListOf<String>()
        var now=0L
        val follower=HostAudioFollower({_,category,_->events+="pcm$category"},nanoTime={now},firstMediaPcm={format,_->firstNonzero+=format},
            recoveryLog={recovery+=it})
        var senderReady=true
        var setup:suspend (Int)->Unit={}
        var acquire:suspend (Int,Boolean)->Unit={_,_->}
        var bind:suspend (Int)->Unit={}
        var teardown:suspend (Int)->Unit={}
        var lastClosed:suspend (Boolean)->Unit={}
        fun start()=follower.start(scope,open={category,_,current,resume->
            assertTrue(current());acquire(category,resume);check(current())
            events+="setup$category";setup(category);Wire(category)
        },attach={bind(it.category);events+="attach${it.category}"},retire={wire,hostStopped->
            events+="close${wire.category}";wire.close()
            if(wire.category==1)lastClosed(hostStopped)
            teardown(wire.category);events+="ack${wire.category}"
        },onError={category,_->events+="error$category"},mediaReady={senderReady})
        suspend fun state(c:Int,s:Int){follower.state(c,s);yield()}
        suspend fun wake(s:Int){follower.wake(s);yield()}
        suspend fun handsFree(busy:Boolean){follower.handsFreeAudio(busy);yield()}
    }
    private fun run(body:suspend Rig.()->Unit)=runBlocking {
        val rig=Rig(this)
        try{rig.body()}finally{rig.follower.close()}
    }

    @Test fun nowPlayingSelectionRequiresLiveMusicAndExpiresOnHostStop()=run {
        start();state(1,1)
        assertNull(follower.playingMediaSelection())
        follower.pcm(byteArrayOf(1,0,0,0),1,pcm)
        val selected=requireNotNull(follower.playingMediaSelection())
        assertTrue(selected())
        handsFree(true);assertFalse(selected());handsFree(false)
        wake(1);assertFalse(selected());wake(0)
        senderReady=false;assertFalse(selected());senderReady=true
        state(1,0);state(1,1)
        assertFalse(selected())
    }

    @Test fun musicAndSpeechFollowHostAndWaitForEachAcknowledgment()=run {
        val mediaAck=CompletableDeferred<Unit>()
        val speechAck=CompletableDeferred<Unit>()
        teardown={if(it==1)mediaAck.await() else if(it==3)speechAck.await()}
        start();yield();assertTrue(events.isEmpty())
        state(1,1);state(1,1);state(2,1)
        state(1,0);wake(1);state(3,1);wake(0)
        assertEquals(listOf("setup1","attach1","setup2","attach2","close1"),events)
        mediaAck.complete(Unit);yield()
        assertEquals(listOf("ack1","setup3","attach3"),events.takeLast(3))
        state(3,0);state(3,0);state(1,1)
        assertEquals("close3",events.last())
        speechAck.complete(Unit);yield()
        assertEquals(listOf("ack3","setup1","attach1"),events.takeLast(3))
        assertFalse("close2" in events)
    }

    @Test fun duplicateAndOverlappingNotificationsNeverInventAStopOrResume()=run {
        start();state(1,1);wake(1);wake(1);state(3,1)
        assertEquals(listOf("setup1","attach1"),events)
        state(1,0);state(3,0)
        assertEquals(listOf("ack1","setup3","attach3"),events.takeLast(3))
        wake(0);wake(0);follower.pcm(data,1,pcm);yield()
        assertEquals(listOf("close3","ack3"),events.takeLast(2))
        assertEquals(1,events.count{it=="setup1"})
    }

    @Test fun withdrawnRequestDuringTeardownIsNeverOpened()=run {
        val ack=CompletableDeferred<Unit>();teardown={ack.await()}
        start();state(1,1);state(1,0);wake(1);wake(0);state(1,1)
        ack.complete(Unit);yield()
        assertEquals(listOf("setup1","attach1","close1","ack1","setup1","attach1"),events)
    }

    @Test fun navigationSurvivesUnconfirmedMainTeardown()=run {
        teardown={if(it==1)throw IOException("TEARDOWN timed out")}
        start();state(1,1);state(1,0);wake(1);state(3,1);state(2,1);state(2,0)
        assertEquals(listOf("setup1","attach1","close1","error1","setup2","attach2","close2","ack2"),events)
    }

    @Test fun interruptedMusicWaitsForTeardownWithoutGivingAwayMainAudio()=run {
        val announced=mutableListOf<Boolean>()
        val owner=MainAudioOwnership({}){announced+=it;true}
        setup={owner.takeOwn(mediaStart=true)};lastClosed=owner::lastStreamClosed
        val ack=CompletableDeferred<Unit>();teardown={ack.await()}
        val sound=byteArrayOf(1,0,0,0)
        start();state(1,1);follower.pcm(sound,1,pcm);state(1,0)
        follower.pcm(sound,1,pcm);state(1,1);follower.pcm(data,1,pcm);follower.pcm(sound,1,pcm)
        assertEquals("close1",events.last())
        ack.complete(Unit);yield();state(1,1);follower.pcm(sound,1,pcm)
        assertEquals(listOf(true),announced)
        assertEquals(2,events.count{it=="attach1"})
        assertEquals("pcm1",events.last());assertEquals(listOf(pcm,pcm),firstNonzero)
    }

    @Test fun actualReceiverHoldWinsRegardlessOfWhenMusicStops()=run {
        val announced=mutableListOf<Boolean>()
        val owner=MainAudioOwnership({}){announced+=it;true}
        setup={owner.takeOwn(mediaStart=true)};lastClosed=owner::lastStreamClosed
        start();state(1,1)
        owner.receiverDeclared(true);state(1,0);state(1,1)
        assertEquals(1,events.count{it=="attach1"})
        owner.receiverDeclared(false);follower.mainAudioReturned();yield()
        assertEquals(2,events.count{it=="attach1"})
        state(1,0);owner.receiverDeclared(true,500);state(1,1)
        follower.pcm(byteArrayOf(1,0,0,0),1,pcm);state(1,1)
        assertEquals(2,events.count{it=="attach1"})
        state(1,0);owner.receiverDeclared(false);follower.mainAudioReturned();yield()
        assertEquals(2,events.count{it=="attach1"})
        assertEquals(listOf(true),announced)
    }

    @Test fun hostResumesDuringHandsFreeAndDoesNotNeedAnotherStartOrPlayKey()=run {
        start();state(1,1);handsFree(true)
        assertEquals(listOf("setup1","attach1"),events)
        state(1,0);state(1,1);state(2,1)
        follower.pcm(byteArrayOf(1,0,0,0),1,pcm);follower.mainAudioReturned();yield()
        assertEquals(listOf("setup1","attach1","close1","ack1","setup2","attach2"),events)
        handsFree(false);handsFree(false);state(1,1)
        assertEquals(listOf("setup1","attach1"),events.takeLast(2))
        assertEquals(2,events.count{it=="attach1"})
        assertEquals(1,recovery.size)
    }

    @Test fun interruptedMusicWaitsForTeardownScoReleaseAndLoanAckBeforeSending()=run {
        val ack=CompletableDeferred<Unit>()
        val oldClosed=CompletableDeferred<Unit>()
        val owner=MainAudioOwnership({}, {borrow->
            events+=if(borrow)"borrow" else "return"
            if(borrow)ack.await()
            true
        },{true})
        acquire={category,resume->if(category==1)owner.takeOwn(true,resume)}
        lastClosed=owner::lastStreamClosed;teardown={if(it==1)oldClosed.await()}
        start();state(1,1);handsFree(true);state(1,0);owner.receiverDeclared(true,500,100)
        state(1,1);handsFree(false);state(2,1);follower.pcm(data,1,pcm)
        assertFalse("borrow" in events);assertFalse("pcm1" in events)
        oldClosed.complete(Unit);yield()
        assertEquals("borrow",events.last());assertEquals(1,events.count{it=="setup1"})
        ack.complete(Unit);yield();follower.pcm(data,1,pcm)
        assertEquals("pcm1",events.last());assertEquals(2,events.count{it=="attach1"})
        state(1,0);assertTrue("return" in events);assertFalse(owner.allowsMainSend())
        assertFalse("close2" in events)
    }

    @Test fun onlyInterruptedPlaybackCanBorrowAndLateStartsExpire()=run {
        val resumes=mutableListOf<Boolean>();acquire={_,resume->resumes+=resume}
        start();handsFree(true);handsFree(false);state(1,1) // Paused before the call.
        handsFree(true);state(1,0);handsFree(false);now+=100_000_000;state(1,1)
        handsFree(true);state(1,0);handsFree(false);now+=60_000_000_000;state(1,1)
        handsFree(true);state(1,0);state(1,1);state(1,0);handsFree(false);state(1,1)
        assertEquals(listOf(false,true,false,false),resumes)
    }

    @Test fun releaseBeforeHostStartOrAfterHostCancellationCannotStartPausedMusic()=run {
        start();state(1,1);handsFree(true);state(1,0);state(1,1);state(1,0)
        handsFree(false);follower.pcm(byteArrayOf(1,0,0,0),1,pcm);yield()
        assertEquals(listOf("setup1","attach1","close1","ack1"),events)
        state(1,1)
        assertEquals(listOf("setup1","attach1"),events.takeLast(2))
    }

    @Test fun handsFreeReleaseDoesNotImpersonateAnExplicitPlayOrEvictSpeech()=run {
        val owner=MainAudioOwnership({}){true}
        setup={owner.takeOwn(mediaStart=it==1)}
        start();state(1,1);handsFree(true);state(1,0);state(3,1);state(1,1)
        handsFree(false)
        assertEquals(listOf("setup3","attach3"),events.takeLast(2))
        owner.receiverDeclared(true,500);state(3,0)
        repeat(3){follower.pcm(byteArrayOf(1,0,0,0),1,pcm)};yield()
        assertEquals(1,events.count{it=="attach1"})
        assertEquals(MainAudioOwnership.State.THEIRS,owner.state())
        owner.receiverDeclared(false);follower.mainAudioReturned();yield()
        assertEquals(2,events.count{it=="attach1"})
    }

    @Test fun freshMusicRepairsAClosedSenderOnceAndOnlyAfterTeardownAck()=run {
        val ack=CompletableDeferred<Unit>();teardown={ack.await()}
        val hostStops=mutableListOf<Boolean>();lastClosed={hostStops+=it}
        val music=byteArrayOf(1,0,0,0)
        start();state(1,1);state(2,1);senderReady=false
        follower.pcm(data,1,pcm);yield();assertTrue(recovery.isEmpty())
        repeat(5){follower.pcm(music,1,pcm)};yield()
        assertEquals("close1",events.last());assertEquals(listOf(false),hostStops)
        assertEquals(1,events.count{it=="setup1"})
        senderReady=true;ack.complete(Unit);yield()
        assertTrue(events.indexOf("ack1")<events.lastIndexOf("setup1"))
        assertEquals(2,events.count{it=="attach1"})
        senderReady=false;repeat(5){follower.pcm(music,1,pcm)};yield()
        assertEquals(1,recovery.size);assertEquals(2,events.count{it=="setup1"})
        assertFalse("close2" in events)
    }

    @Test fun repairCannotReopenAfterHostStopOrUnconfirmedTeardown()=run {
        val ack=CompletableDeferred<Unit>();teardown={ack.await()}
        start();state(1,1);senderReady=false;follower.pcm(byteArrayOf(1,0,0,0),1,pcm);yield()
        state(1,0);ack.complete(Unit);yield()
        assertEquals(listOf("close1","ack1"),events.takeLast(2))
        senderReady=true;state(1,1);senderReady=false
        teardown={throw IOException("TEARDOWN timeout")}
        follower.pcm(byteArrayOf(1,0,0,0),1,pcm);yield()
        handsFree(true);handsFree(false);follower.mainAudioReturned();yield()
        assertEquals("error1",events.last());assertEquals(2,events.count{it=="setup1"})
    }

    @Test fun attachFailureRollsBackInsteadOfPreservingMainAudio()=run {
        val announced=mutableListOf<Boolean>()
        val owner=MainAudioOwnership({}){announced+=it;true}
        setup={owner.takeOwn(true)};bind={throw IOException("attach failed")};lastClosed=owner::lastStreamClosed
        start();state(1,1)
        assertEquals(listOf(true,false),announced)
        assertEquals(listOf("setup1","error1","close1","ack1"),events)
    }

    @Test fun rejectedSetupIsNotRetriedByPcmOrDuplicateStart()=run {
        setup={throw IOException("SETUP 400")}
        start();state(1,1);state(1,1);repeat(3){follower.pcm(data,1,pcm)};follower.mainAudioReturned();yield()
        assertEquals(listOf("setup1","error1"),events)
        setup={};state(1,0);state(1,1)
        assertEquals(listOf("setup1","attach1"),events.takeLast(2))
    }

    @Test fun ownershipReturnResumesOnlyTheStillRequestedStream()=run {
        setup={throw MainAudioOwnership.ReceiverHeld()}
        start();state(1,1);state(1,0);follower.mainAudioReturned();yield()
        assertEquals(listOf("setup1"),events)
        state(1,1);setup={};follower.mainAudioReturned();yield()
        follower.mainAudioReturned();yield();follower.pcm(data,1,pcm)
        assertEquals(listOf("setup1","setup1","setup1","attach1","pcm1"),events)
    }
    @Test fun ownerReturnDuringSuppressedOpenIsNotLost()=run {
        val finish=CompletableDeferred<Unit>()
        setup={finish.await();throw MainAudioOwnership.ReceiverHeld()}
        start();state(1,1);follower.mainAudioReturned();setup={};finish.complete(Unit);yield()
        assertEquals(listOf("setup1","setup1","attach1"),events)
    }
    @Test fun lateSetupCannotAttachToANewActivationOfTheSameCategory()=run {
        val first=CompletableDeferred<Unit>();setup={first.await()}
        start();state(1,1);state(1,0);state(1,1)
        first.complete(Unit);yield()
        assertEquals(listOf("setup1","close1","ack1","setup1","attach1"),events)
    }

    @Test fun hostStateBeforeBindIsCoalescedAndPcmCannotStartOrResumeALane()=run {
        follower.state(3,1);follower.state(3,0)
        follower.pcm(data,3,pcm);follower.pcm(data,1,pcm)
        follower.state(1,1);start();yield();follower.pcm(data,1,pcm)
        assertEquals(listOf("setup1","attach1","pcm1"),events)
        state(1,0);follower.pcm(data,1,pcm);yield()
        assertEquals("ack1",events.last())
        follower.close();follower.state(1,1);yield()
        val next=Rig(scope)
        try{next.start();yield();assertTrue(next.events.isEmpty())}finally{next.follower.close()}
    }

    @Test fun hostMixedOutputUsesOnlyOneFixedMediaStreamUntilHostStops()=run {
        assertEquals("100/media",HostAudioFollower.musicRoute.label)
        start();state(1,1);wake(0)
        repeat(3){follower.pcm(data,1,pcm)}
        state(1,0);follower.pcm(data,1,pcm)
        assertEquals(listOf("setup1","attach1","pcm1","pcm1","pcm1","close1","ack1"),events)
    }
}
