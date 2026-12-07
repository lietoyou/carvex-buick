package io.github.iamr0s.carvex.carplay
import io.github.iamr0s.carvex.sessioncore.*
import android.content.Context
import android.net.*
import android.os.Build
import io.github.iamr0s.carvex.carplay.core.*
import io.github.iamr0s.carvex.pcm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import java.net.*
import java.io.*
import java.nio.*

data class Screen(val width:Int,val height:Int,val fps:Int,val uuid:String?,val touchId:String?,val touch:HidTouch?)
interface CarPlayAudioStream:NegotiatedAudioTransport {
    fun closeForHostStop()
    suspend fun awaitTeardown()
}
class AirSession(private val context:Context,private val path:NetworkPath,private val bootstrap:WifiBootstrap,
    private val options:Options,private val resources:Resources,private val log:(String)->Unit,
    private val input:(TouchSample)->Boolean,
    /** CarPlay 按键（HID usage）的按下/松开：prefix 是页面（media/keyboard），交由上层按协议映射。 */
    private val carPlayKey:(String,Int,Boolean)->Boolean,
    private val failure:(Throwable)->Unit,
    private val runtimeChanged:(RuntimeIapState)->Unit={},
    /** Car receiver-side requests that need a local reaction (界面切换/日夜/焦点). Defaults keep the
     *  session usable when a caller does not implement them. */
    private val uiRequest:(String)->Boolean={false},
    private val nightMode:(ReceiverNightModeSource,Int)->Unit={_,_->},
    private val focusOffer:()->Unit={},
    /** Car voice request: the raw action text, interpreted by the caller because its value set is not
     *  documented. Reports whether anything acted on it, which decides 200 vs 501. */
    private val voice:(String)->Boolean={false},
    /** Said at most once per session when the system refuses to pin a socket to the car network
     *  (VPN lockdown, WLAN restrictions). See [Bootstrap.bind]. */
    private val warn:(String)->Unit={},
    /** 本机可编的 (宽,高,上限)→实际帧率 查询，用于 display 能力过滤。
     *  注入而不是直接调用 VideoEncoder：编码器属于上层的会话编排层（:session），
     *  而本类在分层上位于它**下面**（:protocol-carplay）。直接引用会形成环。 */
    private val localFps:(Int,Int,Int)->Int?={_,_,_->null},
    /** 车机侧的蓝牙链路是否还在（车机断电/走远时为 false），用于把“链路断开”判准。 */
    private val handsetLink:()->Boolean={true},
    private val securityBinding:SecurityBinding,
    private val sourceContextCurrent:()->Boolean,
    /** Selected internally for this peer; not inferred from physical transport. */
    private val setupInputProvider:SetupInputProvider?=null,
    private val pairedCapabilityGate:Boolean?=null,
    controlPublication:CarPlayControlPublication?=null,
    private val playbackCodec:CarPlayAudioPlan.Codec?=null,
    private val playbackSampleRate:Int?=null,private val modes3B:Boolean=false,
    private val musicChannel:CarPlayAudioPlan.MusicChannel?=null) {
    private val network=path.network
    @Volatile private var address=Bootstrap.address(path.properties,bootstrap.address)
    /** Current endpoint candidates also constrain timing/invitation peers. The
     * publication may already be listening on this attempt's selected Network. */
    @Volatile private var acceptablePeers:Set<java.net.InetAddress> =bootstrap.endpoint?.addresses.orEmpty().mapNotNull{runCatching{Bootstrap.address(path.properties,it)}.getOrNull()}.toSet()+address
    private val bindingRefused=java.util.concurrent.atomic.AtomicBoolean(false)
    /** Report once; permission refusal continues with a selected Wi-Fi source address. */
    private fun pinningRefused(t:SocketException){
        if(!bindingRefused.compareAndSet(false,true))return
        val message="Selected CarPlay network mark denied; continuing with selected Wi-Fi source binding. Actual routing pending: "+t.message
        log(message);warn(message)
    }
    /** 控制面读超时：固件对 AirPlay 控制消息的发送超时默认 60 s（`APSenderSessionMessageSendTimeout`，`S-0121`），
     *  teardown 另按 50 s 封顶（`S-0122`）；这里用 60 s 覆盖两者——TEARDOWN 也走这条连接。
     *  注意外层 phase 的上限仍然先起作用：Stage.SETUP 是 15 s，落在里面的请求实际由 phase 判失败。 */
    private val controlReadTimeoutMs=60_000
    private fun connectedSocket(peer:InetAddress,port:Int,readTimeoutMs:Int=10_000):Socket=Bootstrap.socket(network,peer,port,
        resources,options.bindNetwork,::pinningRefused,
        fallbackLocal={NetworkAddressCandidates.sourceFor(path.properties.linkAddresses.map{
            Bootstrap.address(path.properties,requireNotNull(it.address.hostAddress))},peer)},
        readTimeoutMs=readTimeoutMs)
    @Volatile private var client:RtspClient?=null
    @Volatile private var stopping=false
    @Volatile private var localMediaAddress:InetAddress?=null
    @Volatile private var screen:Screen?=null
    /** Owns teardown even if preparation fails before a video encoder exists. */
    @Volatile private var setupLifecycle:AirPlaySetupSession?=null
    /** 本次会话的连接 URL（`rtsp://<host>/<u64>`）：SETUP/RECORD/TEARDOWN/音频 SETUP 共用。 */
    @Volatile private var connectionPath:String?=null
    @Volatile var receiverAudio:List<AudioCapabilities.Entry> = emptyList();private set
    private var receiverAudioLatencies:List<AudioLatencyCapabilities.Entry> = emptyList()
    @Volatile var requestKeyFrame:(()->Boolean)?=null
    @Volatile var screenOwnership:((Boolean)->Boolean)?=null
    private val commandLock=Any()
    private val events=SessionEventGate(securityBinding){!stopping&&sourceContextCurrent()}
    private val hidKeys=HidKeyRegistry()
    private val controlSiri=SiriRequests{voice(it.toString())}
    private val eventSiri=SiriRequests(allowMissingCSeq=true){voice(it.toString())}
    private val screenModes=ScreenResourceModes(modes3B)
    private val modesWireLock=Any()
    private val phoneSignals=Channel<Unit>(Channel.CONFLATED)
    private val phonePublication=PhoneCallPublication()
    @Volatile var controllerCallChanged:((Boolean)->Unit)?=null
    private val phoneMonitor=PhoneCallMonitor(context){active,source->
        synchronized(commandLock){
            if(!stopping){
                screenModes.controllerCall=active
                controllerCallChanged?.invoke(active)
                log("PhoneCall observation source=$source active=$active entity=${screenModes.phoneCallEntity}")
                phoneSignals.trySend(Unit)
            }
        }
    }
    @Volatile var navigationFeedback:(()->Boolean)?=null
    private val navigationSignals=Channel<Unit>(Channel.CONFLATED)
    fun navigationChanged(){if(!stopping&&navigationFeedback!=null)navigationSignals.trySend(Unit)}
    @Volatile var receiverMainAudio:((held:Boolean)->Unit)?=null
    var requestViewAreas=false
    /** Main audio ownership has to be settled before a main stream exists; see [MainAudioOwnership]. */
    private val audioOwnership:MainAudioOwnership=MainAudioOwnership(log,{announceMainAudio(it,true)},{announceMainAudio(it,false)})
    private suspend fun announceMainAudio(phone:Boolean,loan:Boolean):Boolean = synchronized(modesWireLock){
        val control=client?:throw IllegalStateException("Main audio ownership needs a control session")
        val notification=synchronized(commandLock){
            if(!audioOwnership.pendingStillCurrent())return false
            if(loan && phone && screenModes.phoneCallEntity!=0)return false
            val proposed=screenModes.audioState(phone,loan)?:return false
            mapOf("type" to "modesChanged","params" to screenModes.params(proposed))
        }
        val reply=sendModes(control,notification)
        if("status" in reply && (reply["status"] as? Number)?.toLong()!=0L)return false
        synchronized(commandLock){
            if(!audioOwnership.pendingStillCurrent())return false
            screenModes.commit(screenModes.audioState(phone,loan)?:return false)
            true
        }
    }
    private data class ModeNotice(val body:Map<String,Any?>,val returnedEpoch:Long?)
    private val audioReturnReplies=java.util.concurrent.ConcurrentHashMap<RtspMessage,Long>()
    private val modeOutput=Channel<ModeNotice>(16)
    private val uiRestoreReplies=java.util.concurrent.ConcurrentHashMap<RtspMessage,Map<String,Any?>>()
    private var shared:ByteArray?=null
    private var mfi:AccessoryAuth.Mfi?=null
    private val streamId=Crypto.random.nextLong().and(Long.MAX_VALUE).coerceAtLeast(1)
    private var video:Socket?=null
    // This observer has its own short state lock; polling never waits for the video monitor.
    private val videoDiagnostics=VideoSendDiagnostics(log=log,
        extraThreads={listOfNotNull(client?.diagnosticReaderThread())})
    /** `/info.hidDevices[].uuid` 里登记过的设备；SETUP 之后逐个武装（第 10 章 §2.6）。 */
    private val hidArmUuids=java.util.Collections.synchronizedList(mutableListOf<String>())
    /** HID 报告计数：用来在本次会话的第一条报告上留一条"通道已通"的痕迹。 */
    private val hidReportsSeen=java.util.concurrent.atomic.AtomicLong()
    /** 只记一次的日志键：触摸/未知设备报告很频繁，每次都记会把真正有用的行冲掉。 */
    private val hidLogSeen=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val iapEventSeen=java.util.concurrent.atomic.AtomicInteger(0)
    private fun logOnce(key:String,message:String){if(hidLogSeen.add(key))log(message)}
    /** 未知设备的"内容组合"（uuid+长度+末字节）去重集：与 logOnce 的键同源，但用于放行
     *  同一个设备的**不同**报告。没有它，首见去重会把 03→00→04→00 这一串全吞掉，
     *  而"按键不来"要看的就是这串变化。 */
    private val hidUnknownObserved=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var videoCounter=0L
    private var lastVideoMonoUs:Long?=null
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mainAudioUsers=java.util.concurrent.atomic.AtomicInteger(0)
    private val audioOwnershipLock=Mutex()
    private val audioSetupLock=Mutex()
    /** 本地按 (type, audioType) 查找；不代表对端允许同 type 的不同用途并发。 */
    private val audioStreams=AudioStreamLifecycle(exclusiveTypes=modes3B)
    /** 心跳用：按 category 记已建好的发送端，读它的包数与最后一包时刻。 */
    private val audioTransports=java.util.concurrent.ConcurrentHashMap<Int,NegotiatedAudioTransport>()
    @Volatile private var videoFrames=0L
    @Volatile private var lastVideoNanos=0L
    /** Local recovery policy: remember explicit navigation SETUP refusals for this session only. */
    private val rejectedPromptRoutes=java.util.concurrent.ConcurrentHashMap.newKeySet<CarPlayAudioPlan.Route>()
    /** 每条流响应里的 streamID，仅用于诊断；固件音频关闭路径不把它写入 TEARDOWN。 */
    private val audioStreamIds=java.util.concurrent.ConcurrentHashMap<String,Long>()
    private val musicFeedback=java.util.concurrent.atomic.AtomicReference<MusicReceiverFeedback?>()
    private fun audioKey(type:Int,purpose:String)="$type/$purpose"
    private val runtimeOutput=Channel<ByteArray>(64)
    /** type=130 专用流；建立后手机→车机的 iAP2 字节改走这条 TCP（第 13 章 §2.6b）。 */
    @Volatile private var tunnel:IapTunnel?=null
    /** SETUP 响应里返回的 streamID：专用 RCS 消费者的登记身份；type130 关闭路径尚未闭合。 */
    @Volatile private var tunnelStreamId:Long?=null
    /** 麦克风 type100 响应的 streamID（可缺），仅保留诊断值。 */
    @Volatile private var micStreamId:Long?=null
    private fun micTeardownDescriptor():Map<String,Any?> = AudioTeardownDescriptor.forType(100)
    @Volatile private var runtimeCapabilities=CapabilityRegistry()
    private val iapTrackKeys=IapTrackKeys({prefix,usage,down->
        !stopping&&sourceContextCurrent()&&carPlayKey(prefix,usage,down)
    },log)
    private val nowPlayingPublisher get()=runtime.nowPlaying
    private val subscriptionLock=Any()
    private var runtimeOwnsNowPlaying=false
    private fun emitRuntime(bytes:ByteArray):Boolean{
        if(stopping||!options.experiment)return false
        tunnel?.let{return it.send(bytes)}
        return runtimeOutput.trySend(bytes).isSuccess
    }
    private val bluetoothHandoff=VehicleBluetoothHandoff(options.keepVehicleBluetooth)
    fun projectionHandoffCommitted(){
        if(!modes3B)return
        bluetoothHandoff.projectionReady()
        log(if(options.keepVehicleBluetooth)"Bluetooth policy=keep; no disableBluetooth request; HFP determined by peer"
            else "Bluetooth policy=release; waiting for authenticated runtime control")
        maybeReleaseVehicleBluetooth()
    }
    private fun maybeReleaseVehicleBluetooth(){
        if(!modes3B||options.keepVehicleBluetooth)return
        // Runtime callbacks can run under the iAP lock. Never perform a control request there.
        scope.launch{
            val control=client?:return@launch
            if(stopping||!sourceContextCurrent())return@launch
            val command=bluetoothHandoff.claim(options.phoneMac)?:return@launch
            try{
                val reply=control.plist("POST","/command",command)
                val status=reply["status"]
                if(status==null||(status is Number&&status.toLong()==0L))
                    log("Bluetooth disableBluetooth accepted; physical profile state not confirmed")
                else log("Bluetooth disableBluetooth not accepted: command status="+(status as? Number?: "unknown"))
            }catch(e:Exception){if(!stopping)log("Bluetooth disableBluetooth unconfirmed: "+(if(e is RtspClient.StatusException)"RTSP ${e.status}" else e.javaClass.simpleName))}
        }
    }
    private val runtime:RuntimeIap=RuntimeIap({emitRuntime(it)},log,{state->
        bluetoothHandoff.runtime(state)
        if(state==RuntimeIapState.CONTROL_READY)maybeReleaseVehicleBluetooth()
        log("Runtime iAP state="+state)
        if(state in setOf(RuntimeIapState.SYNCHRONIZING,RuntimeIapState.DEGRADED,RuntimeIapState.CLOSED)){
            runtimeCapabilities=CapabilityRegistry()
            iapTrackKeys.clear()
        }
        synchronized(subscriptionLock){
            if(state==RuntimeIapState.CONTROL_READY)runtimeOwnsNowPlaying=true
            nowPlayingPublisher.linkReady(state==RuntimeIapState.CONTROL_READY)
        }
        runtimeChanged(state)
        if(state==RuntimeIapState.CONTROL_READY)navigationChanged()
    },message={command->
        iapTrackKeys.receive(command,runtimeCapabilities)
        if(command.id in setOf(NowPlayingUpdate.START,NowPlayingUpdate.STOP,0x5003)&&
            runtimeCapabilities.sentByAccessory.any{it.value==command.id}&&
            runtimeCapabilities.receivedByAccessory.any{it.value==NowPlayingUpdate.ID}){
            if(command.id==0x5003)nowPlayingPublisher.setInfo(requireNotNull(command.fields))
            else {
                val fields=command.fields?:return@RuntimeIap
                if(nowPlayingPublisher.command(command.id,fields)&&modes3B){
                    val wanted=command.id==NowPlayingUpdate.START&&
                        NowPlayingUpdate.selection(fields)?.attributes?.contains(NowPlayingUpdate.Attribute(0,0x1a))==true
                    runtimeArtworkSubscription(wanted)
                }
            }
        }
    },negotiate={link->
        Bootstrap.negotiateRuntimeIdentification(link,options.phoneMac,options.carPlayName,PairStore(context).identity(),
            experimentalIntegrityOnly=options.experiment,log=log)
    },identificationAccepted={
        runtimeCapabilities=it.capabilities
        it.adoptNavigation(bootstrap.identification?.navigation)
    },navigationChanged=::navigationChanged)
    private val channelFailed=java.util.concurrent.atomic.AtomicBoolean(false)
    private fun channelFailure(source:String,t:Throwable){
        if(stopping)return // Normal stop owns cleanup; rejected late business is not a new failure.
        // Reader, deadline and waiting writers may observe the same terminal cause.
        if(!channelFailed.compareAndSet(false,true))return
        log("${"channel source="}${source}${" "}"+t.javaClass.simpleName+" "+(t.message?:"no message"))
        failure(t)
    }
    /** SETUP 被拒时点名加密路线：本实现只有 MFi/SAP（`et=16` + `ekey`/`eiv`），没有 FairPlay `/fp-setup`
     *  （W-0024：CarPlay 接收端也不走 FairPlay）。接收端若只认 FairPlay，恰好死在 SETUP 这一步，
     *  日志里必须能一眼看出这是路线缺失，而不是配置写错。 */
    private fun logSetupEncryptionRoute(where:String,status:Int){
        val route=if(mfi!=null)"et=16 (MFi/SAP) with ekey/eiv"
            else "no et/ekey/eiv at all (no MFi material)"
        log("SETUP rejected where="+where+" status="+status+"; this build offers "+route+
            " only: there is no FairPlay /fp-setup, so a receiver that requires FairPlay fails exactly here")
    }
    private val publication=controlPublication?:resources.own(CarPlayControlPublication(context,path,options,
        sourceContextCurrent,log,{channelFailure("invitation-listener",it)}))
    private val published get()=publication.published
    private val invited get()=publication.invited
    private val timingWallClock=CarPlayTiming.WallClock()
    init {
        resources.own(AutoCloseable{events.close();runtime.close();runtimeOutput.close();modeOutput.close();audioStreams.close();client?.close();scope.cancel()})
        // Events may arrive inside RtspClient.request's lock. Never issue a nested
        // request from that callback: a separate writer runs after its reply.
        scope.launch{
            try{for(notification in modeOutput){
                val control=client?:error("Modes before control session")
                val reply=sendModes(control,notification.body)
                notification.returnedEpoch?.let{epoch->synchronized(commandLock){
                    if("status" in reply && (reply["status"] as? Number)?.toLong()!=0L)
                        log("MainAudio return notification declined; waiting for receiver")
                    else if(!stopping && audioOwnership.allowsMainSend(epoch))receiverMainAudio?.invoke(false)
                }}
            }}catch(t:Exception){if(isActive)channelFailure("modes-writer",t)}
        }
        scope.launch{
            try{
                for(bytes in runtimeOutput){
                    val c=client?:error("Runtime iAP before control connection")
                    // Separate IO writer waits for the control result, never the reader/event
                    // worker. The iAP2 ACK is received independently by RuntimeIap.
                    CarPlayControlRequests.sendIap(c,bytes)
                }
            }catch(t:Exception){if(isActive){runtime.fail(t);if(t is IOException)channelFailure("runtime-control-writer",t)}}
        }
    }

    /** App disconnect, not process force-stop. Retain control until the whole
     * session transaction is confirmed or its bounded local failure is known. */
    fun stopNormally(){
        stopping=true
        val control=client;val url=connectionPath;val setup=setupLifecycle
        // The volatile gate rejects new business without waiting for a running
        // host event callback. Keep resource close/join after control completion.
        audioStreams.close();setup?.beginWholeSessionStop()
        runtimeOutput.close();modeOutput.close();scope.cancel()
        try{
            if(control==null||url==null||setup==null||!control.readerRunning){
                log("AirPlay whole-session stop skipped: established session control unavailable")
                return
            }
            log("AirPlay whole-session TEARDOWN begin streams=absent teardownType=absent totalBudgetMs=5000")
            control.stopSession(url)
            log("AirPlay whole-session TEARDOWN accepted; closing local transports")
        }catch(t:Exception){
            // This is our forced local cleanup policy, not EnsureStopped's native error exit.
            log("AirPlay whole-session TEARDOWN unconfirmed: "+t.javaClass.simpleName+"; forcing local cleanup")
        }finally{
            control?.close()
            // Resources closes tunnel/data sockets before runtime.close(). A
            // runtime writer may still hold its link lock in a socket write.
        }
    }
    /**
     * type=130 专用承载（第 13 章 §2.6b）。
     *
     * 固件：SETUP 的流类型 `0x82`，字段 `clientTypeUUID`/`clientUUID`/`channelID`/`controlType`/
     * `sendMessageAsIs` + 8 字节随机 `seed`（`0x251a7d9d0` L98-110）；回复里取 `streamID` 与
     * `NetworkPortData`，只有端口非 0 才走专用；专用流 type=`rmcl`，包为 `asyn`/`comm` 32 字节头，
     * 记录密钥盐 `DataStream-Salt<十进制 seed>`、label `DataStream-Output-Encryption-Key`
     * （`0x2519bfecc` L24-33）。
     *
     * 失败/端口缺失时保持原事件通道路径（`POST /command` 的 `iAPSendMessage`）。
     */
    private fun setupRuntimeTunnel(enabledFeatures:List<*>?){
        val secret=shared
        if(secret==null){log("iAP tunnel skipped: no HAP shared secret");return}
        if(!options.experiment){log("iAP tunnel skipped: experimental mode off");return}
        if(!IapTunnelSetupRequest.enabledBy(enabledFeatures)){
            log("iAP tunnel skipped: peer did not enable iAPChannel; keeping event path")
            return
        }
        val c=client?:return
        // 固件 `iap-setup-exchange24.md:16-27`：seed 是 64 位（signed int64 语义），
        // KDF 用它的**无符号十进制**；请求还必须带 controlType=2、wantsDedicatedSocket=true、
        // 以及 `X-Apple-ProtocolVersion`（父 SETUP 的版本）。
        val seed=java.security.SecureRandom().nextLong()
        val seedText=java.lang.Long.toUnsignedString(seed)
        // 24A446's channelID is a CFString, generated as "<endpoint>-RCS-<counter>".
        // Sending an integer here lets a receiver accept the outer SETUP but return
        // no type130 stream. Use the same AirPlay device identity exposed in SETUP.
        val messageBody=IapTunnelSetupRequest.build(options.phoneMac,seed)
        val message=runCatching{
            c.request("SETUP",connectionPath?:"/",
                Plist.encode(messageBody))
        }.getOrElse{
            log("iAP tunnel SETUP failed: "+it.javaClass.simpleName+" "+(it.message?:""));return
        }
        if(message.status !in 200..299){
            log("iAP tunnel SETUP rejected status="+message.status);return
        }
        val response=if(message.body.isEmpty())emptyMap<String,Any?>()else Plist.dictionary(message.body)
        log("iAP tunnel SETUP response keys="+response.keys.sorted().joinToString(","))
        val reply=runCatching{IapTunnelSetupResponse.parse(response)}.getOrElse{
            log("iAP tunnel SETUP malformed response: "+(it.message?:it.javaClass.simpleName)+"; keeping event path")
            return
        }
        // streamID 是专用 RCS 消费者的登记身份，必须保留下来（TEARDOWN 按 (type,streamID) 定位）。
        tunnelStreamId=reply.streamId
        val port=reply.dataPort
        if(port==null){
            log("iAP tunnel SETUP accepted without dedicated dataPort (streamID="+tunnelStreamId+"); keeping event path")
            return
        }
        val socket=runCatching{connectedSocket(address,port)}.getOrElse{
            log("iAP tunnel connect failed: "+it.javaClass.simpleName+" "+(it.message?:""));return
        }
        resources.own(AutoCloseable{runCatching{socket.close()}})
        val key=Crypto.hkdf(secret,"DataStream-Salt"+seedText,"DataStream-Output-Encryption-Key")
        val t=IapTunnel(socket.getOutputStream(),key,log)
        tunnel=t
        resources.own(t)
        log("iAP tunnel: type130 dataPort="+port+" streamID="+tunnelStreamId+" seed="+seedText+
            "; phone-to-car iAP now uses the dedicated stream")
        // 专用承载上手机不等对端数据就启动链路（固件 `0x24fda7e80` 的 send 路径同样不阻塞）。
        // 本实现还不会构造 `0x80` 主动 SYN，所以这里只装 NO_SYN 兜底：对端一直不说就 7 s 判死，
        // 不用 Detect 探路——专用流上那不是对端期待的开口方式。
        runtime.start(detectOnIdle=false)
    }

    /** 建立会话。返回 null 表示**这台车机没有可用显示**：控制会话与事件通道已经建好，但视频流与
     *  触摸与视频不绑定，独立按键仍可用。调用方按"仅音频/控制"继续。 */
    fun prepare(onReceiverInfo:(ReceiverInfo)->Unit = {},onDisplayNegotiation:()->Unit = {}):Screen? {
        events.requireCurrent()
        bootstrap.requireAuthenticatedBootstrap(options.experiment)
        // Advertise on usable local addresses before discovery/invitation; don't make the
        // first 43/01 address family a prerequisite for trying other candidates.
        val locals=NetworkAddressCandidates.local(path.properties.linkAddresses.map{it.address})
        require(locals.isNotEmpty())
        val observedTiming=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        fun startTiming(local:java.net.InetAddress):java.net.DatagramSocket{
            val socket=resources.own(DatagramSocket(null));Bootstrap.bind(network,socket,options.bindNetwork,::pinningRefused)
            socket.bind(InetSocketAddress(local,0))
            scope.launch{
                try{while(isActive){
                    val b=ByteArray(512);val packet=DatagramPacket(b,b.size);socket.receive(packet)
                    if(packet.address !in acceptablePeers)continue
                    val receivedAt=System.nanoTime()
                    val datagram=b.copyOfRange(packet.offset,packet.offset+packet.length)
                    val reply=CarPlayTiming.reply(datagram,receivedAt,System.nanoTime(),timingWallClock)
                    val shape=datagram.size.toString()+"/"+(datagram.firstOrNull()?.toInt()?.and(255))
                    if(observedTiming.size<16&&observedTiming.add(shape))log("Timing datagram length/firstByte="+shape+" replyBytes="+(reply?.size?:0))
                    if(reply!=null)socket.send(DatagramPacket(reply,reply.size,packet.socketAddress))
                }}catch(t:Exception){if(isActive)channelFailure("timing",t)}
            }
            return socket
        }
        val timings=java.util.concurrent.ConcurrentHashMap<java.net.InetAddress,java.net.DatagramSocket>()
        locals.forEach{local->timings[local]=startTiming(local)}
        publication.candidates(acceptablePeers)
        publication.start() // Idempotent: the network handoff already published on this lease.
        val discovery=if(bootstrap.endpoint?.metadata==null)
            ReceiverDiscovery(context,path,bootstrap,resources,log).also{it.start()}else null
        // Local policy: retain bootstrap-first ordering, but keep each address
        // paired with its own source port. This is not an Apple priority claim.
        fun openControlSocket(candidate:ReceiverMetadata?,includeStart:Boolean):java.net.Socket {
            events.requireCurrent()
            var last:IOException?=null
            val direct=if(includeStart)bootstrap.endpoint?.addresses.orEmpty().mapNotNull{runCatching{Bootstrap.address(path.properties,it)}.getOrNull()} else emptyList()
            log("control endpoint sources: bonjourPort="+(candidate?.port?.toString()?:"none")+" useCurrent4301="+includeStart)
            val discovered=listOfNotNull(candidate?.endpoint)+candidate?.endpoints.orEmpty()
            fun show(xs:List<java.net.InetAddress>)=xs.joinToString(","){a->
                a.hostAddress+(when(a){is java.net.Inet6Address->"(scope="+a.scopeId+")";else->""})}
            // 本端地址要现取：`locals` 是网络就绪那一刻的快照，而 IPv6 link-local 往往晚一步形成
            // （现场日志：IPv4=1/IPv6=0 之后约 1 秒才 IPv6=1），车机却可能只宣告 fe80::。用旧快照会把
            // 唯一可行的候选滤掉。同族过滤保留——拿 IPv4 源去连 IPv6 对端必然失败，等地址就绪才有意义。
            fun currentLocals():List<java.net.InetAddress>{
                val fresh=runCatching{
                    context.getSystemService(ConnectivityManager::class.java)?.getLinkProperties(network)
                }.getOrNull()
                return NetworkAddressCandidates.local((fresh?:path.properties).linkAddresses.map{it.address})
            }
            val waitUntil=System.nanoTime()+3_000_000_000L
            var localsNow=currentLocals()
            var candidates=ControlEndpointCandidates.select(localsNow,direct,bootstrap.port,discovered,candidate?.port)
            while(candidates.isEmpty()&&System.nanoTime()<waitUntil){
                Thread.sleep(150)
                localsNow=currentLocals()
                candidates=ControlEndpointCandidates.select(localsNow,direct,bootstrap.port,discovered,candidate?.port)
            }
            if(candidates.isEmpty())
                throw ConnectException("no usable AirPlay control endpoint; local=["+show(localsNow)+
                    "] iap2=["+show(direct)+"] bonjour=["+show(discovered)+"]")
            log("control candidates="+candidates.joinToString(","){it.source.toString()+"@"+it.address.hostAddress+":"+it.port}+" local="+show(localsNow))
            for(candidate in candidates){
                try{ return connectedSocket(candidate.address,candidate.port) }
                catch(t:IOException){
                    last=t
                    log("control connect failed source="+candidate.source+" at "+candidate.address.hostAddress+":"+candidate.port+" "+(t.message?:t.javaClass.simpleName))
                }
            }
            throw last?:ConnectException("control connect produced no attempt")
        }
        val (controlSocket,observed)=try{runBlocking{
            openPublishedControl(bootstrap.endpointSource==SecurityEntry.IAP_START && bootstrap.startSessionReady,
                bootstrap.endpoint?.metadata,
                awaitPublication={if(withTimeoutOrNull(25000){published.await();true}!=true)
                    throw SocketTimeoutException("AirPlay control publication deadline")},
                resolve={wait->
                    events.requireCurrent()
                    try{requireNotNull(discovery).forControl(wait)}
                    catch(t:IOException){log("Bonjour unavailable: "+t.javaClass.simpleName);null}
                },connect=::openControlSocket)
        }}finally{discovery?.let{resources.release(it)}}
        val metadata=observed?:ReceiverMetadata(null,bootstrap.publicKey,null,endpoint=address)
        log("Startup control socket ready; Bonjour metadata="+(observed!=null)+" invitationObserved="+invited.isCompleted)
        acceptablePeers=acceptablePeers+listOfNotNull(metadata.endpoint)+metadata.endpoints
        publication.candidates(acceptablePeers)
        val store=PairStore(context);val identity=store.identity()
        address=controlSocket.inetAddress
        val controlLocal=controlSocket.localAddress
        localMediaAddress=controlLocal
        // 控制连接可能落在准备阶段快照里没有的本端地址上——IPv6 link-local 常晚于 IPv4 形成，
        // 现场（DiPlay，2026-10-27）就是控制连接走了 fe80::、而 timing 表里只有 IPv4 的那一份，
        // 原来的 first{同族} 直接抛 NoSuchElementException。这里为该地址补一个 timing 端点；
        // mDNS 发布已在准备阶段完成，不重复发布。
        val timing=timings[controlLocal]?:run{
            log("timing endpoint missing for control source "+controlLocal.hostAddress+
                "(scope="+(controlLocal as? Inet6Address)?.scopeId+"); binding one now")
            startTiming(controlLocal).also{timings[controlLocal]=it}
        }
        val c=RtspClient(controlSocket.getInputStream(),controlSocket.getOutputStream(),{event(it)}).also{control->
            control.afterEventReply=::eventReplied
            control.abortTransport={controlSocket.close()}
            // Session failure closes resources and may join media workers. Never run that
            // blocking cleanup on the control reader itself.
            control.onFailure={t->scope.launch{channelFailure("control-transport",t)}}
            control.onExchange={exchange->
                log("Control exchange phase="+exchange.phase+" method="+exchange.method+" path="+exchange.path+" cseq="+exchange.cseq+
                    " bodyBytes="+exchange.bodyBytes+" elapsedMs="+exchange.elapsedMs+
                    " lockWaitMs="+exchange.lockWaitMs+
                    (exchange.commandType?.let{" command="+it}?:"")+
                    " responseCseq="+(exchange.responseCseq?:"none")+
                    " status="+exchange.status+" error="+exchange.error)
            }
        };client=c
        // 世代证据只来自 Bonjour 一侧：配对发生在 GET /info 之前，那时还没有 /info 的
        // protocolVersion/features（那一路证据在 SETUP 之后补记，见下面的 INFO 行）。
        val generation=AirPlayGenerations.estimate(AirPlayGenerationEvidence(
            protocolVersion=metadata.protocolVersion,sourceVersion=metadata.sourceVersion,
            features=AirPlayCapabilities(metadata.effectiveFeatures),services=metadata.services))
        log("AirPlay generation hint (diagnostic only): "+AirPlayGenerations.describe(generation)+
            "${"; evidence Bonjour protovers="}"+(metadata.protocolVersion?:"${"missing"}")+
            " srcvers="+(metadata.sourceVersion?:"${"missing"}")+
            " featuresLow64="+(metadata.effectiveFeatures?.let{"0x"+it.toString(16)}?:"${"missing"}")+
            "${" services="}"+metadata.services.sorted().joinToString(",").ifEmpty{"${"none found"}"})
        events.requireCurrent()
        val inputs=bootstrap.securityInputs(securityBinding,metadata,networkReady=true,endpointValidated=true,
            pairedCapabilityGate=pairedCapabilityGate,experimentalIntegrityOnly=options.experiment,
            sourceContextCurrent=sourceContextCurrent())
        log("iAP2 4301 peer declarations: "+(bootstrap.startSession?.startSessionPeerInfo?.toString()?:"unavailable")+
            "; preserved independently of Bonjour; no version-based authentication override")
        log("AirPlay security capabilities: "+AirPlaySecurityCapabilities(metadata.effectiveFeatures,metadata.effectiveFeatureEvidence).diagnostic())
        val securityRoute=SecurityRouter.route(inputs)
        log("AirPlay security route="+securityRoute+" controlVersion="+inputs.controlVersion+
            " endpointSource="+inputs.endpointSource+" startReady="+inputs.startReady)
        when(securityRoute){
            SecurityRoute.PAIRED->{
                val identifier=PairingIdentityBinding.optionalIdentifier(bootstrap.startSession?.receiver,metadata.deviceId,metadata.pairingId)
                // 固件对 /info 与 Bonjour 的 deviceID 冲突是"保留原值并继续"，这里保持一致，只记录。
                if(PairingIdentityBinding.lastDeviceIdConflict)
                    log("receiver deviceID conflicts with Bonjour identity; keeping the advertised identity")
                if(options.experiment&&identifier==null&&inputs.startReady&&metadata.pairingId.isNullOrBlank()){
                    // 4301 can provide a complete endpoint while Bonjour is unavailable. In this
                    // experimental-only path, Pair Setup learns the real HAP identifier first;
                    // the receiver is only a storage alias and is never compared to that HAP id.
                    val receiverAlias=bootstrap.startSession?.receiver?:bootstrap.receiver
                    val homeKit=HomeKit(c,identity,ExperimentalHapV11::srp)
                    val previous=store.experimental.loadFallback(identity,receiverAlias)
                    if(previous!=null){
                        log("Experimental HAP 4301-only fallback: stored peer found; using Pair Verify")
                        shared=homeKit.verify(previous)
                    }else{
                        log("Experimental HAP 4301-only fallback: Bonjour pairing id missing; using Pair Setup")
                        val paired=homeKit.setup(metadata.publicKey,"3939".toByteArray(Charsets.US_ASCII))
                        val verified=homeKit.verify(paired)
                        store.experimental.saveFallback(identity,receiverAlias,paired)
                        shared=verified
                    }
                    log("Experimental HAP 4301-only fallback verified; receiver is a storage alias, not the HAP identifier")
                }else if(options.experiment){
                    val pairingId=requireNotNull(metadata.pairingId)
                    val boundIdentifier=requireNotNull(identifier)
                    val homeKit=HomeKit(c,identity,ExperimentalHapV11::srp)
                    shared=ExperimentalHapV11.authenticate(boundIdentifier,metadata.publicKey,
                        store.experimental.load(identity,bootstrap.receiver,pairingId),
                        setup={code->homeKit.setup(metadata.publicKey,code)},verify=homeKit::verify,
                        saveVerified={peer->events.requireCurrent();store.experimental.saveVerified(identity,bootstrap.receiver,pairingId,peer)})
                    log("Experimental HAP v11 verified; encrypted control/media active; AA/SAP root trust not established")
                }else{
                    val boundIdentifier=requireNotNull(identifier)
                    val recordKey=store.recordKey(identity,boundIdentifier)
                    val previous=store.records.lookup(recordKey)
                    val setupCode=if(previous.status==PairRecordStatus.ABSENT)setupInputProvider?.input(securityBinding) else null
                    val action=try{SecurityRouter.select(inputs.copy(record=previous.status,peerHintPresent=boundIdentifier.isNotEmpty(),
                        setupProviderBound=setupCode?.isNotEmpty()==true))}catch(t:Throwable){setupCode?.fill(0);throw t}
                    val transaction=java.util.UUID.randomUUID().toString()
                    resources.own(AutoCloseable{store.records.rollback(recordKey,transaction)})
                    val homeKit=HomeKit(c,identity)
                    val target=if(action==SecurityAction.PAIR_VERIFY){
                        previous.peer?:securityFailure(SecurityReason.PAIR_STORE_CORRUPT)
                    }else{
                        val code=setupCode?:securityFailure(SecurityReason.SETUP_INPUT_UNAVAILABLE,phase="pair-setup")
                        val paired=try{homeKit.setup(metadata.publicKey,code)}finally{code.fill(0)}
                        if(!paired.identifier.contentEquals(boundIdentifier))securityFailure(SecurityReason.PEER_BINDING_CONFLICT)
                        store.records.stage(recordKey,transaction,paired)
                        paired
                    }
                    if(!target.identifier.contentEquals(boundIdentifier)||
                        (metadata.publicKey!=null&&!java.security.MessageDigest.isEqual(metadata.publicKey,target.public)))
                        securityFailure(SecurityReason.PEER_BINDING_CONFLICT)
                    shared=homeKit.verify(target)
                }
                controlSiri.reset()
            }
            SecurityRoute.SAP->Unit // This route does not query paired records.
            SecurityRoute.CONTINUE_VERIFY,SecurityRoute.WAIT_START_PARAMETERS->securityFailure(SecurityReason.STALE_CONTEXT)
        }
        // v11 HAP uses its verified shared secret directly; SAP was an alternative,
        // not a second handshake after HAP. Formal/SAP-only paths still need material.
        if(!options.experiment||shared==null){
            SecurityRequirements.requireSapSignatureSchema()
            SecurityRequirements.requireSapTrust()
        }
        events.authenticated(securityBinding)
        onDisplayNegotiation()
        val initial=CarPlaySetupRequests.control(
            deviceId=options.phoneMac,macAddress=options.phoneMac,name=options.carPlayName,
            model=Build.MODEL,osVersion=Build.VERSION.RELEASE,
            sessionUuid=java.util.UUID.randomUUID().toString(),
            timingPort=timing.takeIf{it.isBound&&!it.isClosed}?.localPort,
            requestedFeatures=if(requestViewAreas)listOf("viewAreas") else null,
            encryption=mfi?.let{CarPlaySetupRequests.Encryption(16,it.wrapped,it.iv)})
        log("AirPlay identity osBuildVersion="+initial["osBuildVersion"]+" androidBuild="+Build.ID+
            " audioAAD=4-12; compatibility profile, actual device osName=Android osVersion="+Build.VERSION.RELEASE)
        log("Control SETUP profile=wireless-kind5 timingPort="+(initial["timingPort"]?:"absent")+
            " requestedFeatures="+(initial["features"]?:"absent")+" transportType=unmapped correlationProvider=unmapped"+
            "; no generic timingProtocol or screen-mirroring flag")
        // 连接 URL：固件在建立 HTTP 连接时生成一次（`0x24fdc93c0:47`，格式串 `"rtsp://%s/%llu"`），
        // 之后所有"不设自己 URL"的包都用它 —— 初始 SETUP（`'stup'`）、媒体 SETUP、RECORD（`'recr'`）、
        // TEARDOWN（`'tdwn'`）都是这一类。`/setup`、`/stream` 在固件里都不存在，是我们自己起的路径。
        val sessionPath=AirPlayConnectionUrl.create(address,java.security.SecureRandom().nextLong())
        connectionPath=sessionPath
        // 从这里交给异步读线程：加密流（若启用）已经替换完毕，之后所有响应都由它读掉，
        // 包括没人等的单向响应——不读会把对端的发送缓冲堆满，它就会卡在自己的 write 上。
        c.startReader()
        controlSocket.soTimeout=0
        // 建会话这几步值得等 60 s（固件 S-0121 的量级）；之后压回 10 s，流 SETUP 与命令不占这个预算。
        c.timeoutMs=controlReadTimeoutMs
        val setupSession=resources.own(AirPlaySetupSession(c,sessionPath,events::requireCurrent,log))
        setupLifecycle=setupSession
        val setup=try{setupSession.control(initial)}catch(t:RtspClient.StatusException){
            logSetupEncryptionRoute("initial",t.status);throw t
        }
        val info=try{setupSession.info()}finally{c.timeoutMs=10_000}
        ReceiverNightModeValue.read(info["nightMode"])?.let { nightMode(ReceiverNightModeSource.INFO,it) }
            ?:log("INFO receiver nightMode "+if(info.containsKey("nightMode"))"invalid" else "not reported")
        // 版本一律读值、不假设：规格里的 210.81 只是本车所带 SDK 的版本，别的车机会是别的值。
        val infoProtocol=info["protocolVersion"]?.toString()
        val infoSource=info["sourceVersion"]?.toString()
        log("INFO peer versions protocolVersion="+(infoProtocol?:"${"missing"}")+" sourceVersion="+(infoSource?:"${"missing"}")+
            "；Bonjour protovers="+(metadata.protocolVersion?:"${"missing"}")+" srcvers="+(metadata.sourceVersion?:"${"missing"}"))
        if(metadata.sourceVersion!=null&&infoSource!=null&&metadata.sourceVersion!=infoSource)
            log("Bonjour and /info sourceVersion differ; recorded separately, existing security route unchanged")
        // /info arrives after authentication. Version/generation labels below are
        // diagnostic only; they neither overwrite discovery nor reselect security.
        // The subsequent audio/display capability consumers still use this response.
        val infoCapabilities=AirPlayCapabilities((info["features"] as? Number)?.toLong()?.toULong())
        val infoGeneration=AirPlayGenerations.estimate(AirPlayGenerationEvidence(
            protocolVersion=infoProtocol,sourceVersion=infoSource,
            features=infoCapabilities,services=metadata.services))
        log("INFO features="+(infoCapabilities.features?.let{"0x"+it.toString(16)}?:"${"missing"}")+
            "${" names="}"+infoCapabilities.names().joinToString(",").ifEmpty{"${"none"}"})
        // 位 42 = SUPPORTS_SCREEN_MULTI_CODEC（catplay §6，B 级；与 GM 样本"NvdecHW 支持 H.264/HEVC"呼应）。
        // 车机置了它只说明"它可能接受 HEVC"：本实现仍发 H.264，因为 HEVC 的帧封装在 docs 里没有证据
        // （gap-closure §1 只还原了 H.264 的 avcc 与帧 opcode）。要换编码得先补上那一段。
        if(infoCapabilities.has(AirPlayFeature.SUPPORTS_SCREEN_MULTI_CODEC))
            log("receiver advertises multi-codec (features bit 42); this build still sends H.264/AVCC, HEVC framing is a gap in docs")
        if(infoGeneration!=generation)
            log("generation hints differ: Bonjour="+generation+" /info="+infoGeneration+
                "; diagnostic only, security route remains "+securityRoute)
        receiverAudio=AudioCapabilities.parse(info["audioFormats"],log)
        audioOwnership.receiverAdvertised(receiverAudio.any{it.streamType==100})
        receiverAudioLatencies=AudioLatencyCapabilities.parse(info["audioLatencies"],log)
        log("INFO PCM16 capture candidates="+AudioCapabilities.capture(receiverAudio).size+"; microphone transport not established")
        log("INFO "+DisplayCapabilities.summary(info["displays"]))
        // 车机没有给出可用显示不是"会话失败"，而是"这台车机在这一层能力更少"：视频流与 HID 设备
        // 视频与触摸无从建立；独立按键、控制会话与事件通道照旧 —— docs §9.8 的降级表
        // 把这条写成"无 displays 字段 ⇒ 不开视频，仅音频"。返回 null 让调用方按无屏会话继续。
        val display=runCatching{DisplayCapabilities.select(info["displays"],localFps,log)}.getOrElse{t->
            log("receiver /info offers no usable display ("+t.javaClass.simpleName+"："+(t.message?:"no detail")+"); this session sets up no video stream or touch device")
            null
        }
        onReceiverInfo(receiverInfoSummary(info,receiverAudio,display?.index))
        val uuid=display?.uuid
        val screenRequest=display?.let{CarPlaySetupRequests.screen(streamId,it.uuid)}
        var hidId:String?=null;var touch:HidTouch?=null
        var touchAmbiguous=false
        val hid=(info["hidDevices"] as? List<*>)?.filterIsInstance<Map<*,*>>().orEmpty()
        log("INFO HID entries="+hid.size)
        // 固件按 `/info.hidDevices` 全数组逐个建 HID client，没有条数上限；这里同样全量遍历，
        // 只在异常大时记一行，避免把"设备很多"当成错误。
        if(hid.size>64)log("HID device list is large ("+hid.size+"); processing all entries")
        for((hidIndex,item) in hid.withIndex()){
            val descriptor=item["hidDescriptor"] as? ByteArray
            if(descriptor==null){log("${"INFO HID #"}${hidIndex}${" no binary descriptor"}");continue}
            // 描述符只是布局元数据（不含报告内容或密钥）。调试构建把**每台**设备的都打出来：
            // 这样某台车机的触摸形态可以直接从日志里读，而不是只在解析失败时才看到第一台。
            if(false)descriptor.asList().chunked(64).forEachIndexed{chunk,bytes->
                log("HID #"+hidIndex+" descriptorHex["+chunk+"]="+bytes.joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')})
            }
            log("${"INFO HID #"}${hidIndex}${" descriptorBytes="}${descriptor.size}${" uuidPresent="}"+(item["uuid"] is String)+" displayMatch="+(item["displayUUID"]==uuid)+" displayReferencePresent="+(item["displayUUID"]!=null))
            val deviceUuid=item["uuid"] as? String
            // 描述符里出现的**每个** usage page 都解析一遍：厂商会把按键放在 0x0C / 0x07 之外的页
            // （例如 Telephony 0x0B 上的通话键）。这样不靠"猜页号"，也不因某页失败就丢整个设备。
            val registeredKeys=hidKeys.register(deviceUuid,descriptor)
            // 记录需要武装的设备；武装命令在事件通道建立后统一发（固件把 hidSetInputMode 发到控制连接）。
            if(deviceUuid!=null&&deviceUuid.isNotEmpty())hidArmUuids.add(deviceUuid)
            val keyPageCount=registeredKeys.size
            registeredKeys.forEach{device->log("HID key page registered prefix="+device.prefix)}
            if(keyPageCount==0){
                log("${"INFO HID #"}${hidIndex}${" descriptor has no parseable key page; its reports are still listed while learning (device="}"+deviceUuid+")")
            }
            if(display==null||touchAmbiguous)continue
            if(uuid!=null&&item["displayUUID"]!=null&&item["displayUUID"]!=uuid)continue
            val parsed=try{HidTouch.parse(descriptor)}catch(t:Exception){
                log("${"INFO HID #"}${hidIndex}${" touch unsupported: "}"+t.javaClass.simpleName+" "+(t.message?:"")+if(false)" origin="+t.stackTrace.firstOrNull() else "")
                // HID descriptors contain layout metadata, not report contents or session keys.
                if(descriptor.size<=512)descriptor.asList().chunked(96).forEachIndexed{chunk,bytes->
                    log("${"INFO HID #"}${hidIndex}${" descriptorHex["}${chunk}${"]="}"+bytes.joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')})
                }
                continue
            }
            if(touch!=null){touch=null;hidId=null;touchAmbiguous=true;log("Ambiguous touch devices disabled");continue}
            touch=parsed;hidId=deviceUuid
        }
        events.negotiated(securityBinding)
        if(display==null){
            openEventChannel(setup,c)
            setupRuntimeTunnel(setup.enabledFeatures)
            return null
        }
        val w=display.width;val h=display.height;val fps=display.fps
        val result=Screen(w,h,fps,uuid,hidId,touch);screen=result
        log("INFO screen "+w+"x"+h+" fps="+fps+" touch="+(touch!=null))
        openEventChannel(setup,c)
        // 24A446 creates the RCS during endpoint activation, after the initial
        // SETUP response and /info, not after media RECORD (0x251ae2228 and
        // 0x251ae7fc4 -> 0x251ae844c). Keep the event path available first.
        setupRuntimeTunnel(setup.enabledFeatures)
        // Independent re-check on a path that never touches PackageManager: parses the v3 block of
        // the installed archive instead, so hooking the certificate API does not cover this one.
        if(!true)error("No screen stream response")
        val stream=requireNotNull(screenRequest)
        // Log the same descriptor that is serialized below; do not keep a second
        // hand-written copy whose latency/presence can drift from the real request.
        fun valueType(v:Any?):String=when(v){
            null->"null"
            is Number->"number"
            is String->"string"
            is Map<*,*> -> "map"
            is List<*> -> "list"
            is ByteArray->"bytes["+v.size+"]"
            else->v.toString()
        }
        log("video SETUP keys="+stream.entries.joinToString(","){it.key+":"+valueType(it.value)})
        // 四条请求共用会话开始时生成的连接 URL（见 initial SETUP 处的说明）。
        val mediaPath=sessionPath
        val screenReply=try{setupSession.screen(stream)}
            catch(t:RtspClient.StatusException){logSetupEncryptionRoute("video",t.status);throw t}
        // 链路已可用于上行消息：打开 Now Playing 发布器，并把识别阶段暂存的 5000 订阅补上，
        // 否则车机的订阅在 Bootstrap 里被当未知命令丢弃，之后永远不会收到 5001。
        synchronized(subscriptionLock){
            val pending=NowPlayingUpdate.pendingSubscription
            NowPlayingUpdate.pendingSubscription=null
            if(!modes3B||!runtimeOwnsNowPlaying){
                nowPlayingPublisher.linkReady(true)
                pending?.let{
                    nowPlayingPublisher.command(NowPlayingUpdate.START,it)
                    log("Now Playing subscription replayed from bootstrap")
                }
            }
        }
        video=connectedSocket(address,screenReply.dataPort)
        // RECORD 没有正文（第 06 章）；发空 plist 会让对端把已配置的流当成无输入。
        // URL 用连接 URL（固件 0x24fda58ec：'recr' 包不设自己的 URL，落到连接 URL
        // `rtsp://<host>/<u64>`），与控制连接同一条会话，不能用 "/"。
        setupSession.start()
        // 屏幕流保活帧（第 07 章 §2.6.1）：固件在同一个生产者里发 128 字节明文头、`0x04 = 2`、
        // 无正文；它是屏幕数据口上的独立存活信号，不是视频流量的备份。周期未在固件中还原，取 1 s。
        // 单次写失败只记日志：保活失败不该把整个会话判死，拆除由对端决定。
        scope.launch{
            while(isActive){
                delay(1000)
                runCatching{keepAliveFrame()}.onFailure{if(isActive)log("video keepalive failed: "+it.javaClass.simpleName)}
            }
        }
        // 心跳：每秒一行，把"谁停了"直接摆出来。卡顿时一眼就能看出是视频不再出帧、
        // 某条音频不再出包，还是控制面还有请求挂着（ctrlPending>0）。
        scope.launch{
            var loggedAt=System.nanoTime()
            var readLoggedAt:Long?=null
            var signature=""
            var linkLostReported=false
            val linkHealth=LinkHealth()
            // 本次会话是否走过车机 Wi-Fi：一旦确认过就记住，网络消失后仍能按"三条齐"判定。
            var sessionOnWifi=false
            var wifiPresentSeen=true
            val presence=LinkPresence()
            while(isActive){
                delay(1000)
                val now=System.nanoTime()
                videoDiagnostics.poll()
                if(readLoggedAt?.let{now-it>=5_000_000_000L}!=false){
                    readLoggedAt=now
                    client?.let{log("Control read "+it.readDiagnostics(now))}
                }
                fun age(ns:Long)=if(ns==0L)"-" else ((now-ns)/1_000_000).toString()+"ms"
                // 链路断开判定：三条路并联，任一成立即结束会话并留下唯一一条原因。
                // 正常播放时入站控制报文至少每 2 s 一条（实测 ctrlRxAge 峰值 2.0 s），
                // 视频帧龄期峰值 37 ms，所以 20 s / 10 s 的阈值不会误判。
                if(!linkLostReported){
                    val ctrlMs=(client?.lastMessageNanos?:0L).takeIf{it!=0L}?.let{(now-it)/1_000_000}?:0L
                    val videoMs=if(lastVideoNanos==0L)0 else (now-lastVideoNanos)/1_000_000
                    val caps=runCatching{
                        context.getSystemService(android.net.ConnectivityManager::class.java)?.getNetworkCapabilities(network)
                    }.getOrNull()
                    if(caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)==true)sessionOnWifi=true
                    val wifiPresent=caps!=null
                    if(wifiPresent!=wifiPresentSeen){
                        wifiPresentSeen=wifiPresent
                        log(if(wifiPresent)"Car wifi back" else "Car wifi gone; bound network no longer has capabilities")
                    }
                    // 三条链路同时正常过，离车判定才有意义；蓝牙被主动交接时不参与。
                    presence.observe(
                        wifi=wifiPresent,
                        bluetooth=handsetLink()||!options.keepVehicleBluetooth,
                        carplay=videoFrames>0L&&client?.readerRunning!=false&&ctrlMs<=LinkHealth.CONTROL_SILENT_MS)
                    // 功能可关闭：关掉之后这条链路健康判定完全不参与，回到原有行为。
                    val reason=if(options.leaveVehicleDisconnect)linkHealth.judge(client?.readerRunning,handsetLink(),
                        options.keepVehicleBluetooth,ctrlMs,videoMs,videoFrames,
                        wifiPresent=wifiPresent,wifiExpected=sessionOnWifi,healthy=presence.allHealthy) else null
                    if(reason!=null){
                        linkLostReported=true
                        // 车机本体消失（蓝牙没了）是终态：不再自动重连，界面显示已断开；
                        // 只有"还连着但没动静"才走可重试的 STREAM_EOF。
                        val gone=reason.startsWith("vehicle gone")
                        log("Link lost: $reason; closing session"+if(gone)"; vehicle gone, not retrying" else "")
                        failure(TransportException(if(gone)TransportErrorCategory.VEHICLE_GONE else TransportErrorCategory.STREAM_EOF,"link lost: $reason"))
                    }
                }
                val pending=client?.pendingCount?:0
                val audio=audioTransports.entries.sortedBy{it.key}.joinToString(","){ (cat,t)->
                    "c"+cat+"="+t.packetsSent+"/"+age(t.lastPacketNanos)
                }
                // 只看计数（不看时延）：任一计数前进就每秒记，全都停住则降到每 5 s——
                // 这样"停了"既有最后一条活跃记录，也不会把 2000 行历史刷没。
                val next=videoFrames.toString()+"/"+pending+"/"+
                    audioTransports.entries.sortedBy{it.key}.joinToString(","){ it.key.toString()+":"+it.value.packetsSent }
                if(next!=signature||now-loggedAt>=5_000_000_000L){
                    signature=next;loggedAt=now
                    val control=client
                    log("hb video="+videoFrames+"/"+age(lastVideoNanos)+" ctrlPending="+pending+
                        " ctrlReader="+(control?.readerRunning?:false)+
                        " ctrlRxAge="+age(control?.lastMessageNanos?:0L)+
                        " ctrlResponseAge="+age(control?.lastResponseNanos?:0L)+
                        " ctrlTxAge="+age(control?.lastWriteNanos?:0L)+
                        " ctrlOneWayUnanswered="+(control?.oneWayPendingCount?:0)+" audio["+audio+"]")
                }
            }
        }
        return result
    }
    /** 控制会话的事件通道、初版资源模式上报与 feedback 心跳 —— **与有没有屏幕无关**：无屏会话同样要有
     *  地方应答车机的 setNightMode / requestUI / iAPSendMessage，否则车机面对的是一个不说话的端点。
     *  两种结局（有屏 / 无屏）都调用它。 */
    private fun openEventChannel(setup:AirPlaySetupSession.ControlReply,c:RtspClient){
        val eventPort=setup.eventPort
        if(eventPort!=null){
            val events=connectedSocket(address,eventPort);events.soTimeout=0
            var ei:InputStream=events.getInputStream();var eo:OutputStream=events.getOutputStream()
            shared?.let{
                ei=RecordInput(ei,Crypto.hkdf(it,"Events-Salt","Events-Write-Encryption-Key"))
                eo=RecordOutput(eo,Crypto.hkdf(it,"Events-Salt","Events-Read-Encryption-Key"))
            }
            scope.launch {
                try{while(isActive){val r=RtspWire.read(ei);require(r.status==0){"${"Unexpected response on event connection status="}${r.status}"};val (status,b)=event(r,eventSiri);if(!r.headers.containsKey("cseq"))log("Event notification omitted CSeq; replying without synthetic sequence");RtspClient.reply(eo,r,status,b,allowMissingCSeq=true);eventReplied(r,status,b)}}
                catch(t:Exception){if(isActive)channelFailure("event-reader",t)}
            }
        }else log("SETUP supplied no event channel; control request handler remains active")
        // 低功耗保活（第 13 章 §2.4b）：SETUP 响应带 keepAlivePort 时，另建一条 UDP 流，
        // 按 10 s 发 4 字节包 [type=0x00][len=0x04][2 字节未约束]。
        // 固件：端口读取 _apsession_ensureControlStreamSetup 0x251b5cfe0:66-77；
        //       周期 ___lowPowerKeepAliveController_Resume_block_invoke 0x24fe36730（10s/leeway 1s）；
        //       包布局 _APTPackageLowPowerKeepAliveCreateWithBBuf 0x24fdca3e8 + 0x24fdca744。
        val keepAlivePort=setup.keepAlivePort
        if(keepAlivePort!=null){
            log("low-power keepalive port="+keepAlivePort+" interval=10s")
            scope.launch{
                val socket=try{java.net.DatagramSocket()}catch(t:Exception){channelFailure("keepalive-socket",t);return@launch}
                resources.own(AutoCloseable{socket.close()})
                try{
                    while(isActive){
                        // 类型 0x00、总长 0x04；后两字节固件不校验，置 0。
                        runCatching{socket.send(java.net.DatagramPacket(byteArrayOf(0,4,0,0),4,address,keepAlivePort))}
                            .onFailure{if(isActive)log("low-power keepalive send failed: "+it.javaClass.simpleName)}
                        delay(10_000)
                    }
                }catch(t:Exception){if(isActive)channelFailure("keepalive",t)}
            }
        }else{
            log("low-power keepalive absent (SETUP response has no keepAlivePort)")
        }
        resources.own(phoneMonitor).start()
        sendModes(c,synchronized(commandLock){modes()})
        scope.launch {
            try {
                for(signal in phoneSignals) {
                    synchronized(modesWireLock){
                        val change=synchronized(commandLock){
                            if(!stopping && phonePublication.needsUpdate(screenModes.phoneCallEntity))modes() else null
                        }
                        if(change!=null)try {
                            sendModes(c,change)
                        } catch (_:RtspClient.StatusException) {
                            // The call observation is retained in subsequent snapshots.
                        }
                    }
                }
            } catch(t:Exception){if(isActive)channelFailure("phone-call-modes",t)}
        }
        // HID 武装（第 10 章 §2.6）：固件把 `hidSetInputMode` 发到**传输控制流**，字段是
        // `{uuid, hidInputMode}`；没有武装过的触摸设备，报告可能根本不来。这里逐设备发一次。
        val armTargets=hidArmUuids.distinct()
        var armed=0
        var unsupported=false
        for(uuid in armTargets){
            if(unsupported)break
            val body=mapOf("type" to "hidSetInputMode","params" to mapOf("uuid" to uuid,"hidInputMode" to 0))
            val response=runCatching{c.request("POST","/command",Plist.encode(body))}.getOrElse{
                log("hidSetInputMode transport failure for "+uuid+": "+it.javaClass.simpleName);null
            }?:continue
            when{
                // 501 = 接收端没有实现该命令（例如 RustCarPlay）。不是错误：HID 报告是否可用
                // 取决于对端广告的描述符，不取决于这次“武装”。
                response.status==501->{
                    unsupported=true
                    log("receiver does not implement hidSetInputMode (501); HID reports rely on advertised descriptors")
                }
                response.status in 200..299->armed++
                else->log("hidSetInputMode rejected status="+response.status+" uuid="+uuid)
            }
        }
        if(armed>0)log("HID input mode armed for "+armed+" device(s)")
        // Standard keepalive waits for a reply; low-power UDP above is independent.
        // A control deadline invalidates/aborts the old client before session cleanup,
        // so teardown cannot spend another timeout writing to an already dead socket.
        if(navigationFeedback!=null)scope.launch{try{
            for(signal in navigationSignals){
                val active=navigationFeedback?.invoke()?:continue
                val change=synchronized(commandLock){
                    if(screenModes.navigationActive==active)null else{
                        screenModes.navigationActive=active
                        modes()
                    }
                }
                if(change!=null){
                    try {sendModes(c,change)} catch(e:RtspClient.StatusException){log("Navigation modesChanged rejected: ${e.status}")}
                }
            }
        }catch(t:Exception){if(isActive)channelFailure("navigation",t)}}
        scope.launch{try{
            CarPlayControlRequests.keepAlive(c){body->
                musicFeedback.get()?.observe(body)?.let(log)
                phoneMonitor.refresh()
                synchronized(modesWireLock){
                    if(phonePublication.receiverResponding())phoneSignals.trySend(Unit)
                }
                navigationChanged() // Recheck the live preference and unaccepted updates.
            }
        }catch(t:Exception){if(isActive)channelFailure("feedback",t)}}
    }
    private fun modes()=mapOf("type" to "modesChanged","params" to screenModes.params())
    private fun sendModes(control:RtspClient,notification:Map<String,Any?>):Map<String,Any?> = synchronized(modesWireLock){
        val (entity,body)=synchronized(commandLock){screenModes.phoneCallEntity to screenModes.currentCallIn(notification)}
        val changed=phonePublication.needsUpdate(entity)
        val reply=control.request("POST","/command",Plist.encode(body))
        val result=if(reply.body.isEmpty()||reply.status !in 200..299)emptyMap() else Plist.dictionary(reply.body)
        val rejected="status" in result && result["status"]!=0L
        phonePublication.responded(entity,reply.status in 200..299 && !rejected,
            reply.status in setOf(500,502,503,504) || rejected)
        if(changed || reply.status !in 200..299 || rejected)
            log("PhoneCall modesChanged entity=$entity rtsp=${reply.status} status=${result["status"]?:"absent"}")
        if(reply.status !in 200..299)throw RtspClient.StatusException(reply.status,"POST","/command")
        result
    }
    /** Compact view of an unsupported command: binary payloads are described, never printed. */
    private fun summarize(values:Map<*,*>):String=values.entries.sortedBy{it.key.toString()}
        .joinToString(",",prefix="{",postfix="}"){
            val value=it.value
            it.key.toString()+"="+when(value){
                is ByteArray->"bytes["+value.size+"]"
                is Map<*,*>->summarize(value)
                is List<*>->"list["+value.size+"]"
                else->value.toString().take(64)
            }
        }
    /** Hex preview of a report, for the observation lines: enough to recognise a device's format later. */
    private fun hex(data:ByteArray,limit:Int)=data.take(limit).joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    private fun eventReplied(request:RtspMessage,status:Int,body:ByteArray){
        val restore=uiRestoreReplies.remove(request)
        val returnedEpoch=audioReturnReplies.remove(request)
        if(status!=200)return
        val notification=restore?:modesNotificationAfterReply(request,status,body)?:return
        if(modeOutput.trySend(ModeNotice(notification,returnedEpoch)).isFailure)throw IOException("Modes notification queue unavailable")
    }
    private fun event(r:RtspMessage,replays:SiriRequests=controlSiri):Pair<Int,ByteArray> =
        events.dispatch{authenticatedEvent(r,replays)}
    private fun authenticatedEvent(r:RtspMessage,replays:SiriRequests):Pair<Int,ByteArray>{
        val path=r.first.split(' ').getOrNull(1)
        if(path=="/feedback")return 200 to byteArrayOf()
        if(path!="/command")return 400 to byteArrayOf()
        log("RTSP event method="+r.first.substringBefore(" ")+" command="+(path=="/command")+" cseqPresent="+r.headers.containsKey("cseq")+" bodyBytes="+r.body.size)
        // Business dispatch is open only after verification and capability registration. A rejected command
        // body is not a broken transport and must receive a reply on this connection.
        return CommandBoundary.handle(r.body,{log(it)}){decoded->
            if(decoded["type"]=="requestSiri"){
                val params=decoded["params"] as? Map<*,*>
                val raw=params?.get("siriAction")
                val result=replays.handle(r)
                log("RTSP Siri action="+raw+" valueType="+(raw?.javaClass?.simpleName?:"null")+
                    " topLevelAction="+decoded["siriAction"]+" triggerTimestamp="+params?.get("siriTriggerTimestamp")+
                    " cseq="+r.headers["cseq"]+" eventConnection="+(replays===eventSiri)+" status="+result.first)
                result
            } else command(decoded,r)
        }
    }
    private fun command(p:Map<String,Any?>,request:RtspMessage):Pair<Int,ByteArray> {
        // Every event the car sends leaves one observable line: for a message that is not mapped yet the
        // payload is the only evidence a later mapping can be built on, whether or not a branch below
        // handles its type.
        log("OBSERVE rtsp command type="+(p["type"] as? String)+" payload="+summarize(p))
        return synchronized(commandLock){when(p["type"]){
            "changeModes"->{
                val params=p["params"] as? Map<*,*>?:return 400 to byteArrayOf()
                val proposed=screenModes.propose(params)
                val entries=params["resources"] as? List<*>
                val main=entries?.filterIsInstance<Map<*,*>>()?.firstOrNull{(it["resourceID"] as? Number)?.toDouble()==2.0}
                if(main!=null){
                    fun number(key:String)=main[key] as? Number
                    log("MainAudio receiver request transfer=${number("transferType")} priority=${number("transferPriority")}"+
                        " take=${number("takeConstraint")} borrow=${number("borrowConstraint")} resources=${entries.size}"+
                        " loanFields=${listOf("borrowID","unborrowID","unborrowConstraint").associateWith{main[it]?.toString()?.take(40)}}"+
                        " appStates="+(params["appStates"] as? List<*>)?.filterIsInstance<Map<*,*>>()?.map{
                            it.filterKeys{key->key in listOf("appStateID","state","speechMode")}.mapValues{(_,v)->v.takeIf{it is Boolean || it is Number}}
                        }+
                        " applicable=${proposed!=null}")
                }
                if(proposed==null){
                    log("changeModes declined: unsupported resource request; ownership unchanged, no modesChanged")
                    return 200 to Plist.encode(mapOf("status" to 1))
                }
                val resource=screenModes.requestedResource(params)
                if(resource==1&&screenOwnership?.invoke(proposed.owner==1)!=true)return 200 to Plist.encode(mapOf("status" to 1))
                screenModes.commit(proposed)
                if((params["appStates"] as? List<*>)?.isNotEmpty()==true)
                    log("PhoneCall receiver active=${proposed.accessoryCall} entity=${screenModes.phoneCallEntity}")
                val changedAudio=resource==2
                if(changedAudio){
                    audioOwnership.receiverDeclaredModes(proposed)
                    if(proposed.audioOwner==2)receiverMainAudio?.invoke(true)
                    else audioReturnReplies[request]=audioOwnership.streamEpoch()
                }
                log("Resource modes applied resource=$resource screenOwner=${proposed.owner} audioOwner=${proposed.audioOwner}"+
                    " permanentAudio=${proposed.audioPermanent} borrowed=${proposed.audioBorrowed} take=${proposed.audioTerms.take}; receiver acceptance pending")
                200 to Plist.encode(mapOf("status" to 0,"params" to screenModes.params()))
            }
            "forceKeyFrame"->{
                val requested=(p["params"] as? Map<*,*>)?.get("uuid")
                // 固件：未知非空 uuid 不回退、返回成功但不重启（ch10 §2.9）。
                if(requested!=null&&(requested !is String||requested!=screen?.uuid))
                    log("forceKeyFrame for unknown display uuid; acknowledged without restart")
                else requestKeyFrame?.invoke()
                200 to byteArrayOf()
            }
            "iAPSendMessage"->{
                val params=p["params"] as? Map<*,*>?:return 400 to byteArrayOf()
                val data=params["data"] as? ByteArray?:return 400 to byteArrayOf()
                // 200 acknowledges queue acceptance, not completed business handoff.
                val accepted=options.experiment&&runtime.accept(data)
                if(iapEventSeen.getAndIncrement()<5)
                    log("iAP event rx len="+data.size+" accepted="+accepted+" tunnel="+(tunnel!=null))
                (if(accepted)200 else 400) to byteArrayOf()
            }
            "hidSendReport"->{
                val s=screen
                val data=p["hidReport"] as? ByteArray
                val reportUuid=p["uuid"] as? String
                // 通道确认：本会话第一条 HID 报告先留一行（不管认不认识、有没有屏）。
                // 没有这一行，就是"报告根本没进来"——这是分辨"车机没发"与"我们没认"的分界线。
                if(hidReportsSeen.getAndIncrement()==0L)
                    log("OBSERVE hid report first uuid="+reportUuid+" len="+(data?.size?:-1))
                // 每条报告都留原始字节：此前只打首条，所以"车机到底发了哪些索引值"无从判断。
                // 车机侧的发送端只声明了 Shuffle/Repeat（固件 sendCarPlayMusicCmd 仅引用
                // kHIDMediaButtonIndexShuffle / kHIDMediaButtonIndexRepeat），
                // 实测字节才能确认"上一曲/下一曲"是否真的走 HID，以及它用哪个索引。
                log("OBSERVE hid report uuid="+reportUuid+" len="+(data?.size?:-1)+
                    " hex="+(data?.let{hex(it,32)}?:"-"))
                // Report validation is independent of display availability.
                if(data==null){
                    logOnce("hid:bad-report:"+reportUuid,"OBSERVE hid report not-bytes uuid="+reportUuid)
                    return 400 to byteArrayOf()
                }
                val result=hidKeys.report(reportUuid,data,
                    s?.takeIf{it.touchId==reportUuid}?.touch,s?.width?:1,s?.height?:1,input,carPlayKey)
                if(result.recognized){
                    log("OBSERVE HID dispatch uuid="+reportUuid+" touch="+result.touchMatched+" keys="+
                        result.decoded.joinToString("|"){(prefix,usages)->prefix+":"+usages.sorted().joinToString(","){it.toString(16)}}+
                        " forwarded="+result.accepted+" decoderMisses="+result.decodeFailures)
                    // The report is supported and decoded. Local consumer availability is a
                    // separate delivery result, not an unsupported wire command.
                    return 200 to byteArrayOf()
                }
                // An unrecognised device or report is logged with its bytes: the car decides what it
                // sends, so this line is the only evidence of it before someone presses that key.
                // 同时把它记进监听列表，学习模式里能看到"哪个设备在发"（方向键可能就在这里）。
                // 首见才记：未知设备的报告可能很频繁。
                val unknownKey="hid:unknown:"+reportUuid+"|"+data.size+"|"+(data.lastOrNull()?.toInt()?.and(255)?:0)
                logOnce(unknownKey,"OBSERVE hid unknown uuid="+reportUuid+" bytes="+data.size+" hex="+hex(data,48))
                // 但仍要按"内容"再放行一次：首见去重会把同一设备后续**不同**的报告吞掉，
                // 而"按键不来"恰恰要看的就是那一串变化（例如 03→00→04→00）。
                if(hidUnknownObserved.add(unknownKey))
                    log("OBSERVE hid unknown repeat uuid="+reportUuid+" hex="+hex(data,48))
                BridgeStore.recordCarPlayKey(CarPlayEvents.unknownHid(reportUuid))
                return 400 to byteArrayOf()
            }
            // Car -> phone requests observed in the receiver-side reference material. The fields are
            // confirmed there; what they map to locally is decided by the caller, so a request that
            // nobody acts on is answered 501 rather than silently accepted.
            "requestUI"->{
                val nested=p["params"] as? Map<*,*>
                if(modes3B&&(p["params"]==null||nested!=null&&(nested["url"]==null||nested["url"]==""))){
                    val next=screenModes.restoredScreen()
                    if(screenOwnership?.invoke(next.owner==1)!=true)return 200 to Plist.encode(mapOf("status" to 1))
                    screenModes.commit(next)
                    if(next.owner==1)requestKeyFrame?.invoke()
                    uiRestoreReplies[request]=modes()
                    return 200 to Plist.encode(mapOf("status" to 0))
                }
                val url=(nested?.get("url") as? String)?.takeIf{it.isNotBlank()}
                    ?:(nested?.get("urls") as? List<*>)?.filterIsInstance<String>()?.firstOrNull()
                    ?:(p["url"] as? String)?.takeIf{it.isNotBlank()}
                // 固件：params/url 可缺，无 URL 仍通知并成功（ch10 §2.5）。
                if(url==null){
                    log("RTSP requestUI without url; acknowledged without action")
                    return 200 to byteArrayOf()
                }
                log("${"RTSP requestUI url="}${url}")
                (if(uiRequest(url))200 else 400) to byteArrayOf()
            }
            "setNightMode"->{
                val mode=ReceiverNightModeValue.command(p)?:return 400 to byteArrayOf()
                nightMode(ReceiverNightModeSource.COMMAND,mode)
                200 to byteArrayOf()
            }
            "deviceOfferFocus"->{
                val nested=p["params"] as? Map<*,*>
                fun field(key:String)=(p[key] as? Number)?.toInt()?:(nested?.get(key) as? Number)?.toInt()?:0
                log("RTSP deviceOfferFocus origin=("+field("originXPixels")+","+field("originYPixels")+
                    ") size="+field("widthPixels")+"x"+field("heightPixels"))
                focusOffer()
                200 to byteArrayOf()
            }
            // The voice request carries the action and its trigger time; what the action's values mean
            // is decided by the caller, so an unreadable one is answered 501 rather than guessed at.
            // An event nobody handles is logged with its payload: the field names and shapes the car
            // actually sends are what a later mapping has to be built on.
            else->{log("Unsupported event "+(p["type"] as? String)+" payload="+summarize(p));400 to byteArrayOf()}
        }
    }
    }
    suspend fun createMediaAudio(format:PcmFormat):NegotiatedAudioTransport=createAudio(1,format)
    fun bootstrapAudioPlan():List<CarPlayAudioPlan.Selection> =
        CarPlayAudioPlan.bootstrapPlayback(receiverAudio,PcmFormat(48000,2),playbackCodec,playbackSampleRate,musicChannel){format->
            runCatching{AudioCodecSupport.encoders(format).isNotEmpty()}.getOrDefault(false)
        }.also{plan->
            if(musicChannel!=null && plan.none{it.route.category==1}){
                val reason=musicChannel.unavailableMessage()
                log(reason);warn(reason)
            }
        }
    private fun CarPlayAudioPlan.MusicChannel.unavailableMessage()="音乐渠道 $label 无双方支持的输出格式；本次未建立音乐流。"
    /** Who owns main audio right now, for status and logs. */
    fun mainAudioOwner()=audioOwnership.state()
    /** 会话是否具备车机麦克风能力（/info 里 type100 的输入掩码），与“流是否已建立”无关。
     *  CarWith 询问“车机麦克风可用吗”时回答的是能力；流仍按需在语音开始时建立。 */
    fun microphoneInputAvailable():Boolean =
        receiverAudio.any{entry->entry.streamType==100&&entry.inputMask!=null&&entry.inputMask!=0L}
    private fun supportsSpeechCapture(format:CarPlayAudioPlan.Format):Boolean {
        if(modes3B && receiverAudio.none{it.streamType==100 && it.audioType=="speechRecognition" &&
                (it.inputMask?:0L) and (it.outputMask?:0L) and format.bit != 0L})return false
        return format.codec==CarPlayAudioPlan.Codec.PCM16 ||
            runCatching{AudioCodecSupport.decoders(format).isNotEmpty()}.getOrDefault(false)
    }
    fun canStartDuplexSpeech():Boolean = shared!=null && !stopping &&
        CarPlayAudioPlan.selectPlayback(receiverAudio,3,PcmFormat(24000,1),requireDuplex=true,
            supportsCapture=::supportsSpeechCapture,preferredCodec=playbackCodec,preferredRate=playbackSampleRate){
            runCatching{AudioCodecSupport.encoders(it).isNotEmpty()}.getOrDefault(false)
        }!=null
    /** Cache real metadata until this Link subscribes. False means no selected update was sent. */
    fun nowPlaying(track:NowPlayingUpdate.Track,replaceMedia:Boolean=false,trace:MusicFrameTrace=MusicFrameTrace.untagged):Boolean =
        nowPlayingPublisher.update(track,replaceMedia,trace)
    private fun runtimeArtworkSubscription(wanted:Boolean)=runtime.artworkSubscription(wanted)
    fun nowPlayingArtwork(bytes:ByteArray?){if(modes3B&&!stopping)runtime.artwork(bytes)}
    fun nowPlayingItem(track:NowPlayingUpdate.Track,bytes:ByteArray?,trace:MusicFrameTrace){
        if(modes3B&&!stopping)runtime.musicItem(track,bytes,trace)
        else log("MusicTrace ${trace.label()} skipped=session-inactive")
    }
    /** Firmware message 5201. The caller must have an active 5200 subscription. */
    val navigationSubscription get()=runtime.navigation
    fun navigationRouteUpdate(sub:NavigationGuidance.Start,values:List<Pair<Int,ByteArray>>):Boolean =
        runtime.sendNavigation(sub,0x5201,NavigationGuidance.routeGuidanceUpdate(values))
    fun navigationManeuverUpdate(sub:NavigationGuidance.Start,values:List<Pair<Int,ByteArray>>):Boolean =
        runtime.sendNavigation(sub,0x5202,NavigationGuidance.maneuverUpdate(values))
    fun navigationLaneUpdate(values:List<Pair<Int,ByteArray>>):Boolean =
        navigationSubscription?.let{runtime.sendNavigation(it,0x5204,NavigationGuidance.laneGuidance(values))}==true
    /** Prefer implemented wireless codec from the announcement; PCM is an explicit compatibility fallback. */
    suspend fun createAudio(category:Int,source:PcmFormat,onMicrophone:(suspend (ByteArray,PcmFormat)->Boolean)?=null,
        stillWanted:()->Boolean={true},postCallLoan:Boolean=false):CarPlayAudioStream = withContext(Dispatchers.IO){
        val began=System.nanoTime()
        log("Audio setup gate category=$category phase=wait monoNs=$began")
        audioSetupLock.lock()
        try{
            log("Audio setup gate category=$category phase=entered waitMs="+(System.nanoTime()-began)/1_000_000)
            check(stillWanted()){"Host already withdrew audio demand"}
            createAudioLocked(category,source,onMicrophone,stillWanted,postCallLoan)
        }finally{audioSetupLock.unlock()}
    }
    private suspend fun createAudioLocked(category:Int,source:PcmFormat,onMicrophone:(suspend (ByteArray,PcmFormat)->Boolean)?,
        stillWanted:()->Boolean,postCallLoan:Boolean=false):CarPlayAudioStream {
        check(!stopping){"Audio session stopping"}
        val wantsInput=category==3&&onMicrophone!=null
        val selected=CarPlayAudioPlan.selectPlayback(receiverAudio,category,source,
            requireDuplex=wantsInput,supportsCapture=::supportsSpeechCapture,
            excludedRoutes=if(category!=2)emptySet() else if(modes3B)setOf(CarPlayAudioPlan.alert) else rejectedPromptRoutes,
            preferredCodec=playbackCodec,preferredRate=playbackSampleRate,musicChannel=musicChannel){format->
            val encoders=runCatching{AudioCodecSupport.encoders(format)}.getOrDefault(emptyList())
            log("Audio category="+category+" local "+format.codec+"/"+format.rate+"/"+format.channels+" encoders="+encoders.joinToString())
            encoders.isNotEmpty()
        }?:throw UnsupportedOperationException(if(category==1 && musicChannel!=null)musicChannel.unavailableMessage()
            else "No implemented local/receiver audio intersection for category="+category)
        val route=selected.route
        val candidate=selected.format
        log("Audio category="+category+" selected type="+route.type+"/"+route.purpose+" codec="+candidate.codec+"/"+candidate.rate+"/"+candidate.channels+
            " preferredRate="+(playbackSampleRate?.toString()?:"auto"))
        if(category==1 && musicChannel!=null){
            log("Audio category=1 requested=${musicChannel.label} selected=${route.type}/${route.purpose}")
        }else if(category==1){
            // 抓包诊断：媒体优先 102/media；102 无格式或本机无编码器时回退 100/media。
            // 有的车机按 type 而不是 audioType 分类，回退到 100 时会把音乐显示成语音。
            val advertised102=CarPlayAudioPlan.playbackCandidates(receiverAudio,CarPlayAudioPlan.media,source)
            val encodable102=advertised102.count{format->
                runCatching{AudioCodecSupport.encoders(format).isNotEmpty()}.getOrDefault(false)}
            log("Audio category=1 route check: type102 advertised="+advertised102.size+" encodable="+encodable102+
                " selected="+route.type+"/"+route.purpose+
                (if(route.type==100)" (media fell back to type100; receiver may classify by type)" else ""))
        }
        val secret=shared?:throw UnsupportedOperationException("Audio RTP profile requires HomeKit; MFiSAP audio is not established")
        val control=client?:error("No control session")
        val format=candidate.decodedPcm
        val duplex=wantsInput&&CarPlayAudioPlan.duplexSupported(receiverAudio,route,candidate)
        val id=Crypto.random.nextLong().and(Long.MAX_VALUE).coerceAtLeast(1)
        val streamKey=audioKey(route.type,route.purpose)
        val udp=DatagramSocket(null)
        val rtcp=try{DatagramSocket(null)}catch(t:Throwable){udp.close();throw t}
        val lease=try{audioStreams.reserve(route.type,route.purpose,id)}catch(t:Throwable){udp.close();rtcp.close();throw t}
        var setupAttempted=false
        var microphone:CarPlayMicReceiver?=null
        val owned=java.util.concurrent.atomic.AtomicBoolean(false)
        val streamEpoch=audioOwnership.streamEpoch()
        val released=java.util.concurrent.atomic.AtomicBoolean(false)
        val hostMediaStopped=java.util.concurrent.atomic.AtomicBoolean(false)
        val transportRef=java.util.concurrent.atomic.AtomicReference<NegotiatedAudioTransport?>()
        val receiverFeedback=if(route==CarPlayAudioPlan.media)MusicReceiverFeedback(id) else null
        suspend fun finishClose(needsTeardown:Boolean,hostStop:Boolean=false){
            if(receiverFeedback!=null)musicFeedback.compareAndSet(receiverFeedback,null)
            // A cancelled SETUP must still return its main-audio reservation and finish
            // the closing barrier. RTSP retains its own bounded response timeout.
            withContext(NonCancellable){
            var closeError:Throwable?=null
            try{
                // Serialize ownership bookkeeping, but never hold this lock while waiting for TEARDOWN.
                if(category==1||category==3){
                    audioOwnershipLock.lock()
                    try{
                        if(owned.compareAndSet(true,false)&&mainAudioUsers.decrementAndGet()==0&&!stopping)
                            audioOwnership.lastStreamClosed(hostMediaStopped=hostStop,epoch=streamEpoch)
                    }finally{audioOwnershipLock.unlock()}
                }
            }catch(t:Throwable){closeError=t}
            try{
                if(needsTeardown&&!stopping){
                    val reply=control.plist("TEARDOWN",connectionPath?:"/",mapOf("streams" to listOf(AudioTeardownDescriptor.forType(route.type))))
                    check("status" !in reply || (reply["status"] as? Number)?.toLong()==0L){
                        "Audio TEARDOWN refused category=$category status=${reply["status"]}"
                    }
                    log("Audio TEARDOWN accepted category=$category type=${route.type}/${route.purpose}")
                }
            }catch(t:Throwable){if(closeError==null)closeError=t else closeError.addSuppressed(t)}
            finally{
                transportRef.get()?.let{audioTransports.remove(category,it)}
                if(closeError==null)audioStreamIds.remove(streamKey)
                audioStreams.completeClose(lease,closeError)
            }
            closeError?.let{log("Audio category="+category+" release not confirmed: "+it.javaClass.simpleName+"; same-type replacement suppressed")}
            }
        }
        try{
            // Count a main-audio reservation before SETUP, not only after its first PCM packet.
            // Otherwise an older stream can release ownership while this one is still starting.
            if(category==1||category==3){
                val ownershipBegan=System.nanoTime()
                log("Audio ownership category=$category phase=wait monoNs=$ownershipBegan")
                audioOwnershipLock.lock()
                try{
                    log("Audio ownership category=$category phase=entered waitMs="+(System.nanoTime()-ownershipBegan)/1_000_000)
                    check(stillWanted()){"Host already withdrew audio demand"}
                    audioOwnership.takeOwn(postCallLoan=modes3B && category==1 && postCallLoan)
                    mainAudioUsers.incrementAndGet();owned.set(true)
                    log("Audio ownership category=$category phase=reserved users="+mainAudioUsers.get())
                }
                finally{audioOwnershipLock.unlock()}
            }
            Bootstrap.bind(network,udp,options.bindNetwork,::pinningRefused);Bootstrap.bind(network,rtcp,options.bindNetwork,::pinningRefused)
            val localAddress=requireNotNull(localMediaAddress)
            udp.bind(InetSocketAddress(localAddress,0));rtcp.bind(InetSocketAddress(localAddress,0))
            val retransmit=AudioRtpRetransmit(rtcp,address,log)
            val key=Crypto.hkdf(secret,"DataStream-Salt$id","DataStream-Output-Encryption-Key")
            // Prepare the real input socket/decoder before advertising input=true.
            if(duplex){
                microphone=CarPlayMicReceiver.create(udp,address,0,
                    key=Crypto.hkdf(secret,"DataStream-Salt$id","DataStream-Input-Encryption-Key"),
                    alternateKey=key,format=candidate,controlPort=null,
                    output=requireNotNull(onMicrophone),log=log)
                check(requireNotNull(microphone).ready){"Microphone receiver stopped before SETUP"}
            }
            // Offer the implemented route capability, without a diagnostic override.
            // Writers receive only the validated result, never a second local override.
            val offeredRed=AudioRedundancyPolicy.offerFor(route)
            val description=AudioSetupDescription.playback(route,candidate,id,rtcp.localPort,
                inputPort=udp.localPort.takeIf{duplex},offerRedundancy=offeredRed,musicChannel=musicChannel)
            log("Audio latency category="+category+" requestedMs="+description["audioLatencyMs"]+
                " receiver="+AudioLatencyCapabilities.summary(receiverAudioLatencies,route.type,route.purpose)+
                "; declared values, not measured speaker delay")
            log("Audio SETUP fields category="+category+" spf="+(description["spf"]?:"absent")+
                " controlPort="+(description["controlPort"]?:"absent")+
                " input="+(description["input"]?:"absent")+" dataPort="+(description["dataPort"]?:"none")+
                " offeredRED="+offeredRed)
            // 音频流与屏幕流同一条连接 URL（固件：'stup' 不设自己的 URL，回落到连接 URL）。
            check(stillWanted()){"Host already withdrew audio demand"}
            if((category==1||category==3)&&!audioOwnership.allowsMainSend(streamEpoch))throw MainAudioOwnership.ReceiverHeld()
            setupAttempted=true
            log("CarPlay audio SETUP category=$category type=${route.type}/${route.purpose} codec=${candidate.codec} ${format.rate}/${format.channels}; requesting")
            val response=control.plist("SETUP",connectionPath?:"/",mapOf("streams" to listOf(description)))
            check(!stopping){"Audio session stopping"}
            val stream=(response["streams"] as? List<*>)?.filterIsInstance<Map<*,*>>()?.singleOrNull{(it["type"] as? Number)?.toInt()==route.type}
                ?:error("${"No unique audio SETUP response for category="}${category}")
            log("Audio SETUP accepted category="+category+" type="+route.type+" dataPort="+stream["dataPort"]+
                " controlPort="+stream["controlPort"]+" RED="+stream["supportsRTPPacketRedundancy"]+
                " highAccuracy="+stream["supportsHighAccuracyTimestamps"])
            // An offer in our request is not an enabled mode. Firmware treats a missing
            // or false reply as ordinary cumulative-sample timing for main/alt output.
            val receiverHighAccuracyTimestamps=AudioRtpTimestampClock.receiverSupportsHighAccuracy(stream)
            val clockFields=listOf("sampleTime","timestamp","timestampRawNs","audioLatencyMs")
                .mapNotNull{name->(stream[name] as? Number)?.let{"$name=$it"}}.joinToString(",").ifEmpty{"none"}
            log("Audio clock category="+category+" setupFields="+clockFields+
                "; local sample pacing only, receiver playback clock/flush not established")
            val port=(stream["dataPort"] as? Number)?.toInt()?:error("Missing audio dataPort")
            require(port in 1..65535)
            require(stream["streamConnectionID"]==null||(stream["streamConnectionID"] as? Number)?.toLong()==id){"Audio stream identity mismatch"}
            stream["audioType"]?.let{require(it==route.purpose){"Audio purpose mismatch"}}
            if(receiverFeedback!=null)musicFeedback.set(receiverFeedback)
            (stream["streamID"] as? Number)?.toLong()?.let{audioStreamIds[streamKey]=it
                log("Audio streamID category="+category+" type="+route.type+"/"+route.purpose+" id="+it)}
            microphone?.updateControlPort((stream["controlPort"] as? Number)?.toInt()?.takeIf{it in 1..65535})
            // A contradictory success is not an explicit RTSP refusal: clean up
            // this stream using the existing TEARDOWN path, without a route retry.
            val redEnabled=try{
                AudioRedundancyPolicy.responseEnables(route,stream,
                    offered=description["supportsRTPPacketRedundancy"]==true)
            }catch(t:UnsupportedOperationException){
                log("Audio category="+category+" type="+route.type+" RED negotiation rejected offeredRED="+offeredRed+
                    " responseRED="+stream["supportsRTPPacketRedundancy"]+
                    "; no output writer created; closing this stream")
                throw t
            }
            log("Audio category="+category+" type="+route.type+" RED offered="+offeredRed+" response="+
                stream["supportsRTPPacketRedundancy"]+" sendRED="+redEnabled)
            val takeOwnership:suspend ()->Unit={
                if(category==1||category==3){
                    audioOwnershipLock.lock()
                    try{
                        check(!released.get()){"Audio lease closed"}
                        check(owned.get()){"Main audio reservation was released"}
                    }finally{audioOwnershipLock.unlock()}
                }
            }
            val releaseStream:()->Unit={
                if(released.compareAndSet(false,true)&&audioStreams.beginClose(lease)){
                    val hostStop=hostMediaStopped.get()
                    scope.launch{finishClose(needsTeardown=true,hostStop=hostStop)}
                }
            }
            val transport=if(candidate.codec==CarPlayAudioPlan.Codec.PCM16)
                CarPlayMediaAudio(udp,address,port,format,category,route.type,key,retransmit,takeOwnership,releaseStream,log,redEnabled,
                    canSend={!stopping&&(category==2||audioOwnership.allowsMainSend(streamEpoch))},
                    receiverHighAccuracyTimestamps=receiverHighAccuracyTimestamps,linkMtu=path.properties.mtu)
            else CarPlayCompressedAudio.create(udp,address,port,category,route.type,candidate,key,retransmit,takeOwnership,releaseStream,log,
                canSend={!stopping&&(category==2||audioOwnership.allowsMainSend(streamEpoch))},redEnabled=redEnabled,
                receiverHighAccuracyTimestamps=receiverHighAccuracyTimestamps)
            transportRef.set(transport)
            val combined=microphone?.let{DuplexAudioTransport(transport,it)}?:transport
            audioTransports[category]=transport
            check(transport.ready&&!released.get()){"Audio transport closed during setup"}
            resources.own(combined)
            return object:CarPlayAudioStream,NegotiatedAudioTransport by combined {
                private val closed=java.util.concurrent.atomic.AtomicBoolean(false)
                private fun close(hostStop:Boolean){
                    if(!closed.compareAndSet(false,true))return
                    hostMediaStopped.set(hostStop && modes3B && category==1)
                    resources.release(combined)
                }
                override fun close()=close(false)
                override fun closeForHostStop()=close(true)
                override suspend fun awaitTeardown()=audioStreams.awaitClose(lease)
            }
        }catch(t:Exception){
            microphone?.close()
            udp.close();rtcp.close();transportRef.get()?.close();released.set(true)
            if(audioStreams.beginClose(lease)){
                // No teardown for an explicit refusal: another purpose may still use this type.
                // A timeout/malformed success is uncertain and requires an acknowledged teardown.
                finishClose(needsTeardown=setupAttempted&&t !is RtspClient.StatusException)
            }else runCatching{audioStreams.awaitClose(lease)}
            transportRef.get()?.let{audioTransports.remove(category,it)}
            // An explicit refusal is retryable on the next advertised prompt route. A timeout,
            // crypto error or malformed successful response must not trigger another SETUP.
            if(!modes3B&&category==2&&t is RtspClient.StatusException&&t.status in setOf(400,406,415)&&rejectedPromptRoutes.add(route)){
                log("Audio prompt route refused type="+route.type+"/"+route.purpose+" status="+t.status+
                    "; local recovery tries the next advertised route")
                return createAudioLocked(category,source,onMicrophone,stillWanted)
            }
            throw t
        }
    }

    suspend fun createMicrophoneReceiver(onPcm:suspend (ByteArray,PcmFormat)->Boolean):Pair<CarPlayMicReceiver,PcmFormat>? = withContext(Dispatchers.IO){
        audioSetupLock.lock()
        try{createMicrophoneLocked(onPcm)}finally{audioSetupLock.unlock()}
    }
    private suspend fun createMicrophoneLocked(onPcm:suspend (ByteArray,PcmFormat)->Boolean):Pair<CarPlayMicReceiver,PcmFormat>? {
        check(!stopping){"Audio session stopping"}
        if(audioStreams.isActive(100,"speechRecognition")){log("Separate microphone SETUP skipped: type100/speechRecognition is reserved; duplex readiness must be checked on its transport");return null}
        // 麦克风与主音频共用 CarPlayAudioPlan 的一套优先序：此前这里自带的 `ELD -> 其它` 排序会让
        // "回退到 AAC-LC / OPUS" 在麦克风路径上静默失效（车机只广告 LC/OPUS 时被误判成无可用编码）。
        // 麦克风没有源 PCM 可对齐（与本改动前的排序一致：它也不看 source），故以 48k/2 作中性参考，
        // 拉平时序后仍按采样率降序取最高可用档。
        val candidates=CarPlayAudioPlan.microphoneCandidates(receiverAudio,PcmFormat(48000,2))
        // The receiver's input mask is only one half of the negotiation. Keep the
        // profile order while removing formats for which this phone has no decoder.
        val candidate=CarPlayAudioPlan.orderedIntersection(candidates){format->
            format.codec==CarPlayAudioPlan.Codec.PCM16||runCatching{AudioCodecSupport.decoders(format)}
                .getOrDefault(emptyList()).isNotEmpty()
        }.firstOrNull()?:return null
        val secret=shared?:return null;val control=client?:return null
        val id=Crypto.random.nextLong().and(Long.MAX_VALUE).coerceAtLeast(1)
        val udp=DatagramSocket(null)
        val lease=try{audioStreams.reserve(100,"speechRecognition",id)}catch(t:Throwable){udp.close();throw t}
        var setupAttempted=false
        fun finishClose(needsTeardown:Boolean){
            val failure=runCatching{if(needsTeardown&&!stopping)control.plist("TEARDOWN",connectionPath?:"/",mapOf("streams" to listOf(micTeardownDescriptor())))}.exceptionOrNull()
            audioStreams.completeClose(lease,failure)
            failure?.let{log("Microphone release not confirmed: "+it.javaClass.simpleName+"; same-type replacement suppressed")}
        }
        try{
            Bootstrap.bind(network,udp,options.bindNetwork,::pinningRefused)
            val localAddress=requireNotNull(localMediaAddress)
            udp.bind(InetSocketAddress(localAddress,0))
            val desc=mapOf("input" to true,"type" to 100,"audioType" to "speechRecognition",
                "audioFormat" to candidate.bit,"streamConnectionID" to id,"dataPort" to udp.localPort,
                "supportsHighAccuracyTimestamps" to true,"supportsRTPPacketRedundancy" to true)
            setupAttempted=true
            val response=control.plist("SETUP",connectionPath?:"/",mapOf("streams" to listOf(desc)))
            check(!stopping){"Audio session stopping"}
            val stream=(response["streams"] as? List<*>)?.filterIsInstance<Map<*,*>>()?.singleOrNull{(it["type"] as? Number)?.toInt()==100}?:error("No microphone stream response")
            // 响应 dataPort 对 sink-only 可省略，且不是麦克风监听/源端口（ch09 §2.3）：
            // 只校验范围，不拿它过滤来源；来源过滤交给 peerPort=0。
            (stream["dataPort"] as? Number)?.toInt()?.let{require(it in 1..65535){"Microphone response dataPort out of range"}}
            micStreamId=(stream["streamID"] as? Number)?.toLong()
            require(stream["streamConnectionID"]==null||(stream["streamConnectionID"] as? Number)?.toLong()==id)
            if(stream["supportsHighAccuracyTimestamps"]==true)
                log("Microphone response advertises high-accuracy timestamps; host clock mapping not established")
            val key=Crypto.hkdf(secret,"DataStream-Salt$id","DataStream-Input-Encryption-Key")
            val receiver=CarPlayMicReceiver.create(udp,address,0,key=key,format=candidate,
                controlPort=(stream["controlPort"] as? Number)?.toInt()?.takeIf{it in 1..65535},
                output=onPcm,log=log){
                if(audioStreams.beginClose(lease))scope.launch{finishClose(needsTeardown=true)}
            }
            resources.own(receiver);log("${"CarPlay microphone SETUP type100 input-only codec="}${candidate.codec}${" "}${candidate.rate}${"/"}${candidate.channels}")
            return receiver to candidate.decodedPcm
        }catch(t:Exception){
            udp.close()
            if(audioStreams.beginClose(lease))finishClose(needsTeardown=setupAttempted&&t !is RtspClient.StatusException)
            else runCatching{audioStreams.awaitClose(lease)}
            if(t is CancellationException)throw t
            log("CarPlay microphone unavailable: "+t.javaClass.simpleName+" "+(t.message?:""));return null
        }
    }
    /** 单调时钟 → 墙钟毫秒的偏移，只在首帧量一次。第 07 章 §2.6 要求 0x08 是"已转换的 presentation NTP"，
     *  而 0x10 才是原始单调时间戳；没有时钟同步时用这个偏移做一次保守换算。 */
    @Volatile private var wallOffsetMs:Long?=null
    private fun presentationWallMs(monotonicUs:Long):Long{
        val offset=wallOffsetMs?:run{
            val value=System.currentTimeMillis()-monotonicUs/1000
            wallOffsetMs=value;value
        }
        return monotonicUs/1000+offset
    }
    /** 屏幕流保活帧（第 07 章 §2.6.1）：128 字节明文头、`0x04=2`、无正文，不消耗帧 nonce。 */
    private fun keepAliveFrame():Unit=videoDiagnostics.trace("keepalive"){ticket->synchronized(this){
        if(stopping)return@synchronized
        videoDiagnostics.phase(ticket,VideoSendDiagnostics.Phase.ENCRYPT)
        val socket=video?:return@synchronized
        val packet=VideoWire.keepAlive()
        videoDiagnostics.phase(ticket,VideoSendDiagnostics.Phase.SOCKET_WRITE)
        socket.getOutputStream().write(packet)
        videoDiagnostics.phase(ticket,VideoSendDiagnostics.Phase.SOCKET_FLUSH)
        socket.getOutputStream().flush()
    }}
    fun send(packet:ByteArray,config:Boolean,ptsMonoUs:Long?):Unit=videoDiagnostics.trace(if(config)"config" else "frame"){ticket->synchronized(this){
        if(stopping)return@synchronized
        videoDiagnostics.phase(ticket,VideoSendDiagnostics.Phase.ENCRYPT)
        check(screen!=null);val socket=video?:error("No video socket")

        val result=if(config)packet else {
            val sourceUs=requireNotNull(ptsMonoUs){"Missing encoded frame timestamp"}
            val previous=lastVideoMonoUs
            val monotonicUs=if(previous==null)sourceUs else maxOf(sourceUs,previous+1)
            lastVideoMonoUs=monotonicUs
            val timestamp=Math.multiplyExact(monotonicUs,1000L)
            val key=shared?.let{Crypto.hkdf(it,"DataStream-Salt"+streamId,"DataStream-Output-Encryption-Key")}
            val ntp=VideoWire.ntp(presentationWallMs(monotonicUs))
            if(key!=null)VideoWire.frame(packet,key,videoCounter++,timestamp,ntp,ntp)
            else {
                val cipher=aes?:mfi?.streamCipher(streamId)?.also{aes=it}?:error("Missing media crypto")
                val encrypted=cipher.update(packet)
                // 同一套头语义：0x08 是 presentation NTP，0x10 才是原始单调时间戳（第 07 章 §2.6）。
                ByteArray(128).also{ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(0,encrypted.size).putLong(8,ntp).putLong(16,timestamp)}+encrypted
            }
        }
        videoDiagnostics.phase(ticket,VideoSendDiagnostics.Phase.SOCKET_WRITE)
        socket.getOutputStream().write(result)
        videoDiagnostics.phase(ticket,VideoSendDiagnostics.Phase.SOCKET_FLUSH)
        socket.getOutputStream().flush()
        if(!config){videoFrames++;lastVideoNanos=System.nanoTime()}
    }}
    private var aes:javax.crypto.Cipher?=null
    /** 拆屏幕流：文档 06 章 §2.5 要求"先注销本地流、再发 TEARDOWN"，失败不回滚注销。
     *  正文是 `streams` 数组；`teardownType` 是固件里的**条件字段**（会话 `+0x10 != 0` 才写），
     *  其取值语义仍 `[OPEN]`，所以这里不发，避免发出猜的枚举值。 */
    fun teardownScreen(reason:String){
        setupLifecycle?.closeScreen()
    }
    fun closeVideo(){
        // 先拆流再关媒体 socket：顺序反了会让接收端把"连接断"当成异常而不是正常结束。
        teardownScreen("close")
        runCatching{video?.close()}
    }
}
