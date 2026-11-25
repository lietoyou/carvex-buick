package io.github.iamr0s.carvex.carplay

import io.github.iamr0s.carvex.carplay.core.IpLiteral
import java.io.IOException
import java.net.Inet6Address
import java.util.concurrent.atomic.AtomicBoolean

/** Shared by the attempts of one start action, not by separate starts or vehicles. */
class VehicleWifiRequest {
    private val requested=AtomicBoolean()
    val used:Boolean get()=requested.get()
    internal fun claim(){
        if(!requested.compareAndSet(false,true))throw VehicleWifiUnavailable()
    }
}

class VehicleWifiUnavailable:IOException("车机 Wi-Fi 未连接，本次不再申请。可在系统 WLAN 中连接车机热点，再重新发起投屏。")

internal object VehicleWifiMatch {
    fun preferredMhz(channel:Int?):Int?=when {
        channel==null->null
        channel in 1..13->2407+5*channel
        channel==14->2484
        channel in 36..144 && channel%4==0 || channel in 149..177 && (channel-149)%4==0 ->5000+5*channel
        else->null
    }

    fun matches(target:String,observed:String?,addresses:List<String>,allowPeerCheck:Boolean,
        reachable:(Inet6Address)->Boolean):Boolean {
        val ssid=observed?.removeSurrounding("\"")
        if(!ssid.isNullOrBlank() && ssid!="<unknown ssid>")return ssid==target
        if(!allowPeerCheck)return false
        // A generic gateway (or fe80::1 on an unrelated WLAN) is not evidence of the vehicle.
        val peer=addresses.asSequence().mapNotNull{runCatching{IpLiteral.parse(it).address as? Inet6Address}.getOrNull()}
            .firstOrNull{it.isLinkLocalAddress && it.address[11]==0xff.toByte() && it.address[12]==0xfe.toByte()}?:return false
        return reachable(peer)
    }
}
