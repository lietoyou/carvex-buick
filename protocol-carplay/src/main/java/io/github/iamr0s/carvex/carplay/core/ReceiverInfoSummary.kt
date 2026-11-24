package io.github.iamr0s.carvex.carplay.core

import io.github.iamr0s.carvex.sessioncore.ReceiverInfo

/** Snapshot only the bounded, non-identifying capability fields used by Devices. */
internal fun receiverInfoSummary(info:Map<String,Any?>, audio:List<AudioCapabilities.Entry>, selected:Int?):ReceiverInfo {
    fun count(key:String)=(info[key] as? List<*>)?.size
    fun version(key:String):String? {
        val raw=info[key]
        val value=when(raw){is Number->raw.toString(); is String->raw; else->return null}
        return value.takeIf{it.length in 1..32 && it.all{c->c in '0'..'9' || c=='.'}}
    }
    fun dimension(value:Any?)=(value as? Number)?.let {
        val n=it.toInt()
        n.takeIf{n>=0 && n.toDouble()==it.toDouble()}
    }
    val displays=(info["displays"] as? List<*>).orEmpty().take(16).map{
        val d=it as? Map<*,*>
        ReceiverInfo.Display(dimension(d?.get("widthPixels")),dimension(d?.get("heightPixels")),dimension(d?.get("maxFPS")))
    }
    val formats=audio.take(16).map{
        val purpose=it.audioType?.takeIf{p->p.length in 1..40 && p.all{c->c in 'a'..'z'||c in 'A'..'Z'||c in '0'..'9'||c=='-'}}
        ReceiverInfo.Audio(it.streamType,purpose,it.inputMask,it.outputMask)
    }
    return ReceiverInfo(version("protocolVersion"),version("sourceVersion"),(info["features"] as? Number)?.toLong(),
        count("displays"),displays,selected,count("audioFormats"),formats,count("hidDevices"),count("audioLatencies"))
}
