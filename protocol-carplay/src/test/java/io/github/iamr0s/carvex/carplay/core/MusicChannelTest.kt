package io.github.iamr0s.carvex.carplay.core

import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.Codec
import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.MusicChannel
import io.github.iamr0s.carvex.pcm.PcmFormat
import org.junit.Assert.*
import org.junit.Test

class MusicChannelTest {
    private val plan=CarPlayAudioPlan
    private val source=PcmFormat(44100,2)
    private val entries=listOf(
        AudioCapabilities.Entry(100,"media",null,0x8000L),
        AudioCapabilities.Entry(102,"media",null,0x800000L),
        AudioCapabilities.Entry(100,"alert",null,0x4000L),
        AudioCapabilities.Entry(100,"speechRecognition",0x40L,0x40L))

    @Test fun persistedStreamNumbersRoundTripAndUnknownValuesDefaultToMain(){
        for(channel in MusicChannel.entries)assertSame(channel,MusicChannel.fromStoredType(channel.route.type))
        for(type in listOf(-1,0,101,103))assertSame(MusicChannel.MAIN,MusicChannel.fromStoredType(type))
    }

    @Test fun contradictoryFormatPreferencesCannotSwitchMusicChannel(){
        for((channel,codec) in listOf(MusicChannel.MAIN to Codec.PCM16,MusicChannel.MAIN_HIGH to Codec.AAC_LC)){
            val otherCodec=if(codec==Codec.PCM16)Codec.AAC_LC else Codec.PCM16
            val live=plan.selectPlayback(entries,1,source,preferredCodec=otherCodec,preferredRate=44100,musicChannel=channel){true}!!
            val warm=plan.bootstrapPlayback(entries,source,otherCodec,44100,channel){true}
            assertEquals(channel.route,live.route)
            assertEquals(codec,live.format.codec)
            assertEquals(PcmFormat(48000,2),live.format.decodedPcm)
            assertEquals(live,warm.single{it.route.category==1})
            assertEquals(plan.bootstrapPlayback(entries,source,otherCodec,44100){true}.filter{it.route.category!=1},
                warm.filter{it.route.category!=1})
            val setup=AudioSetupDescription.playback(live.route,live.format,42L,12000)
            assertEquals(channel.route.type,setup["type"])
            assertEquals("media",setup["audioType"])
        }
    }

    @Test fun wrongPurposeInputOnlyOrMissingEncoderCannotSubstituteAnotherRoute(){
        val other=entries.filterNot{it.streamType==100&&it.audioType=="media"} + listOf(
            AudioCapabilities.Entry(100,"media",0x8000L,null),
            AudioCapabilities.Entry(100,"default",null,0x8000L),
            AudioCapabilities.Entry(100,"compatibility",null,0x8000L))
        assertNull(plan.selectPlayback(other,1,source,musicChannel=MusicChannel.MAIN){true})
        assertNull(plan.selectPlayback(entries,1,source,musicChannel=MusicChannel.MAIN_HIGH){false})
        assertEquals(listOf(3,2),plan.bootstrapPlayback(other,source,musicChannel=MusicChannel.MAIN){true}.map{it.route.category})
        assertEquals(plan.media,plan.selectPlayback(entries,1,source){true}!!.route)
    }
}
