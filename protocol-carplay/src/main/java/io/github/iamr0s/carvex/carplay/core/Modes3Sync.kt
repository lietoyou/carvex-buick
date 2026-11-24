package io.github.iamr0s.carvex.carplay.core

import java.net.SocketTimeoutException

internal enum class Modes3Round { ACCESSORY, PHONE }
internal class Modes3Silence(message:String):SocketTimeoutException(message)

/** Bluetooth startup only. Timer and reader serialize transitions; no state survives the socket. */
internal class Modes3Sync(
    private val round:Modes3Round, initialSequence:Int,
    private val marker:()->Unit, private val send:(IapWire.Frame)->Unit,
    private val validate:(ByteArray)->Unit, private val clock:()->Long
) {
    data class Ready(val peer:IapWire.Frame,val local:IapWire.Frame)
    private val start=clock()
    private var detected:Long?=null
    private var lastMarker:Long?=null
    private var lastSend=0L
    private var retries=0
    private var nextSequence=initialSequence
    private var peer:IapWire.Frame?=null
    private var pending:IapWire.Frame?=null
    private var done=false
    private fun transmit(flags:Int,ack:Int,payload:ByteArray){
        val f=IapWire.Frame(flags,nextSequence,ack,0,payload)
        nextSequence=(nextSequence+1) and 255
        pending=f;lastSend=clock();retries=0;send(f)
    }
    fun detection(){
        if(done||detected!=null)return
        detected=clock()
        if(round==Modes3Round.ACCESSORY)marker() else transmit(0x80,0,phoneOffer())
    }
    fun tick(){
        if(done)return
        val now=clock()
        val since=detected
        if(since==null){
            if(now-start>=12_000)throw Modes3Silence("modes3-B: no detection within 12000ms")
            if(round==Modes3Round.PHONE&&(lastMarker==null||lastMarker==start||now-lastMarker!!>=1000)){
                marker();lastMarker=now
            }
            return
        }
        if(now-since>=25_000){
            if(peer==null)throw Modes3Silence("modes3-B: no accessory SYN within 25000ms")
            throw SocketTimeoutException("modes3-B: final confirmation missing")
        }
        val frame=pending?:return
        if(now-lastSend < (if(round==Modes3Round.ACCESSORY)1500 else 2000))return
        if(retries>=3){
            if(peer==null)throw Modes3Silence("modes3-B: no reply to phone SYN")
            throw SocketTimeoutException("modes3-B: SYN/ACK not confirmed")
        }
        retries++;lastSend=now;send(frame)
    }
    fun frame(f:IapWire.Frame):Ready? {
        check(!done)
        if(f.session!=0)return null
        val local=pending
        if(f.flags==0x80||f.flags==0xc0){
            validate(f.payload)
            if(detected==null)detected=clock() // Valid framed SYN may precede Detection.
            val prev=peer
            if(round==Modes3Round.PHONE&&local?.flags==0x80&&f.flags==0xc0){
                require(f.ack==local.seq){"Unassociated phone SYN response"}
                peer=f;done=true
                send(IapWire.Frame(0x40,local.seq,f.seq,0,byteArrayOf()))
                return Ready(f,local)
            }
            if(prev!=null&&local!=null&&f.seq==prev.seq&&f.payload.contentEquals(prev.payload)){
                send(local);return null
            }
            if(round==Modes3Round.PHONE&&local?.flags==0x80&&f.flags==0x80){
                val reply=local.copy(flags=0xc0,ack=f.seq)
                peer=f;pending=reply;lastSend=clock();retries=0;send(reply);return null
            }
            if(round==Modes3Round.ACCESSORY&&prev!=null&&f.flags==0x80)
                throw IllegalArgumentException("Unexpected changed SYN before final ACK")
            if(f.flags==0xc0)require(local!=null&&prev!=null&&f.ack==local.seq&&f.seq==((prev.seq+1) and 255)){
                "Unassociated synchronization counteroffer"
            }
            peer=f
            transmit(0xc0,f.seq,if(round==Modes3Round.ACCESSORY)f.payload else phoneOffer())
        }else if(f.flags==0x40&&f.payload.isEmpty()&&local?.flags==0xc0&&f.ack==local.seq&&f.seq==peer?.seq){
            done=true;return Ready(checkNotNull(peer),local)
        }
        return null
    }
    private fun phoneOffer()=byteArrayOf(1,127,8,0,7,0xd0.toByte(),1,0,30,1,1,0,2)
}
