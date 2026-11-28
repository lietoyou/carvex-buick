package io.github.iamr0s.carvex.sessioncore

import android.view.MotionEvent

enum class RemoteButton { HOME, PREVIOUS, PLAY_PAUSE, NEXT, BACK }

/** Normalized CarWith content coordinates, with the origin at top left. */
data class PadPoint(val id: Int, val x: Float, val y: Float) {
    companion object {
        fun fraction(pixel: Float, extent: Int): Float =
            if (extent <= 1) 0f else (pixel / (extent - 1)).coerceIn(0f, 1f)
    }
}

data class PadTouch(val action: Int, val down: Long, val at: Long, val points: List<PadPoint>) {
    val masked get() = action and MotionEvent.ACTION_MASK

    companion object {
        fun from(event: MotionEvent, width: Int, height: Int) =
            PadTouch(event.action, event.downTime, event.eventTime, List(event.pointerCount) { i ->
                PadPoint(event.getPointerId(i), PadPoint.fraction(event.getX(i), width),
                    PadPoint.fraction(event.getY(i), height))
            })
    }
}

/** Non-blocking UI handle tied to one foreground remote page and one projection attempt. */
interface ProjectionRemote : AutoCloseable {
    val cursorSpace: CursorSpace?
    fun cursor(point: PadPoint?)
    fun tapCursor(point: PadPoint, at: Long)
    fun touch(frame: PadTouch)
    fun press(button: RemoteButton)
}

/** Distance between the first and last CarWith pixel centers, in receiver display pixels. */
data class CursorSpace(val spanX: Float, val spanY: Float) {
    init { require(spanX.isFinite() && spanY.isFinite() && spanX > 0 && spanY > 0) }
}
