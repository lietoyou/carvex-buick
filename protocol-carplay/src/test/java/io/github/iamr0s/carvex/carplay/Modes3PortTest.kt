package io.github.iamr0s.carvex.carplay

import io.github.iamr0s.carvex.carplay.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class Modes3PortTest {
    private val proposal=byteArrayOf(1,5,8,0,5,0xdc.toByte(),0,73,30,3,1,0,2,2,1,2)

    @Test(timeout=5000) fun accessoryTraceThroughFirstAuthRequest(){
        val rx=BoundedByteInput()
        val tx=BoundedByteInput()
        val output=object:OutputStream(){
            override fun write(b:Int){check(tx.offer(byteArrayOf(b.toByte())))}
            override fun write(b:ByteArray,off:Int,len:Int){check(tx.offer(b.copyOfRange(off,off+len)))}
        }
        val worker=Executors.newSingleThreadExecutor()
        IapLink(rx,output,{},{}).use{link->
            try{
                val start=worker.submit{link.startModes3(Modes3Round.ACCESSORY){rx.close()}}
                rx.offer(IapWire.detection+IapWire.detection+
                    IapWire.packet(IapWire.Frame(0x80,201,0,0,proposal)))
                assertArrayEquals(IapWire.detection,IapWire.exact(tx,6))
                val answer=IapWire.read(tx)
                assertEquals(0xc0,answer.flags);assertEquals(201,answer.ack)
                assertArrayEquals(proposal,answer.payload)
                assertFalse(start.isDone);assertNull(link.negotiatedControlSession)
                rx.offer(IapWire.packet(IapWire.Frame(0x40,201,answer.seq,0,byteArrayOf())))
                start.get(2,TimeUnit.SECONDS)
                assertEquals(2,link.negotiatedControlSession?.version)
                val epoch=link.linkEpoch
                rx.offer(IapWire.detection+IapWire.packet(IapWire.Frame(0x80,99,0,0,proposal)))
                assertArrayEquals(IapWire.detection,IapWire.exact(tx,6))
                val restarted=IapWire.read(tx)
                assertTrue(link.linkEpoch>epoch);assertNull(link.negotiatedControlSession)
                assertArrayEquals(proposal,restarted.payload);assertEquals(99,restarted.ack)
                rx.offer(IapWire.packet(IapWire.Frame(0x40,99,restarted.seq,0,byteArrayOf())))
                assertTrue(link.awaitModes3Control(System.nanoTime()+2_000_000_000))
                assertEquals(2,link.generation)
                val auth=worker.submit{Bootstrap.negotiate(link,"02:11:22:33:44:55","test",
                    PairIdentity("test",ByteArray(32)),experimentalIntegrityOnly=true,log={})}
                val request=IapWire.read(tx)
                assertEquals(1,request.session);assertEquals(0xaa00,IapWire.u16(request.payload,4))
                rx.offer(IapWire.packet(IapWire.Frame(0x40,100,request.seq,1,IapWire.csm(0xaa04))))
                assertThrows(java.util.concurrent.ExecutionException::class.java){auth.get(2,TimeUnit.SECONDS)}
            }finally{rx.close();tx.close();worker.shutdownNow()}
        }
    }
    @Test fun passiveAndActiveRoundsHaveSeparateDetectionAndRetryRules(){
        var now=0L;var markers=0
        val writes=mutableListOf<IapWire.Frame>()
        fun sync(round:Modes3Round)=Modes3Sync(round,15,{markers++},{writes+=it},{},{now})
        val first=sync(Modes3Round.ACCESSORY)
        now=7000;first.tick();assertEquals(0,markers);assertTrue(writes.isEmpty())
        now=12000;assertThrows(Modes3Silence::class.java){first.tick()}
        val second=sync(Modes3Round.PHONE)
        second.tick();assertEquals(1,markers)
        second.detection();second.detection();assertEquals(1,markers)
        val syn=writes.single()
        assertEquals(0x80,syn.flags)
        assertArrayEquals(byteArrayOf(1,127,8,0,7,0xd0.toByte(),1,0,30,1,1,0,2),syn.payload)
        repeat(3){now+=2000;second.tick();assertSame(syn,writes.last())}
        now+=2000;assertThrows(Modes3Silence::class.java){second.tick()}
    }
    @Test fun synAckCompletesPhoneRoundOnlyWhenAssociated(){
        val sent=mutableListOf<IapWire.Frame>()
        val sync=Modes3Sync(Modes3Round.PHONE,255,{},{sent+=it},{},{0L})
        sync.detection()
        val reply=IapWire.Frame(0xc0,30,255,0,proposal)
        assertThrows(IllegalArgumentException::class.java){sync.frame(reply.copy(ack=0))}
        assertNotNull(sync.frame(reply))
        assertEquals(0x40,sent.last().flags);assertEquals(30,sent.last().ack)
        assertEquals(255,sent.last().seq)
    }
    @Test fun aMissingFinalAckNeverStartsAnotherRound(){
        var now=0L
        val sync=Modes3Sync(Modes3Round.ACCESSORY,9,{},{},{},{now})
        sync.frame(IapWire.Frame(0x80,1,0,0,proposal))
        now=25000
        assertFalse(assertThrows(SocketTimeoutException::class.java){sync.tick()} is Modes3Silence)
    }
    @Test fun crossedPhoneSynRetainsItsPacketSequence(){
        val sent=mutableListOf<IapWire.Frame>()
        val sync=Modes3Sync(Modes3Round.PHONE,55,{},{sent+=it},{},{0L})
        sync.detection()
        sync.frame(IapWire.Frame(0x80,1,0,0,proposal))
        assertEquals(55,sent.last().seq);assertEquals(0xc0,sent.last().flags)
        assertNotNull(sync.frame(IapWire.Frame(0x40,1,55,0,byteArrayOf())))
    }
    @Test fun freshSocketStaysInSelectedDirection()=runBlocking{
        for(failDial in listOf(false,true)){
            val events=mutableListOf<String>();var serial=0
            val result=modes3Rounds(false,{
                events+="dial";if(failDial)throw IOException("pre-iAP");++serial
            },{fresh->events+="accept:$fresh";++serial},{events+="close:$it"},{socket,round->
                events+="sync:$socket";if(round==Modes3Round.ACCESSORY)throw Modes3Silence("no SYN");true
            },{})
            assertEquals(2 to true,result)
            assertEquals(if(failDial)listOf("dial","accept:false","sync:1","close:1","accept:true","sync:2")
                else listOf("dial","sync:1","close:1","dial","sync:2"),events)
        }
    }
    @Test fun rejectionOrCancellationNeverRedials(){
        for(cause in listOf(SecurityException("authentication"),IOException("closed"),CancellationException("stop"))){
            var dial=0;var close=0
            val failure=runCatching{runBlocking{
                modes3Rounds(false,{++dial},{error("unexpected listener")},{close++},{_,_->throw cause},{})
            }}.exceptionOrNull()
            assertSame(cause,failure);assertEquals(1,dial);assertEquals(1,close)
        }
    }
    @Test fun screenTakeAndCameraReturnKeepAudioAndPreserveBorrowOnRestore(){
        val m=ScreenResourceModes(true)
        fun propose(type:Int,vararg fields:Pair<String,Any>)=m.propose(Plist.dictionary(Plist.encode(mapOf(
            "reasonStr" to "", "resources" to listOf(mapOf("resourceID" to 1,"transferType" to type)+fields)))))
        val audio=m.params()["resources"] as List<*>
        m.commit(requireNotNull(propose(1,"transferPriority" to 500,"takeConstraint" to 500,"borrowConstraint" to 100)))
        assertEquals(2,m.state.owner);assertEquals(2,m.state.permanent)
        assertEquals(audio[1],(m.params()["resources"] as List<*>)[1])
        m.commit(requireNotNull(propose(3,"borrowID" to "backupCamera")))
        assertEquals(m.state,m.restoredScreen())
        assertEquals(m.state,propose(3,"borrowID" to "backupCamera"))
        assertNull(propose(4));assertNull(propose(4,"unborrowID" to "unknown"))
        assertNull(propose(1,"transferPriority" to 100))
        m.commit(requireNotNull(propose(4,"unborrowID" to "backupCamera")))
        assertEquals(1,m.state.owner);assertFalse(m.state.borrowed)
        m.commit(m.restoredScreen());assertEquals(ScreenResourceModes.State(),m.state)
    }
}
