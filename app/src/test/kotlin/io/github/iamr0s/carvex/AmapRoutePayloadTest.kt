package io.github.iamr0s.carvex

import io.github.iamr0s.carvex.session.RouteTotals
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class AmapRoutePayloadTest {
    private fun sample(type:Int=4,biz:Int=113,body:String="""{"segmentRemainDist":40,"routeTotalDist":5000,"routeRemainDist":3100,"routeRemainTime":300}""")=
        JSONObject().put("bizType",biz).put("datas",JSONArray().put(JSONObject().put("type",type).put("data",body)).toString()).toString()
    @Test fun acceptsRouteOnlyAndAnchorsArrivalAtReceipt(){
        val parser=AmapRoutePayload()
        assertEquals(RouteTotals(3100,300,1300),parser.read(sample(),1000,0))
        assertNull(parser.read(sample(type=16),1000,0));assertNull(parser.read(sample(biz=100),1000,0))
        assertNull(parser.read(sample(body="""{"segmentRemainDist":40,"routeTotalDist":5000}"""),1000,0))
        assertEquals(RouteTotals(0,0,1000),parser.read(sample(body="""{"routeRemainDist":0,"routeRemainTime":0}"""),1000,0))
    }
    @Test fun readsAuthenticatedEnvelopeAndReassembledTransfers(){
        val key=ByteArray(16);val iv=ByteArray(12);val aad=byteArrayOf(1)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,iv));cipher.updateAAD(aad)
        val bytes=cipher.doFinal(JSONObject().put("data",sample()).toString().toByteArray())
        val packet=ByteBuffer.allocate(8+aad.size+key.size+iv.size+bytes.size)
            .putInt(aad.size).put(aad).putInt(key.size).put(key).put(iv).put(bytes).array()
        val wrapped=JSONObject().put("encrypted",true).put("content",Base64.getEncoder().encodeToString(packet)).toString()
        val payload=AmapRoutePayload()
        fun chunk(type:String)=JSONObject().put("type",type).put("transferId","t")
        val encoded=wrapped.toByteArray()
        assertNull(payload.read(chunk("begin_transfer").put("totalSize",encoded.size).put("totalChunks",1).toString(),1,0))
        assertNull(payload.read(chunk("chunk_data").put("chunkIndex",0).put("data",Base64.getEncoder().encodeToString(encoded)).toString(),2,20))
        assertEquals(RouteTotals(3100,300,303),payload.read(chunk("end_transfer").put("status","success").toString(),3,30))
    }
}
