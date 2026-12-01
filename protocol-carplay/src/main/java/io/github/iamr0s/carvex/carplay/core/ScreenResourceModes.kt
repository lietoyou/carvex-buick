package io.github.iamr0s.carvex.carplay.core

/** RTSP 200 acknowledges delivery; only a committed change has a state snapshot to publish. */
internal fun modesNotificationAfterReply(request:RtspMessage,status:Int,body:ByteArray):Map<String,Any?>? {
    if(status!=200||body.isEmpty()||Plist.dictionary(request.body)["type"]!="changeModes")return null
    val reply=Plist.dictionary(body)
    if(reply["status"]!=0L)return null
    val params=reply["params"] as? Map<*,*>?:return null
    if(params["resources"] !is List<*>||params["appStates"] !is List<*>)return null
    return mapOf("type" to "modesChanged","params" to params)
}

/** Capability-driven subset for MainScreen(1) and MainAudio(2). Unknown constraints remain rejected. */
class ScreenResourceModes(private val modes3B:Boolean=false) {
    data class Conditions(val take:Int=100,val borrow:Int=100,val unborrow:Int=100,
        val loans:List<String> = emptyList(),val borrowDeclared:Boolean=false)
    data class State(val owner:Int=1,val permanent:Int=1,val borrowed:Boolean=false,
        val audioOwner:Int=2,val audioPermanent:Int=2,val audioBorrowed:Boolean=false,
        val screenTerms:Conditions=Conditions(),val audioTerms:Conditions=Conditions(),val accessoryCall:Boolean=false)
    var state=State();private set
    var navigationActive=false
    var controllerCall=false
    private fun phoneEntity(value:State)=when {
        controllerCall -> 1
        value.accessoryCall -> 2
        else -> 0
    }
    val phoneCallEntity:Int get()=phoneEntity(state)
    fun audioState(phone:Boolean,loan:Boolean=false):State? {
        val entity=if(phone)1 else 2
        if(!loan)return state.copy(audioOwner=entity,audioPermanent=entity,audioBorrowed=false,audioTerms=Conditions())
        if(!modes3B || state.audioPermanent!=2 || state.audioTerms.loans.isNotEmpty())return null
        if(phone && (state.audioOwner!=2 || state.audioBorrowed || !state.audioTerms.borrowDeclared || state.audioTerms.borrow!=100))return null
        if(!phone && (state.audioOwner!=1 || !state.audioBorrowed))return null
        return state.copy(audioOwner=entity,audioBorrowed=phone)
    }
    fun audio(phone:Boolean){commit(requireNotNull(audioState(phone)))}
    fun requestedResource(params:Map<*,*>):Int? {
        val entry=((params["resources"] as? List<*>)?.singleOrNull() as? Map<*,*>)?:return null
        val value=entry["resourceID"] as? Number?:return null
        val number=value.toDouble()
        return value.toInt().takeIf{number.isFinite()&&number==it.toDouble()&&it in 1..2}
    }
    fun propose(params:Map<*,*>):State? {
        if(!modes3B&&params.keys.any{it !in setOf("resources","appStates")})return null
        val apps=params["appStates"]
        if(apps!=null&&apps !is List<*>)return null
        if(apps is List<*> && apps.isNotEmpty()){
            val call=apps.singleOrNull() as? Map<*,*> ?: return null
            if(call["appStateID"] !in listOf(2,2L) || call.keys!=setOf("appStateID","state"))return null
            val active=call["state"] as? Boolean ?: return null
            val resources=params["resources"]
            val base=if("resources" !in params||(resources is List<*> && resources.isEmpty()))state
                else proposeResource(params)?:return null
            return base.copy(accessoryCall=active)
        }
        return proposeResource(params)
    }
    private fun proposeResource(params:Map<*,*>):State? {
        val requests=params["resources"] as? List<*>?:return null
        if(requests.size!=1)return null
        val r=requests.single() as? Map<*,*>?:return null
        if(modes3B)return proposeModes3(r)
        if(r.keys!=setOf("resourceID","transferType"))return null
        fun integer(v:Any?):Int? {val n=v as? Number?:return null;val d=n.toDouble();if(!d.isFinite()||d!=n.toInt().toDouble())return null;return n.toInt()}
        val resource=integer(r["resourceID"])?:return null;val transfer=integer(r["transferType"])?:return null
        if(resource==1)return when(transfer){
            1->if(state.borrowed)null else state.copy(owner=2,permanent=2,borrowed=false)
            2->if(state.borrowed)null else state.copy(owner=1,permanent=1,borrowed=false)
            3->if(state.borrowed||state.owner!=1)null else state.copy(owner=2,borrowed=true)
            4->if(!state.borrowed)null else state.copy(owner=state.permanent,borrowed=false)
            else->null
        }
        if(resource==2)return when(transfer){
            1->if(state.audioBorrowed)null else state.copy(audioOwner=2,audioPermanent=2,audioBorrowed=false)
            2->if(state.audioBorrowed)null else state.copy(audioOwner=1,audioPermanent=1,audioBorrowed=false)
            3->if(state.audioBorrowed||state.audioOwner!=1)null else state.copy(audioOwner=2,audioBorrowed=true)
            4->if(!state.audioBorrowed)null else state.copy(audioOwner=state.audioPermanent,audioBorrowed=false)
            else->null
        }
        return null
    }
    fun restoredScreen():State=if(state.borrowed)state else state.copy(owner=1,permanent=1,screenTerms=Conditions())
    /** SessionModes' resource transfer rules. Work on a copy until the host admits the change. */
    private fun proposeModes3(r:Map<*,*>):State?{
        fun int(key:String,default:Int=-1):Int{
            if(key !in r)return default
            val v=r[key]
            if(v !is Byte&&v !is Short&&v !is Int&&v !is Long)return -1
            val n=(v as Number).toLong();return if(n in 0..Int.MAX_VALUE.toLong())n.toInt() else -1
        }
        val resource=int("resourceID");if(resource !in 1..2)return null
        val screen=resource==1
        val permanent=if(screen)state.permanent else state.audioPermanent
        val terms=if(screen)state.screenTerms else state.audioTerms
        val priority=int("transferPriority",100)
        val take=int("takeConstraint",100);val borrow=int("borrowConstraint",100);val unborrow=int("unborrowConstraint",100)
        if(priority !in setOf(100,500)||listOf(take,borrow,unborrow).any{it !in setOf(100,500,1000)})return null
        val type=int("transferType")
        val loan=r["borrowID"] as? String;val release=r["unborrowID"] as? String
        if("borrowID" in r&&(!screen||type !in 3..4||loan!="backupCamera"))return null
        if("unborrowID" in r&&(!screen||type!=4||release!="backupCamera"))return null
        fun admitted(constraint:Int)=constraint!=1000&&priority>=constraint
        fun owners(current:Int,base:Int,c:Conditions):State=if(screen)
            state.copy(owner=current,permanent=base,borrowed=c.loans.isNotEmpty(),screenTerms=c)
        else state.copy(audioOwner=current,audioPermanent=base,audioBorrowed=c.loans.isNotEmpty(),audioTerms=c)
        return when(type){
            1->if(permanent==2||admitted(terms.take))owners(2,2,Conditions(take,borrow,borrowDeclared="borrowConstraint" in r)) else null
            2->if(permanent==2)owners(1,1,Conditions()) else null
            3->when{
                loan!=null&&loan in terms.loans->state
                terms.loans.isEmpty()&&((permanent==2&&loan==null)||!admitted(terms.borrow))->null
                else->owners(2,1,terms.copy(unborrow=if(terms.loans.isEmpty())unborrow else terms.unborrow,
                    loans=terms.loans+loan.orEmpty()))
            }
            4->{
                val key=release?:loan
                val index=if(key==null)terms.loans.lastIndexOf("") else terms.loans.indexOf(key)
                if(index<0)return null
                val rest=terms.loans.toMutableList().also{it.removeAt(index)}
                owners(if(rest.isEmpty())permanent else 2,permanent,
                    terms.copy(loans=rest,unborrow=if(rest.isEmpty())100 else terms.unborrow))
            }
            else->null
        }
    }
    fun commit(next:State){state=next}
    fun params(value:State=state):Map<String,Any?> = mapOf(
        "resources" to listOf(
            mapOf("resourceID" to 1,"entity" to value.owner,"permanentEntity" to value.permanent),
            mapOf("resourceID" to 2,"entity" to value.audioOwner,"permanentEntity" to value.audioPermanent)
        ),
        "appStates" to listOf(mapOf("appStateID" to 1,"entity" to 0,"speechMode" to -1),mapOf("appStateID" to 2,"entity" to phoneEntity(value)),mapOf("appStateID" to 3,"entity" to if(navigationActive)1 else 0))
    )

    /** A queued resource acknowledgment can predate hangup. Retain its resource snapshot. */
    fun currentCallIn(notification:Map<String,Any?>):Map<String,Any?> {
        val params=notification.getValue("params") as Map<*,*>
        val apps=params["appStates"] as List<*>
        val updated=apps.map { item ->
            if(item is Map<*,*> && (item["appStateID"] as? Number)?.toInt()==2)
                item + ("entity" to phoneCallEntity)
            else item
        }
        return notification+("params" to (params+("appStates" to updated)))
    }
}
