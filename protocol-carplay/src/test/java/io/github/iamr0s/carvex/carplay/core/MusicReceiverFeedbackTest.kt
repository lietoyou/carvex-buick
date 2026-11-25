package io.github.iamr0s.carvex.carplay.core

import org.junit.Assert.*
import org.junit.Test

class MusicReceiverFeedbackTest {
    private val id=-1360L
    private fun stream(sample:Any?,type:Int=102,connection:Long=id)=mapOf(
        "type" to type,"streamConnectionID" to connection,"sampleTime" to sample)
    private fun reply(vararg stream:Map<String,Any?>)=Plist.encode(mapOf("streams" to stream.toList()))

    @Test fun followsOnlyTheActiveStreamAndDoesNotCallTheFirstZeroProgress(){
        val feedback=MusicReceiverFeedback(id)
        fun state(sample:Any?)=feedback.observe(reply(stream(5000,100),stream(7000,connection=id+1),stream(sample)))
        assertTrue(state(0)!!.contains("state=first sampleTime=0"))
        assertTrue(state(0)!!.contains("state=unchanged"))
        assertTrue(state(96432.0)!!.contains("state=advancing"))
        assertNull(state(193200))
        assertTrue(state(0)!!.contains("state=backward"))
        assertTrue(feedback.observe(reply(stream(100,connection=id+1)))!!.contains("state=no-unique-match"))
        assertTrue(state(197000)!!.contains("state=first"))
    }

    @Test fun emptyMissingDuplicateOrMalformedFeedbackNeverReportsProgress(){
        val feedback=MusicReceiverFeedback(id)
        assertTrue(feedback.observe(byteArrayOf())!!.contains("state=empty"))
        assertTrue(feedback.observe(byteArrayOf(1,2,3))!!.contains("state=no-stream-list"))
        assertTrue(feedback.observe(ByteArray(65537))!!.contains("state=oversize"))
        assertTrue(feedback.observe(reply(stream(10),stream(20)))!!.contains("state=no-unique-match"))
        for(value in listOf(null,"30",0.5,-1L,Double.NaN)){
            val msg=MusicReceiverFeedback(id).observe(reply(stream(value)))!!
            assertTrue(msg.contains("state=no-sample"))
        }
    }
}
