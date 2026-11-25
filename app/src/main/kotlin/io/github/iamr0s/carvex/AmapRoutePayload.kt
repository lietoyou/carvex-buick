package io.github.iamr0s.carvex

import io.github.iamr0s.carvex.session.RouteTotals
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Per listener: only navigation business 113, route progress (type 4) feeds the footer. */
internal class AmapRoutePayload {
    private data class Parts(val size:Int,val chunks:Array<ByteArray?>,val started:Long,var bytes:Int=0)
    private val pending=mutableMapOf<String,Parts>()

    fun read(raw:String,epochSeconds:Long,elapsedMs:Long):RouteTotals? {
        if(raw.length>MAX)return null
        val root=JSONObject(raw)
        val message=when(root.optString("type")){
            "begin_transfer","chunk_data","end_transfer"->assemble(root,elapsedMs)?.let(::JSONObject)?:return null
            else->root
        }
        val biz=envelope(message)?:return null
        if(biz.optInt("bizType")!=113)return null
        val items=when(val data=biz.opt("datas")){
            is JSONArray->data
            is String->JSONArray(data)
            else->return null
        }
        for(i in items.length()-1 downTo 0){
            val item=items.optJSONObject(i)?:continue
            if(item.optInt("type")!=4)continue
            val info=asObject(item.opt("data"))?:continue
            fun number(key:String)=info.opt(key)?.toString()?.toLongOrNull()?.takeIf{it in 0..0xffffffffL}
            val meters=number("routeRemainDist")
            val seconds=number("routeRemainTime")
            if(meters!=null || seconds!=null)return RouteTotals(meters,seconds,seconds?.plus(epochSeconds))
        }
        return null
    }

    private fun assemble(packet:JSONObject,now:Long):String? {
        pending.entries.removeAll{now-it.value.started>10_000}
        val id=packet.optString("transferId").takeIf{it.length in 1..128}?:return null
        when(packet.getString("type")){
            "begin_transfer"->{
                pending.remove(id)
                val size=packet.optInt("totalSize",packet.optInt("total_size",-1))
                val n=packet.optInt("totalChunks")
                if(pending.size<2 && size in 1..MAX && n in 1..128)pending[id]=Parts(size,arrayOfNulls(n),now)
            }
            "chunk_data"->{
                val t=pending[id]?:return null
                val i=packet.optInt("chunkIndex",-1)
                if(i !in t.chunks.indices)return null
                val bytes=decode64(packet.getString("data"))
                val old=t.chunks[i]
                if(old!=null){if(!old.contentEquals(bytes))pending.remove(id);return null}
                if(bytes.size>t.size-t.bytes){pending.remove(id);return null}
                t.chunks[i]=bytes;t.bytes+=bytes.size
            }
            "end_transfer"->{
                val t=pending.remove(id)?:return null
                if(packet.optString("status")!="success" || t.bytes!=t.size || t.chunks.any{it==null})return null
                val out=java.io.ByteArrayOutputStream(t.size)
                t.chunks.forEach{out.write(it!!)}
                return out.toString("UTF-8")
            }
        }
        return null
    }

    private fun envelope(root:JSONObject):JSONObject? {
        var obj=root
        repeat(4){
            if(obj.has("bizType"))return obj
            val inner=if(obj.optBoolean("encrypted"))obj.opt("content")
                else obj.opt("datas")?:obj.opt("content")?:obj.opt("data")
            obj=asObject(inner)?:if(inner is String)JSONObject(openEnvelope(inner)) else return null
        }
        return obj.takeIf{it.has("bizType")}
    }
    private fun asObject(value:Any?)=when(value){
        is JSONObject->value
        is String->if(value.trimStart().startsWith("{"))JSONObject(value) else null
        else->null
    }
    private fun decode64(value:String)=Base64.getDecoder().decode(value.filterNot{it.isWhitespace()})
    private fun openEnvelope(text:String):String {
        val buffer=ByteBuffer.wrap(decode64(text))
        val aad=ByteArray(buffer.int.also{require(it in 1..99)}).also{buffer.get(it)}
        val key=ByteArray(buffer.int.also{require(it==16||it==24||it==32)}).also{buffer.get(it)}
        try{
            val iv=ByteArray(12).also{buffer.get(it)}
            require(buffer.remaining()>=16)
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,iv))
            cipher.updateAAD(aad)
            return cipher.doFinal(buffer.array(),buffer.position(),buffer.remaining()).toString(Charsets.UTF_8)
        }finally{key.fill(0)}
    }
    companion object { const val MAX=4*1024*1024 }
}
