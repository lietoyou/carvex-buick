package io.github.iamr0s.carvex.session

import org.junit.Assert.assertEquals
import org.junit.Test

class EncodingSettingsTest {
    @Test fun automaticKeepsNegotiatedDefaults() {
        val settings = EncodingSettings()
        assertEquals("100/media",settings.musicChannel.label)
        assertEquals(60, settings.fpsLimit(60) { error("unnecessary probe") })
        assertEquals(9_100_000, settings.startingBitrate(9_100_000, null))
        assertEquals(1, settings.keyframeInterval(null))
        assertEquals(2, settings.keyframeInterval(2))
    }

    @Test fun manualChoicesCannotRaiseAReceiverOrHardwareLimit() {
        val settings = EncodingSettings(bitrateMbps=8, fpsCap=30, keyframeSeconds=3)
        assertEquals(30, settings.fpsLimit(60) { it })
        assertEquals(24, settings.fpsLimit(24) { error("no need to raise fps") })
        assertEquals(60, settings.fpsLimit(60) { null })
        assertEquals(8_000_000, settings.startingBitrate(12_000_000, null))
        assertEquals(4_000_000, settings.startingBitrate(3_000_000, 4_000_000))
        assertEquals(3, settings.keyframeInterval(null))
        assertEquals(1, settings.keyframeInterval(1))
    }
}
