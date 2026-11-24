package io.github.iamr0s.carvex.sessioncore

/** One attempt's applied configuration. Android profile/level constants are not SPS identifiers. */
data class VideoEncodingInfo(
    val inputWidth:Int, val inputHeight:Int, val left:Int, val bottom:Int,
    val encoderName:String, val keyframeSeconds:Int, val profile:Int?, val level:Int?, val bitrateMode:Int?,
)
data class AvcStreamInfo(val profileIdc:Int, val constraints:Int, val levelIdc:Int)
data class FrameSample(val count:Long, val fps:Double?)
data class CanvasFrames(val input:FrameSample?, val composed:FrameSample?, val encoded:FrameSample)
data class AudioEncodingInfo(
    val streamType:Int, val codec:String, val rate:Int, val channels:Int, val framesPerPacket:Int,
    val bitrate:Int,
)

/** Only display and audio capabilities, never peer identity or pairing material. */
data class ReceiverInfo(
    val protocolVersion:String?, val sourceVersion:String?, val features:Long?,
    val displayCount:Int?, val displays:List<Display>, val selectedDisplay:Int?,
    val audioCount:Int?, val audio:List<Audio>, val hidCount:Int?, val latencyCount:Int?,
) {
    data class Display(val width:Int?, val height:Int?, val maxFps:Int?)
    data class Audio(val type:Int, val purpose:String?, val input:Long?, val output:Long?)
}
