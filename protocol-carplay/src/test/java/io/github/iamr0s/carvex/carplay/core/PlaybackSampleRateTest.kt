package io.github.iamr0s.carvex.carplay.core

import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.Codec
import io.github.iamr0s.carvex.pcm.PcmFormat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class PlaybackSampleRateTest {
    private val plan = CarPlayAudioPlan
    private val previousTransport = plan.currentTransport
    private val lc44 = 0x400000L
    private val lc48 = 0x800000L
    private val eld48 = 0x2000000L
    private val opus24 = 0x20000000L
    private val pcm24 = 0x40L
    private val pcm44 = 0x400L
    private val pcm48 = 0x4000L

    @Before fun useWireless() = plan.useTransport(CarPlayAudioPlan.Transport.WIRELESS)
    @After fun restore() = plan.useTransport(previousTransport)

    private fun output(type: Int, purpose: String, mask: Long) = AudioCapabilities.Entry(type, purpose, null, mask)

    @Test fun outputRateCanDifferFromSourceInEitherDirection() {
        val entries = listOf(output(102, "media", lc44 or lc48))
        for ((input, output) in listOf(48000 to 44100, 44100 to 48000)) {
            val source = PcmFormat(input, 2)
            assertEquals(input, plan.selectPlayback(entries, 1, source) { true }!!.format.rate)
            assertEquals(output, plan.selectPlayback(entries, 1, source, preferredRate=output) { true }!!.format.rate)
        }
    }

    @Test fun codecThenRateThenAutomaticOrderAmongSupportedFormats() {
        val entries = listOf(output(102, "media", lc44 or eld48))
        val source = PcmFormat(48000, 2)
        fun choose(codec: Codec?, supports: (CarPlayAudioPlan.Format) -> Boolean) =
            plan.selectPlayback(entries, 1, source, preferredCodec=codec, preferredRate=44100,
                supportsEncoded=supports)!!.format.bit
        assertEquals(lc44, choose(null) { true })
        assertEquals(lc44, choose(Codec.AAC_LC) { true })
        assertEquals(eld48, choose(Codec.AAC_ELD) { true })
        assertEquals(lc44, choose(Codec.AAC_ELD) { it.codec != Codec.AAC_ELD })
        assertEquals(eld48, choose(null) { it.rate != 44100 })
    }

    @Test fun bootstrapAndOnDemandKeepSeparateRoutesEvenWhenAnotherRouteMatches() {
        val entries = listOf(output(102, "media", lc48), output(100, "media", lc44),
            output(100, "alert", lc48), output(101, "default", lc44),
            AudioCapabilities.Entry(100, "speechRecognition", opus24, lc44))
        val source = PcmFormat(44100, 2)
        val bootstrap = plan.bootstrapPlayback(entries, source, preferredRate=44100) { true }
        assertEquals(listOf(plan.assistant, plan.alert, plan.media), bootstrap.map { it.route })
        assertEquals(listOf(24000, 48000, 48000), bootstrap.map { it.format.rate })
        assertEquals(bootstrap, listOf(3, 2, 1).map { category ->
            plan.selectPlayback(entries, category, source, requireDuplex=category==3, preferredRate=44100) { true }
        })
        val exact = plan.bootstrapPlayback(listOf(output(102, "media", lc44 or lc48)), PcmFormat(48000, 2),
            preferredRate=44100) { true }
        assertEquals(lc44, exact.single().format.bit)
    }

    @Test fun pcmRequiresAnImplementedPacketIntervalAndDuplexStillNeedsADecoder() {
        val source = PcmFormat(24000, 1)
        val entries = listOf(output(100, "alert", pcm24 or pcm44 or pcm48))
        fun pcm(rate: Int?) = plan.selectPlayback(entries, 2, source, preferredCodec=Codec.PCM16,
            preferredRate=rate) { error("PCM should not probe an encoder") }!!.format.bit
        assertEquals(pcm24, pcm(null))
        assertEquals(pcm48, pcm(48000))
        assertEquals(pcm24, pcm(44100))
        assertNull(plan.selectPlayback(listOf(output(100, "alert", pcm44)), 2, source, preferredRate=44100) { true })

        val speech = listOf(AudioCapabilities.Entry(100, "speechRecognition", lc44 or opus24, null))
        assertEquals(opus24, plan.selectPlayback(speech, 3, source, requireDuplex=true,
            supportsCapture={ it.rate == 24000 }, preferredRate=44100) { true }!!.format.bit)
    }
}
