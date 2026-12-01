package io.github.iamr0s.carvex.carplay.core
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ScreenResourceModesTest {
    private fun callRequest(active:Boolean)=mapOf("appStates" to listOf(mapOf("appStateID" to 2L,"state" to active)))

    @Test fun rejectedHangupCanBeSentOnceMoreAfterReceiverFeedback(){
        val delivery=PhoneCallPublication()
        delivery.responded(1,accepted=true,retryable=false)
        assertTrue(delivery.needsUpdate(0))
        delivery.responded(0,accepted=false,retryable=true)
        assertFalse(delivery.needsUpdate(0))
        assertTrue(delivery.receiverResponding())
        assertTrue(delivery.needsUpdate(0))
        delivery.responded(0,accepted=false,retryable=true)
        assertFalse(delivery.receiverResponding())
        assertFalse(delivery.needsUpdate(0))
        assertTrue(delivery.needsUpdate(1))
    }
    @Test fun controllerCallBeginsAndEndsIndependentlyOfAudioAndNavigation(){
        val modes=ScreenResourceModes(true)
        modes.navigationActive=true
        val idle=modes.params()
        modes.controllerCall=true
        val active=modes.params()
        assertEquals(idle["resources"],active["resources"])
        val apps=active["appStates"] as List<*>
        assertEquals(mapOf("appStateID" to 2,"entity" to 1),apps[1])
        assertEquals((idle["appStates"] as List<*>).filterIndexed{i,_-> i!=1},apps.filterIndexed{i,_-> i!=1})
        modes.controllerCall=false
        assertEquals(idle,modes.params())
    }

    @Test fun accessoryCallPersistsAcrossPhoneHangupUntilAccessoryClearsIt(){
        val modes=ScreenResourceModes(true)
        val original=modes.state
        modes.commit(requireNotNull(modes.propose(callRequest(true))))
        assertEquals(original.copy(accessoryCall=true),modes.state)
        assertEquals(2,modes.phoneCallEntity)
        modes.controllerCall=true
        assertEquals(1,modes.phoneCallEntity)
        modes.controllerCall=false
        assertEquals(2,modes.phoneCallEntity)
        modes.commit(requireNotNull(modes.propose(callRequest(false)+("resources" to emptyList<Any>()))))
        assertEquals(0,modes.phoneCallEntity)
        assertEquals(original,modes.state)
    }

    @Test fun combinedResourceAndPhoneRequestIsAtomicAndMusicTakeAloneIsNotACall(){
        val modes=ScreenResourceModes(true)
        val take=mapOf("resources" to listOf(mapOf("resourceID" to 2,"transferType" to 1)))
        modes.commit(requireNotNull(modes.propose(take)))
        assertEquals(0,modes.phoneCallEntity)
        assertNull(modes.propose(request(99)+callRequest(true)))
        assertNull(modes.propose(take+("appStates" to listOf(mapOf("appStateID" to 2,"state" to "true")))))
        assertFalse(modes.state.accessoryCall)
        val release=mapOf("resources" to listOf(mapOf("resourceID" to 2,"transferType" to 2)))
        modes.commit(requireNotNull(modes.propose(release+callRequest(true))))
        assertEquals(1,modes.state.audioOwner)
        assertEquals(2,modes.phoneCallEntity)
    }

    @Test fun queuedResourceReplyAfterHangupKeepsItsResourcesAndAdvertisesIdle(){
        val modes=ScreenResourceModes(true)
        modes.controllerCall=true
        val old=modes.params()
        val queued=Plist.dictionary(Plist.encode(mapOf("type" to "modesChanged","params" to old)))
        modes.audio(true)
        modes.controllerCall=false
        val sent=Plist.dictionary(Plist.encode(modes.currentCallIn(queued)))["params"] as Map<*,*>
        val previous=queued["params"] as Map<*,*>
        assertEquals(previous["resources"],sent["resources"])
        val apps=sent["appStates"] as List<*>
        assertEquals(0L,(apps[1] as Map<*,*>)["entity"])
        assertEquals((previous["appStates"] as List<*>).last(),apps.last())
    }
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

    @Test fun rejectedChangeCannotPublishModesEvenWhenRtspDeliverySucceeded(){
        val event=RtspMessage("POST /command RTSP/1.0",emptyMap(),Plist.encode(mapOf("type" to "changeModes")))
        val params=ScreenResourceModes().params()
        for(reply in listOf(mapOf("status" to 1),mapOf("status" to 1,"params" to params),
            mapOf("status" to 0),mapOf("status" to 0,"params" to emptyMap<String,Any?>()))) {
            assertNull(modesNotificationAfterReply(event,200,Plist.encode(reply)))
        }
    }

    @Test fun onlyASuccessfulChangePublishesTheExactSnapshotInItsReply(){
        val modes=ScreenResourceModes()
        modes.commit(requireNotNull(modes.propose(request(1))))
        val body=Plist.encode(mapOf("status" to 0,"params" to modes.params()))
        fun event(type:String)=RtspMessage("POST /command RTSP/1.0",emptyMap(),Plist.encode(mapOf("type" to type)))
        modes.audio(true) // Another resource can change before the post-reply hook runs.
        val expected=mapOf("type" to "modesChanged","params" to Plist.dictionary(body)["params"])
        assertEquals(expected,modesNotificationAfterReply(event("changeModes"),200,body))
        assertNull(modesNotificationAfterReply(event("changeModes"),400,body))
        assertNull(modesNotificationAfterReply(event("requestUI"),200,body))
    }
}
