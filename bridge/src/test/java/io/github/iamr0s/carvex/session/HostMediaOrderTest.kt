package io.github.iamr0s.carvex.session

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HostMediaOrderTest {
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
