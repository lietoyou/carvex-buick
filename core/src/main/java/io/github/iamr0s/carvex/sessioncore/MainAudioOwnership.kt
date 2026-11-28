package io.github.iamr0s.carvex.sessioncore
/** Who owns the CarPlay main audio stream, as far as this session can tell.
 *
 * The receiver may take main audio for itself (its own prompt, its own media) and says so through the
 * changeModes/audioOwner resource handshake. Until ownership is actually settled the state stays
 * UNKNOWN and main output is withheld: sending main audio while the car also owns the stream produces
 * two overlapping main streams, which is heard as doubled, level-jumping audio while the log
 * afterwards shows nothing unusual.
 *
 * UNKNOWN is never left by waiting. It ends when one of these is true:
 *  - the receiver advertises no type-100 main audio stream at all (OURS), or
 *  - we announced our own hold over the control session and it was accepted (OURS), or
 *  - the receiver declared ownership in changeModes (OURS/THEIRS).
 *
 * [log] is the session log. [announceHold] performs the modesChanged round trip and reports whether
 * it was accepted; it may throw, because an unreachable control session is not an ownership decision.
 */
class MainAudioOwnership(private val log:(String)->Unit,private val announceHold:suspend (Boolean)->Boolean) {
    enum class State { UNKNOWN,OURS,THEIRS }
    class ReceiverHeld:IllegalStateException("Main audio is owned by the receiver; new main SETUP suppressed")
    private var state=State.UNKNOWN
    private var announced=false
    private var receiverVersion=0L
    private var pendingVersion:Long?=null
    private var takeConstraint:Int?=null
    private var userPlay=false
    @Synchronized fun canReevaluateMedia()=state==State.OURS || (state==State.THEIRS && takeConstraint==100)
    @Synchronized fun pendingStillCurrent()=pendingVersion==receiverVersion
    @Synchronized fun musicKey(play:Boolean):Boolean {
        userPlay=play && state==State.THEIRS && takeConstraint==500
        return userPlay
    }

    @Synchronized fun state():State=state
    /** True while our own hold is announced and accepted, so a second announcement is not sent. */
    @Synchronized fun ownHoldAccepted():Boolean=announced

    /** Diagnostic only: no timeout/retry or ownership change is introduced here. */
    private suspend fun announceObserved(phone:Boolean):Boolean {
        val began=System.nanoTime()
        log("MainAudio transition phase=begin phone=$phone monoNs=$began owner="+state().name.lowercase())
        try{
            val accepted=announceHold(phone)
            log("MainAudio transition phase=end phone=$phone accepted=$accepted elapsedMs="+
                (System.nanoTime()-began)/1_000_000)
            return accepted
        }catch(t:Throwable){
            log("MainAudio transition phase=failed phone=$phone elapsedMs="+
                (System.nanoTime()-began)/1_000_000+" error="+t.javaClass.simpleName)
            throw t
        }
    }

    /** The receiver said whether it advertises a main audio stream (type 100) in its /info. */
    @Synchronized fun receiverAdvertised(mainStreamAdvertised:Boolean){
        if(!mainStreamAdvertised&&state==State.UNKNOWN){
            state=State.OURS
            log("MainAudio owner=ours; receiver advertises no main audio stream")
        }
    }
    /** changeModes declared who owns the main audio resource; audioOwner==1 means the phone (us). */
    @Synchronized fun receiverDeclared(receiverOwns:Boolean,mediaTakeConstraint:Int?=null){
        receiverVersion++
        takeConstraint=mediaTakeConstraint
        userPlay=false
        val next=if(receiverOwns)State.THEIRS else State.OURS
        if(state!=next){
            // The receiver's declaration is authoritative: a hold of ours it just took over is gone.
            announced=!receiverOwns
            state=next
            log("MainAudio owner="+next.name.lowercase()+" receiverDeclared="+receiverOwns)
        }
    }
    /** Settle ownership before a main stream is set up: throws instead of opening a second main stream. */
    suspend fun takeOwn(mediaStart:Boolean=false){
        val version=synchronized(this){
            if(state==State.OURS && announced)return
            if(state==State.THEIRS){
                val allowed=mediaStart && (takeConstraint==100 || (takeConstraint==500 && userPlay))
                if(!allowed){log("MainAudio SETUP deferred: receiver holds main audio; take=$takeConstraint");throw ReceiverHeld()}
                log("MainAudio media take admitted constraint=$takeConstraint explicitPlay=$userPlay")
            }
            userPlay=false
            receiverVersion.also{pendingVersion=it}
        }
        val accepted=try{announceObserved(true)}finally{synchronized(this){pendingVersion=null}}
        synchronized(this){
            if(receiverVersion!=version){
                if(state==State.OURS)return
                throw ReceiverHeld()
            }
            if(!accepted)throw IllegalStateException("Main audio ownership announcement was rejected")
            state=State.OURS;announced=true;log("MainAudio owner=ours; own hold announced and accepted")
        }
    }
    suspend fun lastStreamClosed(hostMediaStopped:Boolean){
        // Withdrawing host PCM retires the stream, not the negotiated main-audio resource.
        if(hostMediaStopped)log("MainAudio host media STOP; preserving negotiated owner="+state().name.lowercase())
        else releaseOwn()
    }
    /** Drop our hold on main audio; ownership goes back to unknown for the next attempt. */
    suspend fun releaseOwn(){
        synchronized(this){
            if(!announced)return
            pendingVersion=receiverVersion;announced=false;state=State.UNKNOWN;log("MainAudio owner=unknown; own hold released")
        }
        try{if(!announceObserved(false))log("MainAudio release not acknowledged")}
        finally{synchronized(this){pendingVersion=null}}
    }
    /** Categories 1 and 3 send only while we hold main audio; unknown and receiver-held both withhold. */
    @Synchronized fun allowsMainSend():Boolean=state==State.OURS
}
