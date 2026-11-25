package io.github.iamr0s.carvex.session

import org.junit.Assert.*
import org.junit.Test

class CanvasCadenceTest {
    @Test fun firstImageStartsClockAnd15FpsCanFeed60Submissions(){
        val clock=CanvasCadence(60)
        assertNull(clock.due(9_000))
        val base=1_000_000_000L
        val rendered=mutableListOf<Int>()
        var latest=-1
        for(ms in 0L until 1_000){
            val now=base+ms*1_000_000
            val input=(ms*15/1_000).toInt()
            if(input!=latest){latest=input;assertEquals(input==0,clock.start(now))}
            clock.due(now)?.let{rendered+=latest;assertTrue(clock.delayMsAfterDraw(now)>0)}
        }
        assertEquals((0..14).flatMap{n->List(4){n}},rendered)
    }

    @Test fun frozenImageRetainsFractionalCadenceAndPtsWithoutSourceCallbacks(){
        for(fps in listOf(24,59,73,120)){
            val clock=CanvasCadence(fps)
            val origin=6_000_000_001L
            var now=origin
            assertTrue(clock.start(now))
            repeat(fps*10+1){i->
                val expected=origin+(i*1_000_000_000L+fps-1)/fps
                assertEquals(expected,clock.due(now))
                assertNull(clock.due(now))
                now+=clock.delayMsAfterDraw(now)*1_000_000
            }
        }
    }

    @Test fun stalledDrawSkipsMissedSlotsWithoutBursting(){
        val clock=CanvasCadence(50)
        clock.start(0)
        assertEquals(0L,clock.due(0))
        assertEquals(10L,clock.delayMsAfterDraw(150_000_000))
        assertNull(clock.due(151_000_000))
        assertEquals(160_000_000L,clock.due(161_000_000))
        assertEquals(300_000_000L,clock.due(310_000_000))
        assertNull(clock.due(310_000_000))
    }
}
