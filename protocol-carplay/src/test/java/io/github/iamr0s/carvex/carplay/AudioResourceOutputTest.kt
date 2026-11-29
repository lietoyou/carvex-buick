package io.github.iamr0s.carvex.carplay

import io.github.iamr0s.carvex.pcm.PcmFormat
import io.github.iamr0s.carvex.carplay.core.ScreenResourceModes
import io.github.iamr0s.carvex.sessioncore.MainAudioOwnership
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AudioResourceOutputTest {
    @Test fun postCallLoanPublishesCurrentOwnerWithoutTakingPermanentOwnership()=runBlocking {
        val modes=ScreenResourceModes(true)
        val implicitBorrow=mapOf("resources" to listOf(mapOf("resourceID" to 2,"transferType" to 1,"takeConstraint" to 500)))
        modes.commit(requireNotNull(modes.propose(implicitBorrow)))
        assertNull(modes.audioState(true,true))
        val take=mapOf("resources" to listOf(mapOf("resourceID" to 2,"transferType" to 1,
            "transferPriority" to 500,"takeConstraint" to 500,"borrowConstraint" to 100)))
        val taken=requireNotNull(modes.propose(take));modes.commit(taken)
        val wire=mutableListOf<Pair<Int,Int>>()
        val owner=MainAudioOwnership({}, {phone->
            val state=requireNotNull(modes.audioState(phone,true))
            val audio=(modes.params(state)["resources"] as List<*>).last() as Map<*,*>
            wire+=(audio["entity"] as Int) to (audio["permanentEntity"] as Int)
            assertEquals(taken.audioTerms,state.audioTerms);modes.commit(state);true
        },{error("must not announce permanent ownership")})
        owner.receiverDeclaredModes(taken)
        owner.takeOwn(true,true)
        assertTrue(modes.state.audioBorrowed);assertTrue(owner.allowsMainSend())
        assertEquals(taken,modes.propose(take))
        owner.lastStreamClosed(true)
        assertEquals(taken,modes.state);assertFalse(owner.allowsMainSend())
        assertEquals(listOf(1 to 2,2 to 2),wire)
    }
    @Test fun permanentMediaRequestCanResumeButBorrowMustWait():Unit=runBlocking {
        val modes=ScreenResourceModes(true)
        val owner=MainAudioOwnership({}){true}
        fun accept(type:Int,take:Int){
            val p=mapOf("resources" to listOf(mapOf("resourceID" to 2,"transferType" to type,"takeConstraint" to take)))
            val next=requireNotNull(modes.propose(p));modes.commit(next);owner.receiverDeclaredModes(next)
        }
        modes.audio(true);accept(3,100)
        try{owner.takeOwn(true);fail("borrowed main audio")}catch(_:MainAudioOwnership.ReceiverHeld){}
        accept(4,100);assertTrue(owner.allowsMainSend())
        accept(1,100);assertFalse(owner.allowsMainSend())
        owner.takeOwn(true);assertTrue(owner.allowsMainSend())
    }
    @Test fun receiverModeTransfersActuallyGateMainAudioPackets():Unit=runBlocking {
        val peer=InetAddress.getLoopbackAddress()
        val receiver=DatagramSocket(0,peer).apply{soTimeout=150}
        val ownership=MainAudioOwnership({}){true}
        val modes=ScreenResourceModes()
        val format=PcmFormat(48000,2)
        val main=CarPlayMediaAudio(DatagramSocket(0,peer),peer,receiver.localPort,format,1,102,
            ByteArray(32),null,{},{},{},canSend=ownership::allowsMainSend)
        fun transfer(type:Int){
            val next=requireNotNull(modes.propose(mapOf("resources" to listOf(mapOf("resourceID" to 2,"transferType" to type)))))
            modes.commit(next);ownership.receiverDeclaredModes(next)
        }
        fun noPacket(){assertThrows(SocketTimeoutException::class.java){receiver.receive(DatagramPacket(ByteArray(2048),2048))}}
        fun packet(){receiver.receive(DatagramPacket(ByteArray(2048),2048))}
        try{
            transfer(1);main.send(1,ByteArray(960),format);noPacket()
            transfer(2);main.send(1,ByteArray(960),format);packet()
            transfer(3);main.send(1,ByteArray(960),format);noPacket()
            transfer(4);main.send(1,ByteArray(960),format);packet()
        }finally{main.close();receiver.close()}
    }
    @Test fun heldMainProducesNoPacketsAndAlternateStillSends():Unit=runBlocking {
        val peer=InetAddress.getLoopbackAddress()
        val mainReceiver=DatagramSocket(0,peer).apply{soTimeout=100}
        val alternateReceiver=DatagramSocket(0,peer).apply{soTimeout=1000}
        val held=AtomicBoolean(true);val leases=AtomicInteger()
        val format=PcmFormat(48000,2)
        val main=CarPlayMediaAudio(DatagramSocket(0,peer),peer,mainReceiver.localPort,format,1,102,
            ByteArray(32),null,{leases.incrementAndGet();Unit},{},{},canSend={!held.get()})
        val alternate=CarPlayMediaAudio(DatagramSocket(0,peer),peer,alternateReceiver.localPort,format,2,101,
            ByteArray(32),null,{},{},{},canSend={true})
        try{
            main.send(1,ByteArray(960),format)
            assertEquals(0,leases.get())
            assertThrows(SocketTimeoutException::class.java){mainReceiver.receive(DatagramPacket(ByteArray(2048),2048))}
            alternate.send(2,ByteArray(960),format)
            val alt=DatagramPacket(ByteArray(2048),2048);alternateReceiver.receive(alt)
            assertEquals(101,alt.data[1].toInt() and 127)
            held.set(false);main.send(1,ByteArray(960),format)
            val received=DatagramPacket(ByteArray(2048),2048);mainReceiver.receive(received)
            assertEquals(102,received.data[1].toInt() and 127);assertEquals(1,leases.get())
            held.set(true);main.send(1,ByteArray(960),format)
            assertThrows(SocketTimeoutException::class.java){mainReceiver.receive(DatagramPacket(ByteArray(2048),2048))}
        }finally{main.close();alternate.close();mainReceiver.close();alternateReceiver.close()}
    }
}
