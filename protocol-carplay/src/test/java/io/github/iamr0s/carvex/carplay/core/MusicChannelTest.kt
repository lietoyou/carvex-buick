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
        AudioCapabilities.Entry(100,"compatibility",0x54L,0x8054L),
        AudioCapabilities.Entry(100,"alert",null,0x4000L),
        AudioCapabilities.Entry(100,"speechRecognition",0x40L,0x40L))

    @Test fun savedPurposeDistinguishesTheTwoMainRoutesAndPreservesOldSelections(){
        for(channel in MusicChannel.entries)assertSame(channel,MusicChannel.fromPreference(channel.label,102))
        assertSame(MusicChannel.MAIN_HIGH,MusicChannel.fromPreference(null,102))
        for(type in listOf(-1,0,100,101,103))assertSame(MusicChannel.MAIN,MusicChannel.fromPreference(null,type))
        assertSame(MusicChannel.MAIN,MusicChannel.fromPreference("unknown",102))
    }

    @Test fun contradictoryFormatPreferencesCannotSwitchMusicChannel(){
        for((channel,codec) in listOf(MusicChannel.MAIN to Codec.PCM16,MusicChannel.MAIN_HIGH to Codec.AAC_LC,
                MusicChannel.COMPATIBILITY to Codec.PCM16)){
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
            assertEquals(if(channel==MusicChannel.COMPATIBILITY)"compatibility" else "media",setup["audioType"])
        }
    }

    @Test fun compatibilityAutomaticallyUsesOnlyItsOwnOutputMask(){
        val channel=MusicChannel.COMPATIBILITY
        val siblings=entries.filterNot{it.audioType=="compatibility"}+
            AudioCapabilities.Entry(101,"compatibility",null,0x8000L)
        fun choose(mask:Long?)=plan.selectPlayback(siblings+AudioCapabilities.Entry(100,"compatibility",0x8000L,mask),
            1,source,musicChannel=channel){true}
        assertNull(choose(null))
        assertNull(choose(0L))
        val pcm=choose(0x8054L)!!
        assertEquals(Codec.PCM16,pcm.format.codec)
        assertEquals(PcmFormat(48000,2),pcm.format.decodedPcm)
        val aac=choose(0x400000L)!!
        assertEquals(Codec.AAC_LC,aac.format.codec)
        assertEquals(PcmFormat(44100,2),aac.format.decodedPcm)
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
