package io.github.iamr0s.carvex.ui.page

import io.github.iamr0s.carvex.sessioncore.PadPoint
import io.github.iamr0s.carvex.sessioncore.CursorSpace

/** Tracks relative movement. A new contact never relocates the cursor to the finger. */
internal class MousePad(private val slop: Float, private val longPressMs: Long, private val space: CursorSpace) {
    var point = PadPoint(0, .5f, .5f)
        private set
    private var downAt: Long? = null
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false

    fun down(x: Float, y: Float, at: Long) {
        downAt = at
        lastX = x
        lastY = y
        moved = false
    }

    fun move(x: Float, y: Float) {
        if (downAt == null) return
        val dx = x - lastX
        val dy = y - lastY
        if (!moved && dx * dx + dy * dy <= slop * slop) return
        moved = true
        point = point.copy(x = (point.x + dx / space.spanX).coerceIn(0f, 1f),
            y = (point.y + dy / space.spanY).coerceIn(0f, 1f))
        lastX = x
        lastY = y
    }

    fun up(at: Long): Boolean {
        val start = downAt ?: return false
        cancel()
        return !moved && at - start in 0 until longPressMs
    }

    fun cancel() { downAt = null }
}
