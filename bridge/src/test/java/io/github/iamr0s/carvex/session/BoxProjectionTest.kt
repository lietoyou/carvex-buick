package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.TouchSample
import io.github.iamr0s.carvex.sessioncore.SessionState
import io.github.iamr0s.carvex.sessioncore.Stage
import org.junit.Assert.*
import org.junit.Test

class BoxProjectionTest {
    @Test fun audioSetupCannotHideTheWaitForHostOrItsFirstPicture(){
        for(stage in listOf(Stage.WAIT_FRAME,Stage.STREAMING)){
            val video=SessionState(stage=stage,detail="video progress")
            assertSame(video,video.enterPhase(Stage.SETUP))
        }
        assertEquals(Stage.SETUP,SessionState(stage=Stage.PAIR).enterPhase(Stage.SETUP).stage)
    }
    @Test fun templateTouchInvertsViewportAndRejectsMargins(){
        val v=CastViewport(3082,814,2400,720,340,0)
        assertEquals(0,v.bottom)
        fun map(x:Float,y:Float)=v.map(TouchSample(true,x,y),3082,814)
        assertEquals(TouchSample(true,0f,0f),map(340f,94f))
        assertEquals(TouchSample(true,2399f,719f),map(2739f,813f))
        assertNull(map(2740f,813f));assertNull(map(0f,0f))
        val scaled=requireNotNull(v.map(TouchSample(false,1971f/2,519f/2),1972,520))
        assertEquals(1200.5f,scaled.x,0.01f);assertEquals(312.5f,scaled.y,0.01f);assertFalse(scaled.pressed)
    }
    @Test fun rejectsInvalidRectAndSupportsFullCanvas(){
        assertThrows(IllegalArgumentException::class.java){CastViewport(3082,814,2400,720,684,0)}
        assertThrows(IllegalArgumentException::class.java){CastViewport(3082,814,2400,720,340,95)}
        val v=CastViewport(1280,720,1280,720,0,0)
        assertEquals(TouchSample(false,1279f,719f),v.map(TouchSample(false,639f,359f),640,360))
    }
    @Test fun automaticAndPartialLayoutsResolveAfreshPerDisplay(){
        fun CanvasLayout.at(w:Int,h:Int)=resolve(CanvasSize(w,h),{true}){fail(it)}
        val auto=CanvasLayout()
        assertEquals(CastViewport(1920,720,1920,720,0,0),auto.at(1920,720))
        assertEquals(CastViewport(1440,540,1440,540,0,0),auto.at(1440,540))
        assertEquals(CastViewport(1920,720,1280,480,31,17),
            CanvasLayout(content=CanvasSize(1280,480),left=31,bottom=17).at(1920,720))
        assertEquals(CastViewport(1920,720,1280,480,31,17),
            CanvasLayout(canvas=CanvasSize(1920,720),left=31,bottom=17).at(1280,480))
    }
    @Test fun customLayoutOnSmallerReceiverOrUnsupportedEncoderStillComposesReceiverSize(){
        val screen=CanvasSize(1280,720)
        val full=CastViewport(1280,720,1280,720,0,0)
        for(layout in listOf(CanvasLayout(content=CanvasSize(1440,720)),CanvasLayout(canvas=CanvasSize(1920,1080)))){
            var logged=false
            assertEquals(full,layout.resolve(screen,{false}){logged=true})
            assertTrue(logged)
        }
    }
    @Test fun bottomLeftPlacementAndAndroidTouchAgreeAtAllEdges(){
        val v=CastViewport(1920,1080,1280,720,151,81)
        fun at(x:Int,y:Int)=v.map(TouchSample(true,x.toFloat(),y.toFloat()),1920,1080)
        assertEquals(TouchSample(true,0f,0f),at(151,279))
        assertEquals(TouchSample(true,1279f,719f),at(1430,998))
        assertNull(at(151,278));assertNull(at(1430,999))
        assertNull(at(150,279));assertNull(at(1431,998))
    }
    @Test fun subscriptionEndAndSyntheticEventsCannotResurrectCard(){
        val h=HostGuidance()
        val ids=listOf(0,2,5)
        val states=mutableListOf<Int>();val types=mutableListOf<Int>()
        fun flush(target:List<Int>?)=h.flush(target,{f->states+=f.first{it.first==1}.second.single().toInt();true},
            {f->types+=f.first{it.first==3}.second.single().toInt();true})
        h.hud(1,true,40,2,"road");assertFalse(h.active)
        h.hud(1,false,40,2,"road");flush(null);assertTrue(states.isEmpty())
        flush(ids);flush(ids)
        assertEquals(listOf(1,1),states);assertEquals(listOf(50,50),types)
        h.hud(3,true,0,0,null);assertTrue(h.active)
        flush(null);flush(ids)
        assertEquals(4,types.size)
        h.hud(3,false,0,0,null);h.hud(1,true,40,2,"late")
        h.hud(2,false,40,2,"late update")
        flush(ids);flush(ids);assertFalse(h.active)
        assertEquals(listOf(1,1,1,1,0,0),states)
        assertEquals(0,HostGuidance.turnType(257))
    }
    @Test fun retriesFailedManeuverAndPublishesChangedRoad(){
        val h=HostGuidance();val ids=listOf(1);var maneuvers=0
        fun flush()=h.flush(ids,{true},{++maneuvers>1})
        h.hud(1,false,10,23,"A");flush();flush();flush()
        assertEquals(2,maneuvers)
        h.hud(1,false,8,23,"B");flush()
        assertEquals(3,maneuvers)
    }
    @Test fun hudWakesWithoutFeedbackAndDistanceAloneRefreshesBothComponents(){
        var wakes=0
        val h=HostGuidance{wakes++};val ids=listOf(1,2)
        val routes=mutableListOf<Int>();val turns=mutableListOf<Int>()
        fun flush()=h.flush(ids,{routes+=java.nio.ByteBuffer.wrap(it.toMap().getValue(10)).int;true},
            {turns+=java.nio.ByteBuffer.wrap(it.toMap().getValue(5)).int;true})
        h.hud(1,false,100,3,"A");assertEquals(1,wakes);flush()
        h.hud(2,false,80,3,"A");assertEquals(2,wakes);flush()
        h.hud(2,false,80,3,"A");h.hud(2,true,60,3,"A");assertEquals(2,wakes);flush()
        assertEquals(listOf(100,100,80,80),routes);assertEquals(routes,turns)
    }
    @Test fun endsAnAcceptedRouteEvenWhenManeuverWasRejected(){
        val guidance=HostGuidance()
        val ids=listOf(7)
        val states=mutableListOf<Int>()
        fun flush()=guidance.flush(ids,{fields->states+=fields.first{it.first==1}.second.single().toInt();true},{false})
        guidance.hud(1,false,12,4,"A");flush();flush()
        guidance.hud(3,false,0,0,null);flush();flush()
        assertEquals(listOf(1,0),states)
    }
    @Test fun independentFooterAndLiveSwitchDoNotResurrectOldRoute(){
        val h=HostGuidance();val ids=listOf(2);var turns=0
        val sent=mutableListOf<Map<Int,ByteArray>>()
        fun flush()=h.flush(ids,{sent+=it.toMap();true},{turns++;true})
        val subscriptions=mutableListOf<(RouteTotals)->Unit>();var closed=0
        val source=GuidanceSource{sink->subscriptions+=sink;AutoCloseable{closed++}}
        h.hud(1,false,40,2,"B");source.sync(h);assertTrue(flush())
        assertFalse(sent.last().keys.any{it in 3..7});assertEquals(1,turns)
        val progress=RouteTotals(12000,600,1700000600)
        subscriptions.single()(progress);assertTrue(flush())
        val footer=sent.last()
        assertEquals(12000,java.nio.ByteBuffer.wrap(footer.getValue(7)).int)
        assertEquals(40,java.nio.ByteBuffer.wrap(footer.getValue(10)).int)
        assertEquals(600L,java.nio.ByteBuffer.wrap(footer.getValue(6)).long)
        assertEquals(1700000600L,java.nio.ByteBuffer.wrap(footer.getValue(5)).long)
        assertEquals(1,turns)
        h.setEnabled(false);source.sync(h);assertFalse(flush());assertEquals(1,closed)
        assertEquals(0,sent.last().getValue(1).single().toInt())
        val count=sent.size;subscriptions.first()(progress);assertFalse(flush());assertEquals(count,sent.size)
        h.hud(2,false,22,2,"C");h.setEnabled(true);source.sync(h);assertTrue(flush())
        subscriptions.first()(progress);flush();assertFalse(sent.last().containsKey(7))
        subscriptions.last()(progress);flush();assertTrue(sent.last().containsKey(7))
        h.hud(3,false,0,0,null);h.hud(1,false,90,4,"D");source.sync(h)
        assertFalse(flush());assertTrue(flush());assertFalse(sent.last().containsKey(7))
        source.close();assertEquals(3,closed);source.sync(h);assertEquals(3,subscriptions.size)
    }
    @Test fun navigationModeEndsEvenIfTheDisplayNeedsAnotherClear(){
        val h=HostGuidance();val ids=listOf(1)
        h.hud(2,false,12,2,"A");assertTrue(h.flush(ids,{true},{true}))
        h.setEnabled(false)
        assertFalse(h.flush(ids,{false},{fail("unexpected maneuver");false}))
        var clears=0
        assertFalse(h.flush(ids,{clears++;true},{false}))
        assertFalse(h.flush(ids,{clears++;true},{false}))
        assertEquals(1,clears)
    }
}
