package io.github.iamr0s.carvex.carplay.core

/**
 * 链路是否已经断开。三条判据并联，命中任意一条就结束会话：
 *
 * 1. 控制面读线程停了（socket EOF / 读异常）；
 * 2. 控制面 20 s 没有任何入站报文（正常播放时实测最长 2.0 s 一条）；
 * 3. 视频 10 s 没有出新帧（正常时帧龄期峰值 37 ms）。
 *
 * 画面还没开始时（[videoFrames] 为 0）不做判断，避免把握手阶段当断线。
 */
internal object LinkHealth {
    const val CONTROL_SILENT_MS = 20_000L
    const val VIDEO_STALL_MS = 10_000L

    fun lostReason(readerRunning:Boolean?,controlSilentMs:Long,videoAgeMs:Long,videoFrames:Long):String? = when{
        videoFrames<=0L -> null
        readerRunning==false -> "control reader stopped"
        controlSilentMs>CONTROL_SILENT_MS -> "control silent ${controlSilentMs}ms"
        videoAgeMs>VIDEO_STALL_MS -> "video stalled ${videoAgeMs}ms"
        else -> null
    }
}
