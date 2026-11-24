package io.github.iamr0s.carvex.carplay.core
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ScreenResourceModesTest {
    @Test fun navigationChangesOnlyTheGuidanceOwner(){
        val m=ScreenResourceModes()
        m.audio(true)
        val before=m.params()
        m.navigationActive=true
        val active=m.params()
        assertEquals(before["resources"],active["resources"])
        val apps=active["appStates"] as List<*>
        assertEquals((before["appStates"] as List<*>).take(2),apps.take(2))
        assertEquals(mapOf("appStateID" to 3,"entity" to 1),apps.last())
        m.navigationActive=false
        assertEquals(before,m.params())
    }
    private fun request(type:Int,extra:Map<String,Any?> = emptyMap())=mapOf("resources" to listOf(mapOf("resourceID" to 1,"transferType" to type)+extra))
    @Test fun borrowedScreenRetainsPermanentOwnerAndRestores(){
        val m=ScreenResourceModes()
        m.commit(requireNotNull(m.propose(request(3))))
        assertEquals(ScreenResourceModes.State(2,1,true),m.state)
        assertNull(m.propose(request(3)))
        m.commit(requireNotNull(m.propose(request(4))))
        assertEquals(ScreenResourceModes.State(),m.state)
        m.commit(requireNotNull(m.propose(request(1))))
        assertEquals(ScreenResourceModes.State(2,2),m.state)
        m.commit(requireNotNull(m.propose(request(2))))
        assertEquals(ScreenResourceModes.State(),m.state)
    }
    @Test fun unrecoveredConditionsAndOtherResourcesDoNotMutateState(){
        val m=ScreenResourceModes()
        for(key in listOf("transferPriority","takeConstraint","borrowConstraint","unborrowConstraint","borrowID"))
            assertNull(m.propose(request(1,mapOf(key to 1))))
        assertNotNull(m.propose(mapOf("resources" to listOf(mapOf("resourceID" to 2,"transferType" to 1)))))
        assertNull(m.propose(request(1)+mapOf("appStates" to listOf(mapOf("appStateID" to 1,"state" to 1)))))
        assertNull(m.propose(mapOf("resources" to listOf(mapOf("resourceID" to 1,"transferType" to 1.5)))))
        assertEquals(ScreenResourceModes.State(),m.state)
    }
    @Test fun postReplyHookRunsAfterEventResponseWasWritten(){
        val inbound=ByteArrayOutputStream()
        RtspWire.write(inbound,"POST /command RTSP/1.0",mapOf("CSeq" to "9"),Plist.encode(mapOf("type" to "changeModes")))
        RtspWire.write(inbound,"RTSP/1.0 200 OK",mapOf("CSeq" to "1"))
        val outbound=ByteArrayOutputStream()
        val client=RtspClient(ByteArrayInputStream(inbound.toByteArray()),outbound){200 to Plist.encode(mapOf("status" to 0))}
        var called=false
        client.afterEventReply={_,_,_->
            val written=ByteArrayInputStream(outbound.toByteArray())
            assertEquals("POST /feedback RTSP/1.0",RtspWire.read(written).first)
            val reply=RtspWire.read(written)
            assertEquals(200,reply.status);assertEquals("9",reply.headers["cseq"])
            called=true
        }
        client.request("POST","/feedback")
        assertTrue(called)
    }
}
