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
    private val nanoTime:()->Long=System::nanoTime,
    private val firstMediaPcm:(PcmFormat,Int)->Unit={_,_->},
    private val recoveryLog:(String)->Unit={}
):AutoCloseable {
    private class Request(val category:Int,val postCallLoan:Boolean=false){
        var sawNonzero=false
        var mediaReady:(()->Boolean)?=null
        var repaired=false
    }
    private data class Block(val data:ByteArray,val format:PcmFormat,val time:Long)
    private class Slot {
        val changes=Channel<Unit>(Channel.CONFLATED)
        var hostCategory:Int?=null
        var wanted:Request?=null
        var installed:Request?=null
        var awaitingOwner:Request?=null
        var repair:Request?=null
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
    private var handsFreeBusy=false
    private var receiverHoldsMain=false
    private var interruptedMusic=false
    /** 自上次播放以来出现过通话：不要求通话那一刻音乐还挂着，否则“先停音乐再打电话”永远不恢复。 */
    private var callSeen=false
    private var hostPlaying=false
    private var observedCall=false
    private var phoneActive=false
    private var closed=false
    private var started=false
    private var ownerReturns=0L

    @Synchronized fun receiverMainAudio(held:Boolean){
        if(closed)return
        if(held && !handsFreeBusy && !phoneActive)interruptedMusic=false
        if(receiverHoldsMain!=held){
            receiverHoldsMain=held
            recoveryLog("MainAudio receiver ${if(held)"take" else "return"}; host category=${slots.getValue(types.getValue(1)).hostCategory}")
        }
        update(1,allowLoan=false)
        if(held)return
        ownerReturns++
        for(slot in slots.values)if(slot.awaitingOwner!=null && slot.awaitingOwner===slot.wanted){
            slot.awaitingOwner=null
            slot.changes.trySend(Unit)
        }
    }

    private fun wanted(category:Int):Boolean {
        if(category==1 && handsFreeBusy){
            val slot=slots.getValue(types.getValue(1))
            // SCO blocks new music, not an already attached stream. Its STOP still belongs to the host.
            return reported[1] && slot.installed?.category==1 && slot.installed===slot.wanted
        }
        return reported[category] || category==3 && microphone
    }
    @Synchronized fun handsFreeAudio(busy:Boolean){
        if(closed || busy==handsFreeBusy)return
        if(busy){
            interruptedMusic=slots.getValue(types.getValue(1)).installed?.category==1
            observedCall=phoneActive
            callSeen=true
        }
        handsFreeBusy=busy
        if(!busy && !observedCall)interruptedMusic=false
        update(1)
    }
    @Synchronized fun phoneCall(active:Boolean){
        phoneActive=active
        if(active)callSeen=true
        if(active && handsFreeBusy)observedCall=true
        if(active && slots.getValue(types.getValue(1)).wanted?.postCallLoan==true)update(1,allowLoan=false)
    }
    private fun update(category:Int,allowLoan:Boolean?=null){
        val type=types.getValue(category)
        val slot=slots.getValue(type)
        val previous=slot.wanted?.category
        // Overlapping callbacks don't confer priority: retain the incumbent until its host STOP.
        slot.hostCategory=slot.hostCategory?.takeIf(::wanted) ?: types.keys.firstOrNull{types[it]==type && wanted(it)}
        val loan=receiverHoldsMain && slot.hostCategory==1 && !handsFreeBusy && !phoneActive &&
            (allowLoan?: (slot.wanted?.postCallLoan==true))
        val next=slot.hostCategory.takeUnless{receiverHoldsMain && type==musicRoute.route.type && !loan}
        if(previous==next)return
        slot.wanted=next?.let{Request(it,loan)}
        slot.installed=null
        slot.awaitingOwner=null
        slot.repair=null
        slot.pending=null
        slot.changes.trySend(Unit)
    }
    @Synchronized fun state(category:Int,state:Int){
        if(closed || category !in types || state !in 0..1)return
        reported[category]=state==1
        if(category==1 && state==0 && !handsFreeBusy && !phoneActive)interruptedMusic=false
        if(category==1){
            val rising=state==1 && !hostPlaying
            hostPlaying=state==1
            if(rising)resumeAfterCall()
        }
        val slot=slots.getValue(types.getValue(category))
        if(state==0 && slot.wanted?.category==category)slot.pending=null
        update(category)
    }
    @Synchronized fun wake(state:Int){
        if(closed || state !in 0..1)return
        microphone=state==1
        update(3)
    }
    /** 通话结束后宿主重新开始播放：车机可能还攥着主音频，试一次把它要回来（失败就按借用条件走）。 */
    private fun resumeAfterCall(){
        if(closed || !started || !callSeen)return
        if(!receiverHoldsMain || handsFreeBusy || phoneActive)return
        val slot=slots.getValue(types.getValue(1))
        if(slot.hostCategory!=1)return
        callSeen=false
        recoveryLog("MainAudio resume after call; receiver holds main, attempting reclaim")
        update(1,allowLoan=true)
    }
    @Synchronized fun pcm(data:ByteArray,category:Int,format:PcmFormat,nonzero:Boolean=data.any{it!=0.toByte()}){
        if(closed || category !in types || !format.accepts(data.size))return
        formats[category]=format
        // PCM carries samples, not lifecycle: neither an early nor a late block opens a stream.
        if(!reported[category])return
        val slot=slots.getValue(types.getValue(category))
        if(category==1 && nonzero && (interruptedMusic || callSeen) && (observedCall || callSeen) && !handsFreeBusy && !phoneActive){
            interruptedMusic=false;callSeen=false
            if(receiverHoldsMain && slot.hostCategory==1){
                recoveryLog("MainAudio post-call media resumed with nonzero PCM; checking receiver loan terms")
                update(1,allowLoan=true)
            }
        }
        val target=slot.wanted?.takeIf{it.category==category}?:return
        if(category==1 && !target.sawNonzero && nonzero){
            target.sawNonzero=true
            firstMediaPcm(format,data.size)
        }
        if(category==1 && nonzero && !handsFreeBusy && slot.installed===target && !target.repaired &&
            target.mediaReady?.invoke()==false){
            target.repaired=true
            slot.installed=null
            slot.repair=target
            recoveryLog("MainAudio auto-repair: host music PCM active, installed sender closed; awaiting old TEARDOWN before SETUP")
            slot.changes.trySend(Unit)
        }
        if(slot.wanted===slot.installed)forward(data,category,format)
        else slot.pending=Block(data.copyOf(),format,nanoTime())
    }

    @Synchronized fun microphoneWanted()=!closed && !receiverHoldsMain && microphone

    @Synchronized fun <T:AutoCloseable> start(
        scope:CoroutineScope,open:suspend (Int,PcmFormat,()->Boolean,Boolean)->T,attach:suspend (T)->Unit,
        retire:suspend (stream:T,hostStopped:Boolean)->Unit,onError:(Int,Exception)->Unit,
        mediaReady:(T)->Boolean={true}
    ){
        check(!started && !closed)
        started=true
        for(slot in slots.values)scope.launch {
            var attempted:Request?=null
            var stream:T?=null
            try{
                for(signal in slot.changes){
                    val repairing=synchronized(this@HostAudioFollower){
                        val repair=slot.repair!=null && slot.repair===slot.wanted
                        if(!repair && (attempted===slot.wanted || slot.awaitingOwner!=null))return@synchronized null
                        slot.repair=null
                        repair
                    }?:continue
                    val old=stream
                    if(old!=null){
                        stream=null
                        val hostStopped=synchronized(this@HostAudioFollower){!closed && !repairing}
                        try{retire(old,hostStopped)} // Includes the receiver's TEARDOWN acknowledgment.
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
                        val new=open(target.category,requireNotNull(format),current,target.postCallLoan)
                        stream=new
                        if(current()){
                            attach(new)
                            synchronized(this@HostAudioFollower){
                                if(!closed && slot.wanted===target){
                                    slot.installed=target
                                    if(target.category==1)target.mediaReady={mediaReady(new)}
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
                            try{retire(failed,false)}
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
