package io.github.iamr0s.carvex.carplay.core

import io.github.iamr0s.carvex.sessioncore.CapabilityRegistry
import io.github.iamr0s.carvex.sessioncore.MessageId
import org.junit.Assert.*
import org.junit.Test

class IapTrackKeysTest {
    private val allowed = CapabilityRegistry(sentByAccessory = setOf(0, 2, 3).map { MessageId(0x68, it) }.toSet())
    private val descriptor = "05 0C 09 01 A1 01 15 00 25 01 75 01 95 05 09 B0 09 B1 09 B5 09 B6 09 BC 81 02 75 01 95 03 81 03 C0"
    private fun hex(text: String) = text.split(" ").map { it.toInt(16).toByte() }.toByteArray()
    private val events = mutableListOf<Pair<Int, Boolean>>()
    private val keys = IapTrackKeys({ prefix, usage, down ->
        assertEquals("media", prefix); events.add(usage to down); true
    }, {})
    private fun command(id: Int, component: Int, vararg fields: Pair<Int, ByteArray>): IapCommand {
        val body = IapWire.csm(id, listOf(0 to IapWire.be16(component)) + fields)
        return IapCommand.Fields(IapWire.u16(body, 4), IapWire.parseFieldList(body.copyOfRange(6, body.size)))
    }
    private fun start(component: Int = 1, layout: String = descriptor) =
        keys.receive(command(0x6800, component, 4 to hex(layout)), allowed)
    private fun report(value: Int, component: Int = 1) =
        keys.receive(command(0x6802, component, 1 to byteArrayOf(value.toByte())), allowed)

    @Test fun physicalPlaybackAndTrackKeysDispatchOncePerPress() {
        start()
        for (value in listOf(1, 2, 16, 0, 4, 4)) report(value)
        start() // Repeated component declaration while held is not another press.
        for (value in listOf(4, 0, 0, 8, 8, 0, 8, 0)) report(value)
        assertEquals(listOf(0xb0 to true, 0xb0 to false, 0xb1 to true, 0xb1 to false,
            0xb5 to true, 0xb5 to false, 0xb6 to true, 0xb6 to false,
            0xb6 to true, 0xb6 to false), events)
    }

    @Test fun stopAndToggleUseTheDeclaredLayoutAndIgnoreHeldReports() {
        start(layout=descriptor.replace("09 B5 09 B6", "09 B7 09 CD"))
        for(value in listOf(4,4,0,8,8,0,16,0))report(value)
        assertEquals(listOf(0xb7 to true,0xb7 to false,0xcd to true,0xcd to false),events)
    }

    @Test fun eachComponentUsesItsOwnLayoutAndDropsStateOnStopOrDisconnect() {
        start(); start(2, descriptor.replace("09 B5 09 B6", "09 B6 09 B5"))
        report(4); report(4, 2)
        keys.receive(command(0x6803, 1), allowed)
        report(8); report(0, 2)
        start(); report(4)
        keys.clear(); report(0); report(8, 2)
        start(); report(4)
        assertEquals(listOf(0xb5 to true, 0xb6 to true, 0xb6 to false, 0xb5 to true, 0xb5 to true), events)
    }

    @Test fun malformedOrUndeclaredMessagesNeverBecomeKeys() {
        val none = CapabilityRegistry()
        keys.receive(command(0x6800, 1, 4 to hex(descriptor)), none)
        report(4); start(); report(8, 7)
        keys.receive(command(0x6802, 1, 1 to byteArrayOf(4)), none)
        keys.receive(command(0x6802, 1, 1 to byteArrayOf(4, 0)), allowed)
        keys.receive(command(0x6802, 1, 1 to byteArrayOf(4), 1 to byteArrayOf(8)), allowed)
        keys.receive(command(0x6800, 1, 4 to hex("05")), allowed)
        report(8)
        assertTrue(events.isEmpty())
        start(); report(8)
        assertEquals(listOf(0xb6 to true), events)
    }
}
