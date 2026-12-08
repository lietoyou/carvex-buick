package io.github.iamr0s.carvex.carplay.core
import io.github.iamr0s.carvex.sessioncore.AcceptedIdentification
import java.io.*
import java.util.concurrent.atomic.AtomicBoolean

/** Nonblocking producer; stream consumer may read any fragment boundary. */
internal class BoundedByteInput(private val capacity:Int=128*1024):InputStream(){
    private val bytes=ByteArray(capacity)
    private val lock=Object()
    private var head=0
    private var count=0
    private var closed=false
    init{require(capacity>0)}
    fun offer(data:ByteArray):Boolean=synchronized(lock){
        if(closed||data.isEmpty()||data.size>capacity-count)return false
        val tail=(head+count)%capacity
        val first=minOf(data.size,capacity-tail)
        data.copyInto(bytes,tail,0,first)
        if(first<data.size)data.copyInto(bytes,0,first,data.size)
        count+=data.size;lock.notifyAll();true
    }
    override fun read():Int=synchronized(lock){
        while(count==0&&!closed)lock.wait()
        if(closed)return -1
        val value=bytes[head].toInt() and 255
        head=(head+1)%capacity;count--;value
    }
    override fun read(b:ByteArray,off:Int,len:Int):Int=synchronized(lock){
        require(off>=0&&len>=0&&off<=b.size-len)
        if(len==0)return 0
        while(count==0&&!closed)lock.wait()
        if(closed)return -1
        val n=minOf(count,len)
        val first=minOf(n,capacity-head)
        bytes.copyInto(b,off,head,head+first)
        if(first<n)bytes.copyInto(b,off+first,0,n-first)
        head=(head+n)%capacity;count-=n;n
    }
    override fun close(){synchronized(lock){closed=true;count=0;bytes.fill(0);lock.notifyAll()}}
}

enum class RuntimeIapState { WAITING_DATA,SYNCHRONIZING,LINK_READY,AUTHENTICATING,CONTROL_READY,DEGRADED,CLOSED }

