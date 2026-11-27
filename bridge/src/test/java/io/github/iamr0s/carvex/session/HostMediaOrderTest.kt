package io.github.iamr0s.carvex.session

import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Test

class HostMediaOrderTest {
    @Test fun manualBootstrapRetainsEarlyOrLateNativeEntryBeforeVideoAttachment() = runBlocking {
        for(early in listOf(true,false)){
            val start=CompletableDeferred<Unit>()
            val failed=CompletableDeferred<Throwable>()
            if(early)start.complete(Unit)
            val calls=mutableListOf<String>()
            val session=async(start=CoroutineStart.UNDISPATCHED){
                HostMediaOrder.AFTER_RECEIVER.prepareReceiver({ calls+="RECORD"; 1 }){
                    awaitNativeProjection(start,failed)
                    calls+="host"
                }
            }
            if(!early){assertEquals(listOf("RECORD"),calls);start.complete(Unit)}
            session.await()
            assertEquals(listOf("RECORD","host"),calls)
        }
    }

    @Test fun waitingForHostCanBeCancelledWithoutHandoff() = runBlocking {
        val start=CompletableDeferred<Unit>()
        val wait=async(start=CoroutineStart.UNDISPATCHED){awaitNativeProjection(start,CompletableDeferred());error("unexpected handoff")}
        assertTrue(wait.isActive)
        wait.cancel();wait.join()
        assertTrue(wait.isCancelled);assertFalse(start.isCompleted)
    }
    @Test fun lostTransportExitsWithoutSurfaceHandoff() {
        val start=CompletableDeferred<Unit>()
        val failed=CompletableDeferred<Throwable>()
        val cause=IOException("lost transport")
        failed.complete(cause)
        val reported=assertThrows(IOException::class.java){runBlocking{awaitNativeProjection(start,failed)}}
        assertTrue(generateSequence<Throwable>(reported){it.cause}.any{it===cause})
    }
    @Test fun nativeHostMediaAttachesOnceAfterRecord() = runBlocking {
        val calls = mutableListOf<String>()
        val order = HostMediaOrder.forEntry(true, false)
        order.beforeTransport { error("early host callbacks") }
        order.prepareReceiver({ calls += "RECORD"; 1 }) { assertEquals(1, it); calls += "callbacks" }
        assertEquals(listOf("RECORD", "callbacks"), calls)
    }

    @Test fun rejectedReceiverNeverAttachesAndAudioOnlyHasNoDisplay() {
        val order = HostMediaOrder.forEntry(true, false)
        assertThrows(IOException::class.java) { runBlocking {
            order.prepareReceiver<Int>({ throw IOException("RECORD rejected") }) { error("early host callbacks") }
        } }
        runBlocking {
            var attached = false
            order.prepareReceiver<Int?>({ null }) { assertNull(it); attached = true }
            assertTrue(attached)
        }
    }

    @Test fun manualAndOtherHostModesKeepTheirPreviousBehavior() = runBlocking {
        for (fromHost in listOf(true, false)) {
            var calls = 0
            val order = HostMediaOrder.forEntry(fromHost, true)
            order.beforeTransport { calls++ }
            assertEquals(if (fromHost) 1 else 0, calls)
            order.prepareReceiver({ 1 }) { error("duplicate attachment") }
        }
    }
}
