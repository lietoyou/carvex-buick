package io.github.iamr0s.carvex.carplay.core

import io.github.iamr0s.carvex.pcm.PcmFormat
import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.Codec
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test

/** Regression for retiring the PCM override without deleting negotiated PCM support. */
class SpeechAudioSelectionTest {
    private val source=PcmFormat(24000,1)
    private val pcm=0x40L
    private val opus=0x20000000L
    private lateinit var previous:CarPlayAudioPlan.Transport
    @Before fun setup(){previous=CarPlayAudioPlan.currentTransport;CarPlayAudioPlan.useTransport(CarPlayAudioPlan.Transport.WIRELESS)}
    @After fun restore(){CarPlayAudioPlan.useTransport(previous)}
    private fun entries(mask:Long)=listOf(AudioCapabilities.Entry(100,"alert",null,mask),
        AudioCapabilities.Entry(100,"speechRecognition",mask,mask))

    @Test fun availableCompressedSpeechIsNotOverriddenByAdvertisedPcm() {
        for(category in listOf(2,3)){
            val selected=CarPlayAudioPlan.selectPlayback(entries(opus or pcm),category,source,
                requireDuplex=category==3){true}!!
            assertEquals(CarPlayAudioPlan.Codec.OPUS,selected.format.codec)
            assertEquals(opus,selected.format.bit)
        }
    }
    @Test fun pcmOnlyPeerStillHasNavigationAndDuplexAssistant() {
        for(category in listOf(2,3)){
            val selected=CarPlayAudioPlan.selectPlayback(entries(pcm),category,source,
                requireDuplex=category==3){true}!!
            assertEquals(CarPlayAudioPlan.Codec.PCM16,selected.format.codec)
            assertEquals(source,selected.format.decodedPcm)
            if(category==3)assertTrue(CarPlayAudioPlan.duplexSupported(entries(pcm),selected.route,selected.format))
        }
    }
    @Test fun unavailableEncoderUsesExistingPcmFallbackWithoutAUserSwitch() {
        for(category in listOf(2,3)){
            val selected=CarPlayAudioPlan.selectPlayback(entries(opus or pcm),category,source,
                requireDuplex=category==3){false}!!
            assertEquals(CarPlayAudioPlan.Codec.PCM16,selected.format.codec)
        }
    }
    @Test fun missingFormatsOrCaptureSupportCannotBeInvented() {
        assertNull(CarPlayAudioPlan.selectPlayback(entries(opus),2,source){false})
        assertNull(CarPlayAudioPlan.selectPlayback(entries(opus or pcm),3,source,
            requireDuplex=true,supportsCapture={false}){true})
        assertNull(CarPlayAudioPlan.selectPlayback(emptyList(),3,source){true})
    }
    @Test fun bootstrapAndOnDemandUseTheSameUnmodifiedCodecSelection() {
        val capabilities=entries(opus or pcm)+AudioCapabilities.Entry(102,"media",null,0x800000L)
        for(encoderAvailable in listOf(false,true)){
            val bootstrap=CarPlayAudioPlan.bootstrapPlayback(capabilities,source){encoderAvailable}
            val runtime=listOf(3,2,1).mapNotNull{category->
                CarPlayAudioPlan.selectPlayback(capabilities,category,source,requireDuplex=category==3){encoderAvailable}}
            assertEquals(runtime,bootstrap)
        }
    }

    @Test fun preferenceIsAppliedInsideEachRouteAndNeverForcesAnUnsupportedFormat() {
        val mask=opus or pcm or 0x8000000L
        val capabilities=entries(mask)+listOf(AudioCapabilities.Entry(102,"media",null,0x800000L or pcm),
            AudioCapabilities.Entry(100,"media",null,mask),AudioCapabilities.Entry(101,"default",null,mask))
        for(preference in Codec.entries){
            val plan=CarPlayAudioPlan.bootstrapPlayback(capabilities,source,preference){true}
            assertEquals(listOf(CarPlayAudioPlan.assistant,CarPlayAudioPlan.alert,CarPlayAudioPlan.media),plan.map{it.route})
            val speech=if(preference==Codec.AAC_LC)Codec.AAC_ELD else preference
            assertEquals(listOf(speech,speech,Codec.AAC_LC),plan.map{it.format.codec})
            for(stream in plan){
                val category=stream.route.category
                assertEquals(stream,CarPlayAudioPlan.selectPlayback(capabilities,category,source,
                    requireDuplex=category==3,preferredCodec=preference){true})
            }
        }
        assertEquals(Codec.AAC_ELD,CarPlayAudioPlan.selectPlayback(capabilities,2,source,
            preferredCodec=Codec.OPUS){it.codec!=Codec.OPUS}!!.format.codec)
        assertEquals(Codec.AAC_ELD,CarPlayAudioPlan.selectPlayback(capabilities,3,source,
            requireDuplex=true,supportsCapture={it.codec!=Codec.OPUS},preferredCodec=Codec.OPUS){true}!!.format.codec)
        assertNull(CarPlayAudioPlan.selectPlayback(emptyList(),1,source,preferredCodec=Codec.PCM16){true})
    }
}
