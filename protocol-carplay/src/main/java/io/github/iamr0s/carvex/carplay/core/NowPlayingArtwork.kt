package io.github.iamr0s.carvex.carplay.core

import java.nio.ByteBuffer

/** Optional file transfer, independent of audio and of the Now Playing text subscription.
 * send() only enqueues one link datagram; completion is the link ACK, not file acceptance. */
internal class NowPlayingArtwork(
    private val capacity:()->Int, private val announce:(Int)->Boolean,
    private val send:(ByteArray,(Throwable?)->Unit)->Boolean, private val log:(String)->Unit,
    private val now:()->Long=System::nanoTime,
    /** 文件编号分配器；默认走进程级游标，测试可注入自己的计数器。 */
    private val idOf:()->Int=::nextFileId,
    /** 文件传完后的回调：用来再宣告一次编号，逼车机重新读取已经落地的文件。 */
    private val delivered:(Int)->Unit={}
) {
    private enum class Phase { OFFERED, SENDING, PAUSED, SENT }
    private class Transfer(val id:Int,val bytes:ByteArray,var deadline:Long) {
        var phase=Phase.OFFERED
        var offset=0
        var writing=false
    }
    private var current:ByteArray?=null
    private var attempted:ByteArray?=null
    private var active:Transfer?=null
    private var enabled=false
    private var silent=false
    private fun deadline()=now()+15_000_000_000L // local inactivity budget, not a peer requirement
    @Synchronized fun pending()=active!=null

    @Synchronized fun subscription(wanted:Boolean) {
        cancel()
        enabled=wanted;silent=false;attempted=null
        offer()
    }
    @Synchronized fun replaceItem(bytes:ByteArray?) {
        cancel()
        // A new track gets its own file reference, even when two tracks share a cover.
        current=bytes?.takeIf{it.size in 1..MAX_BYTES}?:byteArrayOf()
        attempted=null
        silent=false
        offer()
    }
    @Synchronized fun update(bytes:ByteArray?) {
        if(bytes!=null && (bytes.isEmpty()||bytes.size>MAX_BYTES))return
        if(bytes!=null && current?.contentEquals(bytes)==true)return
        // null is an explicit item boundary, not a missing field in a metadata update.
        current=bytes?:byteArrayOf()
        // Let the receiver finish the clear. Keep only the newest cover for this item.
        if(bytes!=null && active?.bytes?.isEmpty()==true)return
        cancel()
        attempted=null
        if(bytes==null)silent=false
        offer()
    }
    @Synchronized fun close() {
        enabled=false;active=null;current=null;attempted=null
    }
    private fun cancel(){
        val old=active?:return
        active=null
        send(byteArrayOf(old.id.toByte(),2)){}
    }
    private fun finish(t:Transfer){
        if(active!==t)return
        active=null
        // A JPEG may arrive while the peer is receiving the clear. Only the newest is relevant.
        if(t.bytes.isEmpty() && current?.isNotEmpty()==true)offer()
    }
    private fun offer(){
        val data=current?:return
        if(!enabled || silent || capacity()<10 || attempted===data)return
        attempted=data
        // File IDs identify transfers, not persistent album-cache entries. After an item
        // reset (or re-subscription), offer a new transfer even for identical JPEG bytes.
        val id=idOf()
        if(!announce(id))return
        start(id,data)
    }
    /** 已经宣告过的编号：直接传，不再发帧。 */
    private fun start(id:Int,data:ByteArray){
        val t=Transfer(id,data,deadline())
        active=t
        val setup=ByteBuffer.allocate(12).put(id.toByte()).put(4).putLong(data.size.toLong()).putShort(2).array()
        if(!send(setup){error->synchronized(this){if(error!=null)finish(t)}})finish(t)
        else {
            val digest=java.security.MessageDigest.getInstance("SHA-256").digest(data)
            log("Artwork SETUP id=$id bytes=${data.size} jpegHash="+digest.take(6).joinToString(""){"%02x".format(it)})
        }
    }
    /** 预留一个编号（供"先宣告、再传"用）；0 = 当前不可用。 */
    @Synchronized fun reserve():Int{
        if(!enabled||silent||capacity()<10)return 0
        return idOf()
    }
    /** 用给定编号传文件，不额外发帧。 */
    @Synchronized fun upload(id:Int,bytes:ByteArray?){
        val data=bytes?:return
        if(!enabled||silent||capacity()<10)return
        current=data;attempted=data
        start(id,data)
    }
    /** 阻塞等待指定编号落地（SUCCESS）。返回该编号表示成功，0 表示超时。期间不持锁。 */
    fun awaitDelivery(id:Int,timeoutMs:Long):Int{
        val deadline=System.currentTimeMillis()+timeoutMs
        while(System.currentTimeMillis()<deadline){
            if(deliveredId==id)return id
            Thread.sleep(15)
        }
        return if(deliveredId==id)id else 0
    }
    @Volatile private var deliveredId=0
    @Synchronized fun tick(){
        val t=active?:return
        if(now()-t.deadline<0)return
        if(t.phase==Phase.OFFERED && t.bytes.isNotEmpty())silent=true
        log("Artwork timeout id=${t.id} phase=${t.phase}")
        cancel()
        if(t.bytes.isEmpty() && current?.isNotEmpty()==true)offer()
    }
    @Synchronized fun reply(id:Int,op:Int){
        val t=active?.takeIf{it.id==id}?:return
        if(now()-t.deadline>=0){tick();return}
        when(op){
            1->if(t.phase==Phase.OFFERED||t.phase==Phase.PAUSED){
                log("Artwork START id=$id");t.phase=Phase.SENDING;t.deadline=deadline();pump(t)
            }
            3->if(t.phase==Phase.SENDING){t.phase=Phase.PAUSED;t.deadline=deadline()}
            2,6->{log("Artwork ${if(op==2)"CANCEL" else "FAILURE"} id=$id");finish(t)}
            5->if(t.phase==Phase.OFFERED||t.phase==Phase.SENT){
                val id=t.id
                log("Artwork SUCCESS id=$id");deliveredId=id;finish(t);delivered(id)
            }
        }
    }
    private fun pump(t:Transfer){
        if(t.phase!=Phase.SENDING||t.writing||active!==t)return
        val room=capacity().coerceAtMost(4096)
        if(room<1){finish(t);return}
        val start=t.offset
        val end=minOf(start+room,t.bytes.size)
        val flags=(if(start==0)128 else 0) or (if(end==t.bytes.size)64 else 0)
        val packet=ByteArray(end-start+2)
        packet[0]=t.id.toByte();packet[1]=flags.toByte();t.bytes.copyInto(packet,2,start,end)
        t.writing=true;t.offset=end;t.deadline=deadline()
        if(end==t.bytes.size)t.phase=Phase.SENT
        if(!send(packet){error->synchronized(this){
            if(active===t){
                t.writing=false
                if(error!=null)finish(t) else pump(t)
            }
        }})finish(t)
    }
    companion object {
        const val MAX_BYTES=256*1024
        // 实验：改用小编号段（1..127）。部分车机把封面编号当小表下标，>=128 的取值可能落到同一个槽位。
        // 0 保留不用（避免被当作"无封面"）。
        private const val ID_FIRST=1
        private const val ID_LAST=127
        /**
         * 游标：换一次连接不能又从头用 128，否则车机会把上一次会话缓存的文件当成新的。
         *
         * 但车机的图片缓存**跨连接也存在**（关机不彻底时甚至跨上下午），而编号只有 1 字节
         * （128..255，128 个槽位）。进程重启后若又从 128 开始，就会复用上一天缓存里的编号，
         * 车机看到"已知编号"便沿用旧图——表现为"切歌了但封面一直是同一张"。
         * 所以起点用开机时刻派生的偏移，保证重启后落在不同编号上。
         */
        private val idCursor=java.util.concurrent.atomic.AtomicInteger(
            ID_FIRST+(System.currentTimeMillis()/1000%((ID_LAST-ID_FIRST+1).toLong())).toInt())
        private fun nextFileId():Int{
            while(true){
                val current=idCursor.get()
                val next=if(current>=ID_LAST)ID_FIRST else current+1
                if(idCursor.compareAndSet(current,next))return current
            }
        }
    }
}
