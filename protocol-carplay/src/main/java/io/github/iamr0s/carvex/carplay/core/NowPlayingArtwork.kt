package io.github.iamr0s.carvex.carplay.core

import java.nio.ByteBuffer

/** Optional file transfer, independent of audio and of the Now Playing text subscription.
 * send() only enqueues one link datagram; completion is the link ACK, not file acceptance. */
internal class NowPlayingArtwork(
    private val capacity:()->Int, private val announce:(Int)->Boolean,
    private val send:(ByteArray,(Throwable?)->Unit)->Boolean, private val log:(String)->Unit,
    private val now:()->Long=System::nanoTime
) {
    private enum class Phase { OFFERED, SENDING, PAUSED, SENT }
    private class Transfer(val id:Int,val bytes:ByteArray,var deadline:Long) {
        var phase=Phase.OFFERED
        var offset=0
        var writing=false
    }
    private var current:ByteArray?=null
    private var attempted:ByteArray?=null
    private var accepted:ByteArray?=null
    private var acceptedId=0
    private var active:Transfer?=null
    private var nextId=128
    private var enabled=false
    private var silent=false
    private fun deadline()=now()+15_000_000_000L // local inactivity budget, not a peer requirement
    @Synchronized fun pending()=active!=null

    @Synchronized fun subscription(wanted:Boolean) {
        cancel()
        enabled=wanted;silent=false;attempted=null
        // A new subscription may have lost its image cache.
        accepted=null
        offer()
    }
    @Synchronized fun update(bytes:ByteArray?) {
        if(bytes!=null && (bytes.isEmpty()||bytes.size>MAX_BYTES))return
        if(current===bytes || (bytes!=null && current?.contentEquals(bytes)==true))return
        cancel()
        current=bytes;attempted=null
        offer()
    }
    @Synchronized fun close() {
        enabled=false;active=null;current=null;attempted=null;accepted=null
    }
    private fun cancel(){
        val old=active?:return
        active=null
        send(byteArrayOf(old.id.toByte(),2)){}
    }
    private fun offer(){
        val data=current?:return
        if(!enabled || silent || capacity()<10 || attempted===data)return
        attempted=data
        if(accepted?.contentEquals(data)==true){
            announce(acceptedId)
            return
        }
        val id=nextId
        nextId=if(id==255)128 else id+1
        if(!announce(id))return
        // Do not associate a wrapped ID with an old cached picture.
        accepted=null
        val t=Transfer(id,data,deadline())
        active=t
        val setup=ByteBuffer.allocate(12).put(id.toByte()).put(4).putLong(data.size.toLong()).putShort(2).array()
        if(!send(setup){error->synchronized(this){if(error!=null&&active===t)active=null}})active=null
        else {
            val digest=java.security.MessageDigest.getInstance("SHA-256").digest(data)
            log("Artwork SETUP id=$id bytes=${data.size} jpegHash="+digest.take(6).joinToString(""){"%02x".format(it)})
        }
    }
    @Synchronized fun tick(){
        val t=active?:return
        if(now()-t.deadline<0)return
        if(t.phase==Phase.OFFERED)silent=true
        log("Artwork timeout id=${t.id} phase=${t.phase}")
        cancel()
    }
    @Synchronized fun reply(id:Int,op:Int){
        val t=active?.takeIf{it.id==id}?:return
        if(now()-t.deadline>=0){tick();return}
        when(op){
            1->if(t.phase==Phase.OFFERED||t.phase==Phase.PAUSED){
                log("Artwork START id=$id");t.phase=Phase.SENDING;t.deadline=deadline();pump(t)
            }
            3->if(t.phase==Phase.SENDING){t.phase=Phase.PAUSED;t.deadline=deadline()}
            2,6->{log("Artwork ${if(op==2)"CANCEL" else "FAILURE"} id=$id");active=null}
            5->if(t.phase==Phase.OFFERED||t.phase==Phase.SENT){
                log("Artwork SUCCESS id=$id");accepted=t.bytes;acceptedId=id;active=null
            }
        }
    }
    private fun pump(t:Transfer){
        if(t.phase!=Phase.SENDING||t.writing||active!==t)return
        val room=capacity().coerceAtMost(4096)
        if(room<1){active=null;return}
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
                if(error!=null)active=null else pump(t)
            }
        }})active=null
    }
    companion object { const val MAX_BYTES=256*1024 }
}
