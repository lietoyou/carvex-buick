package io.github.iamr0s.carvex.session

import android.media.MediaCodecInfo.CodecProfileLevel as PL
import android.media.MediaCodecInfo.EncoderCapabilities as EC

/** MediaFormat constants, not SPS profile_idc/level_idc values. Null leaves the field automatic. */
data class AvcOptions(val profile:Int?=null,val level:Int?=null,val mode:Int?=null) {
    companion object {
        val profiles=mapOf(PL.AVCProfileBaseline to "Baseline",PL.AVCProfileMain to "Main",PL.AVCProfileHigh to "High")
        val levels=mapOf(PL.AVCLevel3 to "3.0",PL.AVCLevel31 to "3.1",PL.AVCLevel32 to "3.2",
            PL.AVCLevel4 to "4.0",PL.AVCLevel41 to "4.1",PL.AVCLevel42 to "4.2",
            PL.AVCLevel5 to "5.0",PL.AVCLevel51 to "5.1",PL.AVCLevel52 to "5.2")
        val modes=mapOf(EC.BITRATE_MODE_VBR to "VBR",EC.BITRATE_MODE_CBR to "CBR")
        val automatic=AvcOptions()
    }

    /** Return a distinct manual attempt for this encoder, or null to keep the host path. */
    internal fun preferredFor(host:AvcOptions,advertised:List<Pair<Int,Int>>,supportsMode:(Int)->Boolean,
        fits:(Int,Int)->Boolean):AvcOptions? {
        val requested=AvcOptions(host.profile?:profile,host.level?:level,host.mode?:mode)
        if(requested==host || requested.mode?.let{!supportsMode(it)}==true)return null
        if(requested.profile==host.profile && requested.level==host.level)return requested
        // Android needs a profile/level pair. Complete a partial preference only if this
        // exact profile at that level can carry the final canvas, cadence and target bitrate.
        for(p in requested.profile?.let(::listOf)?:profiles.keys){
            val maxima=advertised.filter{it.first==p}.map{it.second}
            val max=maxima.maxOrNull()?:continue
            val choices=requested.level?.let(::listOf)?: (levels.keys+maxima).sorted()
            for(l in choices)if(l<=max && fits(p,l))return requested.copy(profile=p,level=l)
        }
        return null
    }

    internal fun description():String {
        fun label(value:Int?,names:Map<Int,String>)=value?.let{names[it]?:it.toString()}?:"auto"
        return "profile=${label(profile,profiles)} level=${label(level,levels)} mode=${label(mode,modes)}"
    }
}
