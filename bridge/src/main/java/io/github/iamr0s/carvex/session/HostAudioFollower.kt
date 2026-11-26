package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.pcm.PcmFormat
import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan
import io.github.iamr0s.carvex.sessioncore.MainAudioOwnership
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** One worker per wire type, one demand snapshot per host activation. Binder never waits for RTSP. */
internal class HostAudioFollower(
    private val forward:(ByteArray,Int,PcmFormat)->Unit,
    private val nanoTime:()->Long=System::nanoTime
):AutoCloseable {
    private class Request(val category:Int)
    private data class Block(val data:ByteArray,val format:PcmFormat,val time:Long)
    private class Slot {
        val changes=Channel<Unit>(Channel.CONFLATED)
        var wanted:Request?=null
        var installed:Request?=null
        var awaitingOwner:Request?=null
        var pending:Block?=null
    }
    companion object {
        val musicRoute=CarPlayAudioPlan.MusicChannel.MAIN
    }
    private val types=mapOf(1 to musicRoute.route.type,2 to CarPlayAudioPlan.alternate.type,3 to CarPlayAudioPlan.assistant.type)
    private val slots=types.values.associateWith{Slot()}
    private val reported=BooleanArray(4)
    private val formats=arrayOf(null,PcmFormat(48000,2),PcmFormat(24000,1),PcmFormat(24000,1))
    private var microphone=false
    private var closed=false
    private var started=false
    private var ownerReturns=0L

    @Synchronized fun mainAudioReturned(){
        if(closed)return
        ownerReturns++
        for(slot in slots.values)if(slot.awaitingOwner!=null && slot.awaitingOwner===slot.wanted){
            slot.awaitingOwner=null
            slot.changes.trySend(Unit)
        }
    }

    private fun wanted(category:Int)=reported[category] || category==3 && microphone
    private fun update(category:Int){
        val type=types.getValue(category)
        val slot=slots.getValue(type)
        val previous=slot.wanted?.category
        // Overlapping callbacks don't confer priority: retain the incumbent until its host STOP.
        val next=previous?.takeIf(::wanted) ?: types.keys.firstOrNull{types[it]==type && wanted(it)}
        if(previous==next)return
        slot.wanted=next?.let(::Request)
        slot.awaitingOwner=null
        slot.pending=null
        slot.changes.trySend(Unit)
    }
    @Synchronized fun state(category:Int,state:Int){
        if(closed || category !in types || state !in 0..1)return
        reported[category]=state==1
        val slot=slots.getValue(types.getValue(category))
        if(state==0 && slot.wanted?.category==category)slot.pending=null
        update(category)
    }
    @Synchronized fun wake(state:Int){
        if(closed || state !in 0..1)return
        microphone=state==1
        update(3)
    }
    @Synchronized fun pcm(data:ByteArray,category:Int,format:PcmFormat){
        if(closed || category !in types || !format.accepts(data.size))return
        formats[category]=format
        // PCM carries samples, not lifecycle: neither an early nor a late block opens a stream.
        if(!reported[category])return
        val slot=slots.getValue(types.getValue(category))
        if(slot.wanted?.category!=category)return
        if(slot.wanted===slot.installed)forward(data,category,format)
        else slot.pending=Block(data.copyOf(),format,nanoTime())
    }

    @Synchronized fun microphoneWanted()=!closed && microphone

    @Synchronized fun <T:AutoCloseable> start(
        scope:CoroutineScope,open:suspend (Int,PcmFormat,()->Boolean)->T,attach:suspend (T)->Unit,
        retire:suspend (T)->Unit,onError:(Int,Exception)->Unit
    ){
        check(!started && !closed)
        started=true
        for(slot in slots.values)scope.launch {
            var attempted:Request?=null
            var stream:T?=null
            try{
                for(signal in slot.changes){
                    if(synchronized(this@HostAudioFollower){attempted===slot.wanted || slot.awaitingOwner!=null})continue
                    val old=stream
                    if(old!=null){
                        stream=null
                        try{retire(old)} // Includes the receiver's TEARDOWN acknowledgment.
                        catch(t:CancellationException){throw t}
                        catch(t:Exception){onError(requireNotNull(attempted).category,t);break}
                    }
                    val (target,format)=synchronized(this@HostAudioFollower){
                        val target=slot.wanted?.takeUnless{closed}
                        target to target?.let{formats[it.category]}
                    }
                    attempted=target
                    if(target==null)continue
                    val beforeOpen=synchronized(this@HostAudioFollower){ownerReturns}
                    try{
                        val current={synchronized(this@HostAudioFollower){!closed && slot.wanted===target}}
                        val new=open(target.category,requireNotNull(format),current)
                        stream=new
                        if(current()){
                            attach(new)
                            synchronized(this@HostAudioFollower){
                                if(!closed && slot.wanted===target){
                                    slot.installed=target
                                    slot.pending?.takeIf{nanoTime()-it.time<=100_000_000L}
                                        ?.let{forward(it.data,target.category,it.format)}
                                    slot.pending=null
                                }
                            }
                        }
                    }catch(t:CancellationException){throw t}
                    catch(t:MainAudioOwnership.ReceiverHeld){
                        // No wire SETUP was sent. Wake only for a real return, even if it raced open().
                        synchronized(this@HostAudioFollower){
                            if(!closed && slot.wanted===target){
                                attempted=null
                                if(beforeOpen!=ownerReturns)slot.changes.trySend(Unit) else slot.awaitingOwner=target
                            }
                        }
                    }
                    catch(t:Exception){
                        if(synchronized(this@HostAudioFollower){slot.wanted===target})onError(target.category,t)
                        val failed=stream
                        if(failed!=null){
                            stream=null
                            try{retire(failed)}
                            catch(e:CancellationException){throw e}
                            catch(e:Exception){onError(target.category,e);break}
                        }
                    }
                }
            }finally{stream?.close()}
        }
    }
    @Synchronized override fun close(){
        closed=true
        slots.values.forEach{it.wanted=null;it.pending=null;it.changes.cancel()}
    }
}
