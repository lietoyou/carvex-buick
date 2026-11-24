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
        val v=CastViewport()
        assertEquals(0,v.bottom)
        fun map(x:Float,y:Float)=v.map(TouchSample(true,x,y),3082,814)
        assertEquals(TouchSample(true,0f,0f),map(340f,94f))
        assertEquals(TouchSample(true,2399f,719f),map(2739f,813f))
        assertNull(map(2740f,813f));assertNull(map(0f,0f))
        val scaled=requireNotNull(v.map(TouchSample(false,1971f/2,519f/2),1972,520))
        assertEquals(1200.5f,scaled.x,0.01f);assertEquals(312.5f,scaled.y,0.01f);assertFalse(scaled.pressed)
    }
    @Test fun rejectsInvalidRectAndSupportsFullCanvas(){
        assertThrows(IllegalArgumentException::class.java){CastViewport(left=684)}
        assertThrows(IllegalArgumentException::class.java){CastViewport(top=95)}
        val v=CastViewport(1280,720,1280,720,0,0)
        assertEquals(TouchSample(false,1279f,719f),v.map(TouchSample(false,639f,359f),640,360))
    }
    @Test fun subscriptionEndAndSyntheticEventsCannotResurrectCard(){
        val h=HostGuidance()
        val ids=listOf(0,2,5)
        val states=mutableListOf<Int>();val types=mutableListOf<Int>()
        fun flush(target:List<Int>?)=h.flush(target,{f->states+=f.first{it.first==1}.second.single().toInt();true},
            {f->types+=f.first{it.first==3}.second.single().toInt();true})
        h.hud(1,true,500,40,2,"road");assertFalse(h.active)
        h.hud(1,false,500,40,2,"road");flush(null);assertTrue(states.isEmpty())
        flush(ids);flush(ids)
        assertEquals(listOf(1,1),states);assertEquals(listOf(50,50),types)
        h.hud(3,true,0,0,0,null);assertTrue(h.active)
        flush(null);flush(ids)
        assertEquals(4,types.size)
        h.hud(3,false,0,0,0,null);h.hud(1,true,500,40,2,"late")
        flush(ids);flush(ids);assertFalse(h.active)
        assertEquals(listOf(1,1,1,1,0,0),states)
        assertEquals(0,HostGuidance.turnType(257))
    }
    @Test fun retriesFailedManeuverAndPublishesChangedRoad(){
        val h=HostGuidance();val ids=listOf(1);var maneuvers=0
        fun flush()=h.flush(ids,{true},{++maneuvers>1})
        h.hud(1,false,100,10,23,"A");flush();flush();flush()
        assertEquals(2,maneuvers)
        h.hud(1,false,80,8,23,"B");flush()
        assertEquals(3,maneuvers)
    }
    @Test fun endsAnAcceptedRouteEvenWhenManeuverWasRejected(){
        val guidance=HostGuidance()
        val ids=listOf(7)
        val states=mutableListOf<Int>()
        fun flush()=guidance.flush(ids,{fields->states+=fields.first{it.first==1}.second.single().toInt();true},{false})
        guidance.hud(1,false,200,12,4,"A");flush();flush()
        guidance.hud(3,false,0,0,0,null);flush();flush()
        assertEquals(listOf(1,0),states)
    }
}
