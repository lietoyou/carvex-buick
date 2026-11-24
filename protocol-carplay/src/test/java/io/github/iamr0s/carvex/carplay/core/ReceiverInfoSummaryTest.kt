package io.github.iamr0s.carvex.carplay.core

import org.junit.Assert.*
import org.junit.Test

class ReceiverInfoSummaryTest {
    @Test fun reportsOnlyDeclaredValuesAndKeepsPeerIdentityOut() {
        val raw=mapOf("protocolVersion" to "1.1", "sourceVersion" to "private\nvalue",
            "features" to 0L, "pairingIdentity" to "private", "audioFormats" to emptyList<Any>(),
            "displays" to listOf(mapOf("widthPixels" to 1920, "heightPixels" to 720, "uuid" to "private")),
            "hidDevices" to listOf(mapOf("descriptor" to "private")))
        val summary=receiverInfoSummary(raw,emptyList(),0)
        assertEquals("1.1",summary.protocolVersion)
        assertEquals(0L,summary.features)
        assertEquals(0,summary.selectedDisplay)
        assertEquals(1920,summary.displays.single().width)
        assertNull(summary.displays.single().maxFps)
        assertEquals(0,summary.audioCount)
        assertNull(summary.latencyCount)
        assertEquals(1,summary.hidCount)
        assertFalse(summary.toString().contains("private"))
    }

    @Test fun truncatesDetailsWithoutChangingReportedCountsOrUsingLocalFps() {
        val entry=mapOf("type" to 101, "audioType" to "default", "audioOutputFormats" to 32768)
        val formats=List(20){entry}
        val displays=List(22){mapOf("maxFPS" to 60)}
        val info=receiverInfoSummary(mapOf("displays" to displays, "audioFormats" to formats),
            AudioCapabilities.parse(formats),null)
        assertEquals(20,info.audioCount)
        assertEquals(16,info.audio.size)
        assertNull(info.audio.first().input)
        assertEquals(32768L,info.audio.first().output)
        assertEquals(22,info.displayCount)
        assertEquals(16,info.displays.size)
        assertEquals(60,info.displays.first().maxFps)
        assertNull(info.selectedDisplay)
    }
}
