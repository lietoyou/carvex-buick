package io.github.iamr0s.carvex.carplay.core

/**
 * 三条链路的当前状态，以及"是否曾经同时正常过"。
 *
 * 离车判定必须先经过这里：只有 [allHealthy] 为 true——也就是蓝牙、车机 Wi-Fi、CarPlay 控制面
 * **三者同时正常过**——才允许后面判断"三个都掉了 = 车机走了"。否则在只连了一部分的场景
 * （例如纯 USB、或应用主动交接了蓝牙）里，会被误判成"离车"。
 *
 * [allHealthy] 在会话内一旦置位就不再回退：正常连通过一次，才谈得上"离开了"。
 */
internal class LinkPresence {
    var wifi:Boolean=false
        private set
    var bluetooth:Boolean=false
        private set
    var carplay:Boolean=false
        private set
    var allHealthy:Boolean=false
        private set

    fun observe(wifi:Boolean,bluetooth:Boolean,carplay:Boolean){
        this.wifi=wifi
        this.bluetooth=bluetooth
        this.carplay=carplay
        if(wifi&&bluetooth&&carplay)allHealthy=true
    }

    fun describe():String="wifi=$wifi bluetooth=$bluetooth carplay=$carplay healthy=$allHealthy"
}
