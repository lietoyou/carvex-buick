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
class ScreenResourceModes {
    data class State(val owner:Int=1,val permanent:Int=1,val borrowed:Boolean=false,
        val audioOwner:Int=2,val audioPermanent:Int=2,val audioBorrowed:Boolean=false)
    var state=State();private set
    var navigationActive=false
    fun audio(phone:Boolean){state=state.copy(audioOwner=if(phone)1 else 2,audioPermanent=if(phone)1 else 2,audioBorrowed=false)}
    fun requestedResource(params:Map<*,*>):Int? {
        val entry=((params["resources"] as? List<*>)?.singleOrNull() as? Map<*,*>)?:return null
        val value=entry["resourceID"] as? Number?:return null
        val number=value.toDouble()
        return value.toInt().takeIf{number.isFinite()&&number==it.toDouble()&&it in 1..2}
    }
    fun propose(params:Map<*,*>):State? {
        if(params.keys.any{it !in setOf("resources","appStates")})return null
        val apps=params["appStates"]
        if(apps!=null&&(apps !is List<*>||apps.isNotEmpty()))return null
        val requests=params["resources"] as? List<*>?:return null
        if(requests.size!=1)return null
        val r=requests.single() as? Map<*,*>?:return null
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
    fun commit(next:State){state=next}
    fun params(value:State=state):Map<String,Any?> = mapOf(
        "resources" to listOf(
            mapOf("resourceID" to 1,"entity" to value.owner,"permanentEntity" to value.permanent),
            mapOf("resourceID" to 2,"entity" to value.audioOwner,"permanentEntity" to value.audioPermanent)
        ),
        "appStates" to listOf(mapOf("appStateID" to 1,"entity" to 0,"speechMode" to -1),mapOf("appStateID" to 2,"entity" to 0),mapOf("appStateID" to 3,"entity" to if(navigationActive)1 else 0))
    )
}
