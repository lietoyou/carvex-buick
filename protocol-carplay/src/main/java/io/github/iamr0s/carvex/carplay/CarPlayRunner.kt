package io.github.iamr0s.carvex.carplay

import android.content.Context
import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan
import io.github.iamr0s.carvex.carplay.core.IapFields
import io.github.iamr0s.carvex.carplay.core.IapLink
import io.github.iamr0s.carvex.sessioncore.Options
import io.github.iamr0s.carvex.sessioncore.TransportErrorCategory
import io.github.iamr0s.carvex.sessioncore.TransportException
import io.github.iamr0s.carvex.carplay.core.PairIdentity
import io.github.iamr0s.carvex.sessioncore.Resources
import io.github.iamr0s.carvex.sessioncore.VehicleHandsFreeMonitor
import io.github.iamr0s.carvex.sessioncore.ReceiverNightModeSource
import io.github.iamr0s.carvex.carplay.core.RuntimeIapState
import io.github.iamr0s.carvex.carplay.core.SecurityBinding
import io.github.iamr0s.carvex.carplay.core.TouchSample

/**
 * CarPlay 会话的构造器（A 方案）。
 *
 * 职责限定为「把 Bootstrap 的握手调用与 AirSession 的构造收进协议模块」：
 * 链路的创建、握手后的 handoff/poll 仍留在编排层（那是传输与策略）。
 * 这样 `SessionController` 不再直接 `new AirSession`，也不再直接调 `Bootstrap.*`；
 * `air.xxx` 的媒体调用保持不变，行为与改造前逐字等价。
 *
 * 将来做 B 方案（协议驱动编排）时，把这个类升级成 `ProtocolRunner` 的实现即可。
 */
interface CarPlayHost {
    fun log(message: String)
    fun touch(sample: TouchSample): Boolean
    fun key(prefix: String, usage: Int, down: Boolean): Boolean
    fun failure(cause: Throwable)
    fun runtimeChanged(state: RuntimeIapState)
    fun ui(url: String): Boolean
    fun nightMode(source: ReceiverNightModeSource, mode: Int)
    fun focusOffer()
    fun voice(action: String): Boolean
    fun warn(message: String)
}

