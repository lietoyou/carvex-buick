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
class MainAudioOwnership(private val log:(String)->Unit,private val announceLoan:suspend (Boolean)->Boolean,
    private val announceHold:suspend (Boolean)->Boolean) {
    constructor(log:(String)->Unit,announceHold:suspend (Boolean)->Boolean):this(log,{false},announceHold)
    enum class State { UNKNOWN,OURS,THEIRS }
    class ReceiverHeld:IllegalStateException("Main audio is owned by the receiver; new main SETUP suppressed")
    private var state=State.UNKNOWN
    private var announced=false
    private var receiverVersion=0L
    private var pendingVersion:Long?=null
    private var takeConstraint:Int?=null
    private var borrowConstraint:Int?=null
    private var borrowed=false
    private var userPlay=false
    @Synchronized fun canReevaluateMedia()=state==State.OURS || (state==State.THEIRS && (takeConstraint==100 || borrowConstraint==100))
    @Synchronized fun pendingStillCurrent()=pendingVersion==receiverVersion
    @Synchronized fun musicKey(play:Boolean):Boolean {
        userPlay=play && state==State.THEIRS && takeConstraint==500
        return userPlay
    }

    @Synchronized fun state():State=state
    /** True while our own hold is announced and accepted, so a second announcement is not sent. */
    @Synchronized fun ownHoldAccepted():Boolean=announced
    @Synchronized fun selectableMediaVersion():Long? =
        receiverVersion.takeIf { state==State.THEIRS && !borrowed && (takeConstraint==100 || takeConstraint==500) }

    /** Diagnostic only: no timeout/retry or ownership change is introduced here. */
    private suspend fun announceObserved(phone:Boolean,loan:Boolean=false):Boolean {
        val began=System.nanoTime()
        val mode=if(loan){if(phone)"borrow-after-HFP" else "return-loan"}else "permanent"
        log("MainAudio transition phase=begin phone=$phone mode=$mode monoNs=$began owner="+state().name.lowercase())
        try{
            val accepted=if(loan)announceLoan(phone) else announceHold(phone)
            log("MainAudio transition phase=end phone=$phone accepted=$accepted mode=$mode elapsedMs="+
                (System.nanoTime()-began)/1_000_000)
            return accepted
        }catch(t:Throwable){
            log("MainAudio transition phase=failed phone=$phone mode=$mode elapsedMs="+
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
    @Synchronized fun receiverDeclared(receiverOwns:Boolean,mediaTakeConstraint:Int?=null,mediaBorrowConstraint:Int?=null){
        receiverVersion++
        takeConstraint=mediaTakeConstraint
        borrowConstraint=mediaBorrowConstraint
        borrowed=false
        userPlay=false
        val next=if(receiverOwns)State.THEIRS else State.OURS
        announced=!receiverOwns
        if(state!=next){
            // The receiver's declaration is authoritative: a hold of ours it just took over is gone.
            state=next
            log("MainAudio owner="+next.name.lowercase()+" receiverDeclared="+receiverOwns)
        }
    }
    /** Settle ownership before a main stream is set up: throws instead of opening a second main stream. */
    suspend fun takeOwn(mediaStart:Boolean=false,postHfpResume:Boolean=false,selectionVersion:Long?=null){
        var loan=false
        val version=synchronized(this){
            if(state==State.OURS && announced)return
            if(selectionVersion!=null && selectionVersion!=selectableMediaVersion())throw ReceiverHeld()
            if(borrowed)throw ReceiverHeld() // Returning a loan wasn't confirmed; wait for the receiver.
            if(state==State.THEIRS){
                val allowed=mediaStart && (takeConstraint==100 || (takeConstraint==500 && (userPlay || selectionVersion!=null)))
                loan=!allowed && mediaStart && postHfpResume && borrowConstraint==100
                if(!allowed && !loan){
                    log("MainAudio SETUP deferred: receiver holds main audio; take=$takeConstraint borrow=$borrowConstraint postHfpResume=$postHfpResume")
                    throw ReceiverHeld()
                }
                if(!loan)log("MainAudio media take admitted constraint=$takeConstraint explicitPlay=$userPlay nowPlayingSelected=${selectionVersion!=null}")
            }
            userPlay=false
            receiverVersion.also{pendingVersion=it}
        }
        val accepted=try{announceObserved(true,loan)}finally{synchronized(this){pendingVersion=null}}
        synchronized(this){
            if(receiverVersion!=version){
                if(state==State.OURS)return
                throw ReceiverHeld()
            }
            if(!accepted && loan)throw ReceiverHeld()
            if(!accepted)throw IllegalStateException("Main audio ownership announcement was rejected")
            borrowed=loan
            state=State.OURS;announced=true;log("MainAudio owner=ours; accepted hold="+if(loan)"temporary" else "permanent")
        }
    }
    suspend fun lastStreamClosed(hostMediaStopped:Boolean){
        // Withdrawing host PCM retires the stream, not the negotiated main-audio resource.
        if(hostMediaStopped && !synchronized(this){borrowed})log("MainAudio host media STOP; preserving negotiated owner="+state().name.lowercase())
        else releaseOwn()
    }
    /** Drop our hold on main audio; ownership goes back to unknown for the next attempt. */
    suspend fun releaseOwn(){
        val (version,loan)=synchronized(this){
            if(!announced)return
            pendingVersion=receiverVersion;announced=false;state=State.UNKNOWN;log("MainAudio owner=unknown; own hold released")
            receiverVersion to borrowed
        }
        try{
            val accepted=announceObserved(false,loan)
            synchronized(this){
                if(receiverVersion==version){
                    if(loan){
                        check(accepted){"Main audio loan return not acknowledged"}
                        borrowed=false;state=State.THEIRS
                        log("MainAudio loan returned; permanent owner=receiver")
                    }else if(!accepted)log("MainAudio release not acknowledged")
                }
            }
        }
        finally{synchronized(this){pendingVersion=null}}
    }
    /** Categories 1 and 3 send only while we hold main audio; unknown and receiver-held both withhold. */
    @Synchronized fun allowsMainSend():Boolean=state==State.OURS
}