/** Link synchronization proves transport only; no Bluetooth handoff or business readiness claim. */
class RuntimeIap(private val emit:(ByteArray)->Boolean,private val log:(String)->Unit,
    private val stateChanged:(RuntimeIapState)->Unit,
    private val message:(IapCommand)->Unit={log("Unsupported runtime iAP command "+it.id.toString(16))},
    private val negotiate:((IapLink)->AcceptedIdentification)?=null,
    private val identificationAccepted:(AcceptedIdentification)->Unit={},
    private val navigationChanged:()->Unit={}):AutoCloseable {
    private val input=BoundedByteInput()
    private val closed=AtomicBoolean(false)
    private val degraded=AtomicBoolean(false)
    private val started=AtomicBoolean(false)
    @Volatile private var state=RuntimeIapState.WAITING_DATA
    @Volatile private var worker:Thread?=null
    @Volatile private var authorizedGeneration=-1
    @Volatile private var authorizedEpoch=-1L
    @Volatile private var identification:AcceptedIdentification?=null
    private val output=object:OutputStream(){
        override fun write(b:Int)=write(byteArrayOf(b.toByte()))
        override fun write(b:ByteArray,off:Int,len:Int){
            require(off>=0&&len>=0&&off<=b.size-len)
            if(len==0)return
            if(closed.get()||degraded.get())throw IOException("Runtime iAP closed")
            require(len in 1..65535)
            if(!emit(b.copyOfRange(off,off+len)))throw IOException("Runtime iAP outbound queue full or closed")
        }
    }
    private val link=IapLink(input,output,log,::fail)
    private fun fileAuthorized()=state==RuntimeIapState.CONTROL_READY&&!closed.get()&&!degraded.get()&&
        authorizedGeneration==link.generation&&authorizedEpoch==link.linkEpoch&&link.fileSession!=null
    private var musicFrame=0L
    internal val nowPlaying=NowPlayingPublisher(log){trace,fields->
        val frame=++musicFrame // Serialized by NowPlayingPublisher.
        val submitted=System.nanoTime()
        val queued=send(NowPlayingUpdate.ID,fields){error->
            log("MusicTrace frame=$frame link=${if(error==null)"complete" else "failed:${error.javaClass.simpleName}"} afterMs=${(System.nanoTime()-submitted)/1_000_000}")
        }
        val summary=try{trace.wire(fields)}catch(_:IllegalArgumentException){"${trace.label()} fields=unavailable"}
        log("MusicTrace frame=$frame csm=5001 queued=$queued $summary")
        queued
    }
    /** 最近一次文件落地（SUCCESS）的编号；"先传后发"靠它拿到可宣告的编号。 */
    private val artworkDelivered=java.util.concurrent.atomic.AtomicInteger(0)
    private val artwork=NowPlayingArtwork({if(fileAuthorized())link.fileRoom() else 0},{id->
        (fileAuthorized()&&nowPlaying.announceArtwork(id)).also{if(it)log("Artwork item reference id=$id")}
    },{packet,done->fileAuthorized()&&link.sendFile(packet,authorizedGeneration,done)},log,
        delivered={id->artworkDelivered.set(id)})
    internal fun artworkSubscription(wanted:Boolean){
        log("Artwork subscription=$wanted fileSession=${link.fileSession?.id}")
        link.fileReplies.clear()
        link.fileReplyGeneration=authorizedGeneration.takeIf{wanted&&fileAuthorized()}
        artwork.subscription(wanted&&fileAuthorized())
    }
    internal fun artwork(bytes:ByteArray?)=synchronized(artwork){
        if(bytes==null)nowPlaying.clearArtwork()
        artwork.update(bytes)
    }
    internal fun musicItem(track:NowPlayingUpdate.Track,bytes:ByteArray?,trace:MusicFrameTrace){
        // 车机在曲目帧那一刻就把封面绑定，之后不再重绘（见下方旧注释）。所以先把文件传完，
        // 再发这一帧：它第一次画就是对的，不依赖车机事后刷新。
        if(bytes!=null){
            val wanted=synchronized(artwork){artwork.uploadOnly(bytes)}
            val deadline=System.currentTimeMillis()+1200
            while(wanted>0&&artworkDelivered.get()!=wanted&&System.currentTimeMillis()<deadline)Thread.sleep(15)
            val id=if(wanted>0&&artworkDelivered.get()==wanted)wanted else 0
            synchronized(artwork){
                nowPlaying.replaceItem(track,trace){
                    if(id>0&&nowPlaying.announceArtwork(id))Unit else log("Artwork item=${trace.item} not ready in 1200ms; frame goes without art")
                }
            }
        }else synchronized(artwork){
            // 曲目帧带 0 字节不是“清空”：车机会把它当成“本曲目封面已绑定”，之后补发的图不再重绘，
            // 屏幕停在上一首的封面上。要让这一首干净地空着，就干脆不绑——换曲目时车机自己会清。
            nowPlaying.replaceItem(track,trace){}
        }
    }
    internal val navigation get()=identification?.navigation
    internal fun sendNavigation(subscription:NavigationGuidance.Start,id:Int,values:List<Pair<Int,ByteArray>>):Boolean =
        identification?.sendNavigation(subscription,id){send(id,values)}==true
    @Synchronized private fun transition(next:RuntimeIapState){
        if(closed.get()&&next!=RuntimeIapState.CLOSED)return
        if(degraded.get()&&next!=RuntimeIapState.DEGRADED&&next!=RuntimeIapState.CLOSED)return
        state=next;stateChanged(next)
    }
    fun accept(data:ByteArray):Boolean {
        if(closed.get()||degraded.get())return false
        if(data.size !in 1..65535||!input.offer(data)){
            fail(IOException("Runtime iAP inbound size/backpressure limit"));return false
        }
        start()
        return !closed.get()&&!degraded.get()
    }
    /** 不等车机先送数据就启动链路（type=130 专用流用）。
     *  注意本实现仍按 device 角色等对端 SYN，不会自己构造 `0x80`；对端若一直不说话，
     *  由 [IapLink] 的首字节/NO_SYN 兜底在 2+5 s 内判失败，而不是永久阻塞。
     *  `detectOnIdle=false` 用于专用承载：那里不该由 Detect 探路，只要等不到 SYN 就判死。 */
    fun start(detectOnIdle:Boolean=true) {
        if(closed.get()||degraded.get())return
        if(!started.compareAndSet(false,true))return
        transition(RuntimeIapState.SYNCHRONIZING)
        worker=Thread({
            try{
                link.start(allowDirectSyn=true,detectOnIdle=detectOnIdle)
                transition(RuntimeIapState.LINK_READY)
                if(negotiate!=null){
                    transition(RuntimeIapState.AUTHENTICATING)
                    val generation=link.generation;val epoch=link.linkEpoch
                    val accepted=negotiate.invoke(link)
                    try{
                        synchronized(this){
                            check(!closed.get()&&!degraded.get())
                            check(link.generation==generation&&link.linkEpoch==epoch&&link.negotiatedControlSession!=null)
                            check(accepted.generation==generation&&accepted.epoch==epoch)
                            identification=accepted
                            authorizedGeneration=generation;authorizedEpoch=epoch
                            identificationAccepted(accepted)
                            transition(RuntimeIapState.CONTROL_READY)
                        }
                    }catch(t:Exception){accepted.invalidate();throw t}
                }
                log("Runtime iAP link synchronized; synchronization alone does not release Bluetooth")
                while(!closed.get()&&!degraded.get()){
                    if(negotiate!=null)check(link.generation==authorizedGeneration&&link.linkEpoch==authorizedEpoch&&link.negotiatedControlSession!=null)
                    while(true){
                        val reply=link.fileReplies.poll()?:break
                        if(fileAuthorized()&&reply.generation==authorizedGeneration)artwork.reply(reply.id,reply.op)
                    }
                    artwork.tick()
                    val command=link.poll(if(artwork.pending())40 else 500)
                    if(negotiate!=null)check(link.generation==authorizedGeneration&&link.linkEpoch==authorizedEpoch&&link.negotiatedControlSession!=null)
                    if(command!=null){
                        val before=navigation
                        val consumed=identification?.handle(command,link.generation,link.linkEpoch,log)==true
                        if(navigation!==before)navigationChanged()
                        if(!consumed&&!closed.get()&&!degraded.get())message(command)
                    }
                }
            }catch(t:Exception){if(!closed.get())fail(t)}
        },"runtime-iap").apply{isDaemon=true;start()}
    }
    /** 运行期提交一条控制会话消息。固件同样是提交即返回；ACK/重传失败
     *  由后台发送队列回调到 [fail]，不会阻塞事件/业务线程。 */
    fun send(id:Int,fields:List<Pair<Int,ByteArray>>):Boolean=send(id,fields,null)
    private fun send(id:Int,fields:List<Pair<Int,ByteArray>>,completion:((Throwable?)->Unit)?):Boolean {
        if(closed.get()||degraded.get()||(state!=RuntimeIapState.CONTROL_READY&&(negotiate!=null||state!=RuntimeIapState.LINK_READY)))return false
        return try{
            if(negotiate!=null)check(link.generation==authorizedGeneration&&link.linkEpoch==authorizedEpoch&&link.negotiatedControlSession!=null)
            link.sendAsync(id,fields,expectedGeneration=if(negotiate!=null)authorizedGeneration else null){t->
                completion?.invoke(t)
                if(t!=null)fail(t)
            }
        }catch(t:Throwable){fail(t);false}
    }
    fun fail(t:Throwable){
        if(closed.get()||!degraded.compareAndSet(false,true))return
        log("Runtime iAP degraded: "+t.javaClass.simpleName+" "+(t.message?:"")+"; retain Bluetooth/video")
        clearIdentification()
        transition(RuntimeIapState.DEGRADED)
        link.close();input.close();worker?.interrupt()
    }
    override fun close(){
        if(!closed.compareAndSet(false,true))return
        clearIdentification()
        link.close();input.close();worker?.interrupt();transition(RuntimeIapState.CLOSED)
    }
    private fun clearIdentification(){
        artwork.close()
        val accepted=synchronized(this){
            val current=identification
            identification=null
            authorizedGeneration=-1;authorizedEpoch=-1
            current
        }
        accepted?.invalidate()
    }
}