class CarPlayRunner(
    private val context: Context,
    private val options: Options,
    private val resources: Resources,
    private val host: CarPlayHost,
    private val modes3B:Boolean=false,
    private val handsFreeAudio:(Boolean)->Unit={},
) {
    private var handsFree:VehicleHandsFreeMonitor?=null

    /** 车机 Wi-Fi 掉了、蓝牙也不在了：这就是"离车"，按终态交给上层（顺带断开 CarWith）。
     *  其它失败原样透传，连接建立期的失败不会因此被判成离车。 */
    private fun fail(t:Throwable){
        val wifiLost=t is java.io.IOException&&(
            t.message?.startsWith("Wi-Fi lost")==true||t.message?.startsWith("Reused Wi-Fi lease lost")==true)
        val adapterOn=runCatching{
            context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled!=false
        }.getOrDefault(true)
        // 蓝牙被用户整体关掉时，Wi-Fi 丢失不能当成"离车"。
        val gone=wifiLost&&adapterOn&&options.leaveVehicleDisconnect&&options.keepVehicleBluetooth&&
            handsFree?.linkPresent==false
        host.failure(if(gone)TransportException(TransportErrorCategory.VEHICLE_GONE,
            "vehicle gone: "+(t.message?:"wifi lost")) else t)
    }
    fun projectionHandoffCommitted(air:AirSession){
        air.projectionHandoffCommitted()
        handsFree?.snapshot("carplay-ready")
    }
    suspend fun openSource(onFailure:(Throwable)->Unit,
        open:suspend(suspend()->android.bluetooth.BluetoothSocket)->android.bluetooth.BluetoothSocket,
        detect:suspend(()->Unit)->Unit):Pair<android.bluetooth.BluetoothSocket,IapLink>{
        if(modes3B){
            handsFree=resources.own(VehicleHandsFreeMonitor(context,options.target,host::log,handsFreeAudio)).also{it.start()}
            return modes3Bluetooth(context,options,resources,host::log,onFailure,open,detect)
        }
        val socket=open{Bootstrap.bluetooth(context,options,resources,host::log)}
        val link=resources.own(IapLink(socket.inputStream,socket.outputStream,host::log,onFailure))
        detect{link.start(allowDirectSyn=true)}
        return socket to link
    }

    /** iAP2 握手（识别/认证/无线交接）；返回协商后的 Wi-Fi 启动信息。 */
    suspend fun negotiate(
        link: IapLink,
        phoneMac: String,
        deviceName: String,
        identity: PairIdentity,
        previous: WifiBootstrap?,
        experimentalIntegrityOnly: Boolean,
        onNowPlayingCommand: ((Int, IapFields) -> Boolean)? = null,
        onDigitalKeyRequest: DigitalKeyMatcher? = null,
        onDeviceWifiInfoRequest: DeviceWifiInfoProvider? = null,
        onCarPlayStartRequest: CarPlayStartRequest? = null,
        onWifiAnnouncement: WifiAnnouncementHandler? = null,
        networkHandoff: IapNetworkHandoff? = null,
    ): WifiBootstrap = Bootstrap.negotiate(
        link, phoneMac, deviceName, identity, previous,
        experimentalIntegrityOnly = experimentalIntegrityOnly,
        log = host::log,
        onNowPlayingCommand = onNowPlayingCommand,
        onDigitalKeyRequest = onDigitalKeyRequest,
        onDeviceWifiInfoRequest = onDeviceWifiInfoRequest,
        onCarPlayStartRequest = onCarPlayStartRequest,
        onWifiAnnouncement = onWifiAnnouncement,
        networkHandoff = networkHandoff,
    )

    /** 加入车机 Wi-Fi 并准备网络路径。 */
    suspend fun openNetwork(bootstrap: WifiBootstrap, onFailure: (Throwable) -> Unit,request:VehicleWifiRequest?): NetworkPath =
        Bootstrap.network(context, bootstrap, resources, host::log, ::fail, request)

    suspend fun prepareNetwork(bootstrap:WifiBootstrap,handoff:IapNetworkHandoff,
        join:suspend(WifiBootstrap)->NetworkPath):NetworkHandoffPipeline.Ready<NetworkPath,CarPlayControlPublication> {
        val pipeline=NetworkHandoffPipeline(handoff,join,
            publish={path:NetworkPath->
                resources.own(CarPlayControlPublication(context,path,options,
                    {runCatching{handoff.requireCurrent()}.isSuccess},host::log,::fail)).also{publication->
                    handoff.configuration()?.endpoint?.addresses.orEmpty().mapNotNull{address->
                        runCatching{Bootstrap.address(path.properties,address)}.getOrNull()
                    }.let(publication::candidates)
                    publication.start()
                }
            },
            discover={path,value->
                val discovery=ReceiverDiscovery(context,path,value,resources,host::log)
                try{
                    discovery.start()
                    val metadata=discovery.await()
                    value.resolved(requireNotNull(metadata.endpoint?.hostAddress),requireNotNull(metadata.port),
                        requireNotNull(metadata.deviceId),metadata.publicKey,metadata)
                }finally{resources.release(discovery)}
            })
        // A late 4301 may already identify the vehicle WLAN before the first Android request.
        return pipeline.open(if(modes3B)handoff.configuration()?:bootstrap else bootstrap)
    }

    /** 构造 AirSession；媒体管线仍由编排层通过返回对象驱动（A 方案）。
     *  `localFps` 与 `sourceContextCurrent` 依赖编排层状态，因此作为参数传入而不是放进 host。 */
    fun openSession(
        path: NetworkPath,
        bootstrap: WifiBootstrap,
        security: SecurityBinding,
        localFps: (Int, Int, Int) -> Int?,
        sourceContextCurrent: () -> Boolean,
        controlPublication: CarPlayControlPublication? = null,
        playbackCodec: CarPlayAudioPlan.Codec? = null,
        playbackSampleRate: Int? = null,
        musicChannel: CarPlayAudioPlan.MusicChannel? = null,
    ): AirSession = AirSession(
        context, path, bootstrap, options, resources,
        host::log,
        host::touch,
        host::key,
        ::fail,
        host::runtimeChanged,
        host::ui,
        host::nightMode,
        host::focusOffer,
        host::voice,
        host::warn,
        localFps,
        { handsFree?.linkPresent ?: true },
        security,
        sourceContextCurrent,
        controlPublication = controlPublication,
        playbackCodec = playbackCodec,
        playbackSampleRate = playbackSampleRate,
        musicChannel = musicChannel,
        modes3B = modes3B,
    )
}
