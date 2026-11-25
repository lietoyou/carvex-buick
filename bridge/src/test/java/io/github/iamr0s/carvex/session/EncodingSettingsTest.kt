package io.github.iamr0s.carvex.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class EncodingSettingsTest {
    @Test fun automaticKeepsNegotiatedDefaults() {
        val settings = EncodingSettings()
        assertEquals(30, settings.canvasFps(60) { minOf(it,30) })
        assertEquals(9_100_000, settings.startingBitrate(9_100_000, null))
        assertEquals(1, settings.keyframeInterval(null))
        assertEquals(2, settings.keyframeInterval(2))
    }

    @Test fun manualRateIsExactEvenAboveReceiverHintButMustBeEncodable() {
        val settings = EncodingSettings(bitrateMbps=8, outputFps=73, keyframeSeconds=3)
        assertEquals(73, settings.canvasFps(30) { it })
        assertThrows(IllegalArgumentException::class.java){settings.canvasFps(30) { 60 }}
        assertThrows(IllegalArgumentException::class.java){settings.canvasFps(30) { null }}
        assertThrows(IllegalArgumentException::class.java){settings.copy(outputFps=0).canvasFps(30){it}}
        assertEquals(8_000_000, settings.startingBitrate(12_000_000, null))
        assertEquals(4_000_000, settings.startingBitrate(3_000_000, 4_000_000))
        assertEquals(3, settings.keyframeInterval(null))
        assertEquals(3, settings.keyframeInterval(1))
    }
}
