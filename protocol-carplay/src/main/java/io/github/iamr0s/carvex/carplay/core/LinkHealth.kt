package io.github.iamr0s.carvex.carplay.core

/**
 * 链路是否已经断开。分两级，避免一次抖动就把会话判死：
 *
 * **硬信号（立即断）**
 * - 车机蓝牙 HFP 断开：车机断电/走远时必然发生；
 * - 控制面读线程停止（socket EOF/读异常）。
 *
 * **软信号（连续 5 秒才断）**
 * - 控制面 20 s 没有任何入站报文（正常实测最长 2.0 s）；
 * - 视频 10 s 不出新帧（正常帧龄期峰值 37 ms）。
 *
 * 首帧之前不做判断，避免把握手阶段当断线。
 */
internal class LinkHealth(
    private val controlSilentMs:Long=20_000L,
    private val videoStallMs:Long=10_000L,
    private val confirmTicks:Int=5,
) {
    private var suspect=0

    fun judge(readerRunning:Boolean?,handsetLink:Boolean,controlSilentMs:Long,videoAgeMs:Long,videoFrames:Long):String?{
        if(!handsetLink){suspect=0;return "vehicle bluetooth link gone"}
        if(videoFrames<=0L){suspect=0;return null}
        val soft=when{
            controlSilentMs>this.controlSilentMs -> "control silent ${controlSilentMs}ms"
            videoAgeMs>this.videoStallMs -> "video stalled ${videoAgeMs}ms"
            else -> null
        }
        if(readerRunning==false){suspect=0;return "control reader stopped"}
        if(soft==null){suspect=0;return null}
        suspect++
        return if(suspect>=confirmTicks) "$soft (${suspect}s)" else null
    }
}
