package io.github.iamr0s.carvex.carplay.core

/**
 * 链路是否已经断开。
 *
 * **终态（车机真的没了，需要连 CarWith 一起断）——三条都要凑齐：**
 * - 蓝牙链路消失（车机断电/走远）；**并且**
 * - CarPlay 控制面也断了（读线程停止，或 20 s 没有任何入站报文）；**并且**
 * - 会话走的是车机 Wi-Fi，而这条 Wi-Fi 已经不在了。
 *
 * 只断一两头不算：应用可能主动交接蓝牙，Wi-Fi 也可能只是换了条链路。
 *
 * 只断一头不算：蓝牙掉了但 CarPlay 还在跑（例如应用主动交接了蓝牙），不能因此断会话。
 *
 * **可重试（会话结束但不影响 CarWith）：**
 * - 控制面读线程停止（立即，这是确定性的）；
 * - 控制面静默 20 s **并且** 视频 10 s 不出新帧（需连续 5 秒确认）。
 *
 * 两个软信号必须同时成立才算链路死了：只说“车不说话了”不够——音乐暂停、画面静止时
 * 车机本来就可能长时间不发报文，而我们的画面还在正常发出，此时断会话纯属误杀。
 *
 * 首帧之前不做软判断，避免把握手阶段当断线。
 */
internal class LinkHealth(
    private val controlSilentMs:Long=CONTROL_SILENT_MS,
    private val videoStallMs:Long=VIDEO_STALL_MS,
    private val confirmTicks:Int=5,
) {
    internal companion object {
        const val CONTROL_SILENT_MS:Long=20_000L
        const val VIDEO_STALL_MS:Long=10_000L
    }
    private var suspect=0

    fun judge(readerRunning:Boolean?,handsetLink:Boolean,bluetoothExpected:Boolean,
              controlSilentMs:Long,videoAgeMs:Long,videoFrames:Long,
              wifiPresent:Boolean=true,wifiExpected:Boolean=false,healthy:Boolean=true):String?{
        // 三条链路必须同时正常过，才谈得上"三个都掉了"。没正常过就不做任何判定。
        if(!healthy){suspect=0;return null}
        val controlDown=readerRunning==false||controlSilentMs>this.controlSilentMs
        val wifiGone=wifiExpected&&!wifiPresent
        // 必须先真的连通过（出过帧）才允许判"车机消失"。否则在连接建立阶段——蓝牙还没连上、
        // 控制读线程还没起来——会被误判成车机没了，进而把 CarWith 也断掉，陷入连不上的循环。
        if(bluetoothExpected&&!handsetLink&&controlDown&&videoFrames>0L&&(!wifiExpected||wifiGone)){
            suspect=0
            return "vehicle gone: bluetooth and carplay link lost"+(if(wifiExpected)"; car wifi gone" else "")
        }
        if(videoFrames<=0L){suspect=0;return null}
        if(readerRunning==false){suspect=0;return "control reader stopped"}
        val silent=controlSilentMs>this.controlSilentMs
        val stalled=videoAgeMs>this.videoStallMs
        if(!silent||!stalled){suspect=0;return null}
        suspect++
        if(suspect<confirmTicks)return null
        return "link idle: control silent ${controlSilentMs}ms, video ${videoAgeMs}ms (${suspect}s)"
    }
}
