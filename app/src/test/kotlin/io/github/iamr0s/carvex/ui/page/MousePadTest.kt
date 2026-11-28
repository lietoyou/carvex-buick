package io.github.iamr0s.carvex.ui.page

import io.github.iamr0s.carvex.sessioncore.PadPoint
import io.github.iamr0s.carvex.sessioncore.CursorSpace
import org.junit.Assert.*
import org.junit.Test

class MousePadTest {
    private val pad = MousePad(5f, 500, CursorSpace(100f, 100f))

    @Test fun tapDoesNotWarpToTheFingerOrClickTwice() {
        pad.down(80f, 20f, 0)
        pad.move(82f, 22f)
        assertTrue(pad.up(60))
        assertEquals(PadPoint(0, .5f, .5f), pad.point)
        assertFalse(pad.up(61))
    }

    @Test fun slidesCarryAcrossLiftsAndReturningToTheStartIsStillNotAClick() {
        val pad = MousePad(5f, 500, CursorSpace(100f, 200f))
        pad.down(10f, 10f, 0)
        pad.move(35f, 60f)
        assertEquals(PadPoint(0, .75f, .75f), pad.point)
        assertFalse(pad.up(30))
        pad.down(90f, 100f, 80)
        pad.move(65f, 50f)
        assertEquals(PadPoint(0, .5f, .5f), pad.point)
        pad.move(90f, 100f)
        assertFalse(pad.up(120))
    }

    @Test fun edgesClampAndMovingBackIsImmediate() {
        pad.down(0f, 0f, 0)
        pad.move(120f, -200f)
        assertEquals(PadPoint(0, 1f, 0f), pad.point)
        pad.move(95f, -175f)
        assertEquals(PadPoint(0, .75f, .25f), pad.point)
    }

    @Test fun cancelledMultiFingerAndLongPressNeverClick() {
        pad.down(0f, 0f, 0)
        pad.cancel()
        pad.move(100f, 100f)
        assertFalse(pad.up(50))
        assertEquals(PadPoint(0, .5f, .5f), pad.point)
        pad.down(80f, 15f, 60)
        assertFalse(pad.up(560))
    }

    @Test fun thirtyDegreeStrokePreservesAngleAndDistanceOnReceiver() {
        val space = CursorSpace(1534.7f, 459f)
        val pad = MousePad(5f, 500, space)
        pad.down(10f, 30f, 0)
        for (i in 1..10) pad.move(10f + 8.660254f * i, 30f + 5f * i)
        val dx = ((pad.point.x - .5f) * space.spanX).toDouble()
        val dy = ((pad.point.y - .5f) * space.spanY).toDouble()
        assertEquals(30.0, Math.toDegrees(kotlin.math.atan2(dy, dx)), .001)
        assertEquals(100.0, kotlin.math.hypot(dx, dy), .001)
    }
}
