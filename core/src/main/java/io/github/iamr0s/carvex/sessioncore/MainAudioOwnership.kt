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
    private val announceHold:suspend (Boolean)->Boolean,
    /** 通话结束后的"重新声明"：与会话开始时同一条快照（主音频属于手机），不是借用。
     *  车机可以拒绝；拒绝不是错误，调用方随后退回借用。 */
    private val announceReclaim:suspend (Boolean)->Boolean=announceHold) {
    constructor(log:(String)->Unit,announceHold:suspend (Boolean)->Boolean):this(log,{false},announceHold)
    enum class State { UNKNOWN,OURS,THEIRS }
    class ReceiverHeld:IllegalStateException("Main audio is owned by the receiver; new main SETUP suppressed")
    private var state=State.UNKNOWN
    private var announced=false
    private var borrowed=false
    private var receiverVersion=0L
    private var pendingVersion:Long?=null
    private var streamEpoch=0L
    @Synchronized fun streamEpoch()=streamEpoch
    @Synchronized fun pendingStillCurrent()=pendingVersion==receiverVersion

    @Synchronized fun state():State=state
    /** True while our own hold is announced and accepted, so a second announcement is not sent. */
    @Synchronized fun ownHoldAccepted():Boolean=announced

    /** Diagnostic only: no timeout/retry or ownership change is introduced here. */
    private suspend fun announceObserved(phone:Boolean,loan:Boolean=false,reclaim:Boolean=false):Boolean {
        val began=System.nanoTime()
        val mode=if(reclaim)"post-call-reclaim" else if(loan)"post-call-loan" else "permanent"
        log("MainAudio transition phase=begin phone=$phone mode=$mode monoNs=$began owner="+state().name.lowercase())
        try{
            val accepted=when{
                reclaim->announceReclaim(phone)
                loan->announceLoan(phone)
                else->announceHold(phone)
            }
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
    @Synchronized fun receiverDeclared(receiverOwns:Boolean){
        receiverVersion++
        borrowed=false
        if(receiverOwns && state!=State.THEIRS)streamEpoch++
        val next=if(receiverOwns)State.THEIRS else State.OURS
        announced=!receiverOwns
        if(state!=next){
            // The receiver's declaration is authoritative: a hold of ours it just took over is gone.
            state=next
            log("MainAudio owner="+next.name.lowercase()+" receiverDeclared="+receiverOwns)
        }
    }
    /** Settle ownership before a main stream is set up: throws instead of opening a second main stream. */
    suspend fun takeOwn(postCallLoan:Boolean=false){
        var loan=false
        var reclaim=false
        val version=synchronized(this){
            if(state==State.OURS && announced)return
            if(state==State.THEIRS){
                if(!postCallLoan){
                    log("MainAudio SETUP deferred until receiver returns ownership")
                    throw ReceiverHeld()
                }
                reclaim=true
            }
            receiverVersion.also{pendingVersion=it}
        }
        if(reclaim){
            // 真机上的 iPhone 不会"借"主音频：通话结束后它只是重新声明自己是媒体来源
            // （与会话开始时同一条快照），由车机决定是否接受。先走这条，才和车机兼容。
            val accepted=try{announceObserved(true,reclaim=true)}finally{synchronized(this){pendingVersion=null}}
            synchronized(this){
                if(receiverVersion!=version){
                    if(state==State.OURS)return
                    throw ReceiverHeld()
                }
                if(accepted){
                    borrowed=false;state=State.OURS;announced=true
                    log("MainAudio owner=ours; post-call reclaim accepted")
                    return
                }
                pendingVersion=receiverVersion
            }
            log("MainAudio post-call reclaim refused; retrying with a declared loan")
            loan=true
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
            state=State.OURS;announced=true;log("MainAudio owner=ours; accepted hold="+if(loan)"post-call-loan" else "permanent")
        }
    }
    suspend fun lastStreamClosed(hostMediaStopped:Boolean,epoch:Long=streamEpoch()){
        // Withdrawing host PCM retires the stream, not the negotiated main-audio resource.
        if(hostMediaStopped && !synchronized(this){borrowed})log("MainAudio host media STOP; preserving negotiated owner="+state().name.lowercase())
        else releaseOwn(epoch)
    }
    /** Drop our hold on main audio; ownership goes back to unknown for the next attempt. */
    suspend fun releaseOwn(epoch:Long=streamEpoch()){
        val loan=synchronized(this){
            if(!announced || epoch!=streamEpoch)return
            pendingVersion=receiverVersion;announced=false;state=State.UNKNOWN;log("MainAudio owner=unknown; own hold released")
            borrowed
        }
        try{
            val accepted=announceObserved(false,loan)
            synchronized(this){
                if(loan && pendingVersion==receiverVersion){
                    state=State.THEIRS
                    if(accepted)borrowed=false
                }
            }
            if(!accepted)log("MainAudio release not acknowledged")
        }
        finally{synchronized(this){
            if(loan && pendingVersion==receiverVersion)state=State.THEIRS
            pendingVersion=null
        }}
    }
    /** Categories 1 and 3 send only while we hold main audio; unknown and receiver-held both withhold. */
    @Synchronized fun allowsMainSend():Boolean=state==State.OURS
    @Synchronized fun allowsMainSend(epoch:Long):Boolean=state==State.OURS && epoch==streamEpoch
}
