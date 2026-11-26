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
        val follower=HostAudioFollower({_,category,_->events+="pcm$category"})
        var setup:suspend (Int)->Unit={}
        var teardown:suspend (Int)->Unit={}
        fun start()=follower.start(scope,open={category,_,current->
            assertTrue(current());events+="setup$category";setup(category);Wire(category)
        },attach={events+="attach${it.category}"},retire={
            events+="close${it.category}";it.close();teardown(it.category);events+="ack${it.category}"
        },onError={category,_->events+="error$category"})
        suspend fun state(c:Int,s:Int){follower.state(c,s);yield()}
        suspend fun wake(s:Int){follower.wake(s);yield()}
    }
    private fun run(body:suspend Rig.()->Unit)=runBlocking {
        val rig=Rig(this)
        try{rig.body()}finally{rig.follower.close()}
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
