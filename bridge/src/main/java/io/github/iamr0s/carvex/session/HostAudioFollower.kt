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
        /** 参考实现（carptocarl `AUDIO_REBUILD_DELAY_MS`）同样取 2.5 s：车机在为通话释放
         *  音频输出设备后，立刻重建流会和它抢设备；等它收干净再要，一次就成。
         *  没有这道间隔，每个 40 ms 的 PCM 块都会重发一次 changeModes。 */
        private const val RESUME_SPACING_NS=2_500_000_000L
        /** A receiver that keeps re-declaring ownership is not argued with forever. */
        private const val RESUME_ATTEMPTS=10
    }
    private val types=mapOf(1 to musicRoute.route.type,2 to CarPlayAudioPlan.alternate.type,3 to CarPlayAudioPlan.assistant.type)
    private val slots=types.values.associateWith{Slot()}
    private val reported=BooleanArray(4)
    private val formats=arrayOf(null,PcmFormat(48000,2),PcmFormat(24000,1),PcmFormat(24000,1))
    private var microphone=false
    private var handsFreeBusy=false
    /** Device-wide call presence, independent of whether its audio is routed to this car. */
    private var phoneActive=false
    private var receiverHoldsMain=false
    /** A call sequence is running (SCO and/or a device call). */
    private var callRunning=false
    /** Music was live when the call sequence started, so the call is what took it away. */
    private var callCutMusic=false
    /** A device call was confirmed inside this sequence; bare SCO (voice prompt) is not a call. */
    private var callHadPhone=false
    /** Music still owes a resume after the call. Survives host STOP/pause, a refused loan and
     *  any number of changeModes re-declarations; cleared only when main music is attached again. */
    private var callPending=false
    private var resumeAt=0L
    private var resumeAttempts=0
    private var hostStopped=false
    private var closed=false
    private var started=false
    private var ownerReturns=0L

    private val main get()=slots.getValue(types.getValue(1))
    private fun mainMusicLive()=main.installed?.category==1||reported[1]

    @Synchronized fun receiverMainAudio(held:Boolean){
        if(closed)return
        if(receiverHoldsMain!=held){
            receiverHoldsMain=held
            recoveryLog("MainAudio receiver ${if(held)"take" else "return"}; host category=${main.hostCategory}")
        }
        // Only a take that ends an established post-call stream settles the debt. The receiver also
        // re-declares ownership while the call is winding down; that must not cancel the resume.
        if(held&&!callRunning&&main.installed?.category==1)callPending=false
        if(!held){resumeAt=0L;resumeAttempts=0}
        update(1,allowLoan=if(held)false else null)
        if(held)return
        ownerReturns++
        for(slot in slots.values)if(slot.awaitingOwner!=null && slot.awaitingOwner===slot.wanted){
            slot.awaitingOwner=null
            slot.changes.trySend(Unit)
        }
    }

    private fun wanted(category:Int):Boolean {
        if(category==1 && (handsFreeBusy || phoneActive)){
            val slot=slots.getValue(types.getValue(1))
            // SCO blocks new music, not an already attached stream. Its STOP still belongs to the host.
            return reported[1] && slot.installed?.category==1 && slot.installed===slot.wanted
        }
        return reported[category] || category==3 && microphone
    }
    @Synchronized fun handsFreeAudio(busy:Boolean){
        if(closed || busy==handsFreeBusy)return
        handsFreeBusy=busy
        callEdge()
    }
    @Synchronized fun phoneCall(active:Boolean){
        if(closed || active==phoneActive)return
        phoneActive=active
        if(active)callHadPhone=true
        callEdge()
    }
    /** Both call signals are edges of one sequence: the resume is decided once it has fully ended. */
    private fun callEdge(){
        if(handsFreeBusy || phoneActive){
            if(!callRunning){
                callRunning=true
                callCutMusic=mainMusicLive()
                resumeAt=0L;resumeAttempts=0
                log("MainAudio call begin phone=$phoneActive sco=$handsFreeBusy musicLive=$callCutMusic")
            }
            if(phoneActive)callHadPhone=true
            update(1)
            return
        }
        val confirmed=callHadPhone
        val cut=callCutMusic||confirmed&&mainMusicLive()
        val began=callRunning
        callRunning=false;callHadPhone=false;callCutMusic=false
        if(confirmed&&cut)callPending=true
        if(began)log("MainAudio call end confirmed=$confirmed cut=$cut pending=$callPending receiverHolds=$receiverHoldsMain")
        // A receiver hold needs the loan path; everything else is ordinary demand and must still
        // be re-evaluated here, or a call without a receiver takeover would leave music silent.
        if(!(callPending&&reported[1]&&resumeAfterCall(force=true)))update(1)
    }
    /** Release the receiver hold with a post-call loan and re-arm the slot even when a previous
     *  loan was refused (the receiver keeps main audio without ever announcing a plain return).
     *  Reports whether it armed the slot. */
    private fun resumeAfterCall(force:Boolean):Boolean{
        if(closed || !callPending || callRunning)return false
        val slot=main
        if(slot.installed?.category==1 || !reported[1])return false
        // Nothing is held: ordinary demand rebuilds the stream, and a rejected SETUP must not be
        // retried from PCM. Only a receiver hold (the post-call case) needs this loan path.
        if(!receiverHoldsMain)return false
        if(resumeAttempts>=RESUME_ATTEMPTS){
            if(resumeAttempts==RESUME_ATTEMPTS){
                resumeAttempts++
                log("MainAudio post-call resume paused after $RESUME_ATTEMPTS attempts; waiting for a receiver return")
            }
            return false
        }
        val now=nanoTime()
        if(!force && resumeAt!=0L && now-resumeAt<RESUME_SPACING_NS)return false
        resumeAt=now;resumeAttempts++
        log("MainAudio post-call resume attempt=$resumeAttempts receiverHolds=$receiverHoldsMain "+
            "hostCategory=${slot.hostCategory}")
        update(1,allowLoan=true,rearm=true)
        return true
    }
    private fun log(message:String){recoveryLog(message)}
    private fun update(category:Int,allowLoan:Boolean?=null,rearm:Boolean=false){
        val type=types.getValue(category)
        val slot=slots.getValue(type)
        val previous=slot.wanted?.category
        // Overlapping callbacks don't confer priority: retain the incumbent until its host STOP.
        slot.hostCategory=slot.hostCategory?.takeIf(::wanted) ?: types.keys.firstOrNull{types[it]==type && wanted(it)}
        val loan=receiverHoldsMain && slot.hostCategory==1 && !handsFreeBusy && !phoneActive &&
            (allowLoan?: (slot.wanted?.postCallLoan==true || callPending))
        val next=slot.hostCategory.takeUnless{receiverHoldsMain && type==musicRoute.route.type && !loan}
        // A parked request keeps its object identity, so the worker treats it as already attempted.
        // Re-arming allocates a fresh Request: that is what lets a refused loan be retried.
        val reopened=rearm&&next!=null&&slot.installed==null
        if(previous==next&&!reopened)return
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
        val slot=slots.getValue(types.getValue(category))
        if(state==0 && slot.wanted?.category==category)slot.pending=null
        if(category==1){
            // A fresh host START is a new play event: it re-opens a resume that hit its attempt cap
            // (a user pause/resume after a call must not stay silent).
            if(state==0)hostStopped=true
            else if(hostStopped){hostStopped=false;resumeAttempts=0;resumeAt=0L}
        }
        update(category)
        // A host STOP during the call used to drop the resume for good. callPending now outlives it,
        // so both the START that follows the call and a later pause/resume can still re-arm music.
        if(category==1 && state==1)resumeAfterCall(force=false)
    }
    @Synchronized fun wake(state:Int){
        if(closed || state !in 0..1)return
        microphone=state==1
        update(3)
    }
    @Synchronized fun pcm(data:ByteArray,category:Int,format:PcmFormat,nonzero:Boolean=data.any{it!=0.toByte()}){
        if(closed || category !in types || !format.accepts(data.size))return
        formats[category]=format
        // PCM carries samples, not lifecycle: neither an early nor a late block opens a stream.
        if(!reported[category])return
        val slot=slots.getValue(types.getValue(category))
        // Music samples after the call are the strongest evidence that the host still wants main
        // audio; they re-arm a slot whose loan the receiver refused, without waiting for a return.
        if(category==1 && nonzero && callPending)resumeAfterCall(force=false)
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
                                    if(target.category==1){
                                        target.mediaReady={mediaReady(new)}
                                        // The debt is settled by a real stream, not by an announcement.
                                        if(callPending)log("MainAudio post-call music re-attached after $resumeAttempts resume attempt(s)")
                                        callPending=false;resumeAt=0L;resumeAttempts=0
                                    }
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
                                if(target.postCallLoan)
                                    log("MainAudio post-call loan not granted; retry on fresh host media (attempt=$resumeAttempts)")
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
