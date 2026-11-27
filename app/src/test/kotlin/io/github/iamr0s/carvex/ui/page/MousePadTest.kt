package io.github.iamr0s.carvex.ui.page

import io.github.iamr0s.carvex.sessioncore.PadPoint
import org.junit.Assert.*
import org.junit.Test

class MousePadTest {
    private val pad = MousePad(5f, 500)

    @Test fun tapDoesNotWarpToTheFingerOrClickTwice() {
        pad.down(80f, 20f, 0)
        pad.move(82f, 22f, 101, 101)
        assertTrue(pad.up(60))
        assertEquals(PadPoint(0, .5f, .5f), pad.point)
        assertFalse(pad.up(61))
    }

    @Test fun slidesCarryAcrossLiftsAndReturningToTheStartIsStillNotAClick() {
        pad.down(10f, 10f, 0)
        pad.move(35f, 60f, 101, 201)
        assertEquals(PadPoint(0, .75f, .75f), pad.point)
        assertFalse(pad.up(30))
        pad.down(90f, 100f, 80)
        pad.move(65f, 50f, 101, 201)
        assertEquals(PadPoint(0, .5f, .5f), pad.point)
        pad.move(90f, 100f, 101, 201)
        assertFalse(pad.up(120))
    }

    @Test fun edgesClampAndMovingBackIsImmediate() {
        pad.down(0f, 0f, 0)
        pad.move(120f, -200f, 101, 101)
        assertEquals(PadPoint(0, 1f, 0f), pad.point)
        pad.move(95f, -175f, 101, 101)
        assertEquals(PadPoint(0, .75f, .25f), pad.point)
    }

    @Test fun cancelledMultiFingerAndLongPressNeverClick() {
        pad.down(0f, 0f, 0)
        pad.cancel()
        pad.move(100f, 100f, 101, 101)
        assertFalse(pad.up(50))
        assertEquals(PadPoint(0, .5f, .5f), pad.point)
        pad.down(80f, 15f, 60)
        assertFalse(pad.up(560))
    }
}
