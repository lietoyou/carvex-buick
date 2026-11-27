package io.github.iamr0s.carvex.session

import android.view.InputDevice
import android.view.MotionEvent
import io.github.iamr0s.carvex.sessioncore.*
import kotlinx.coroutines.channels.Channel

internal sealed interface RemoteInput {
    data class Touch(val value: PadTouch) : RemoteInput
    data class Key(val value: RemoteButton) : RemoteInput
    data class Cursor(val point: PadPoint?) : RemoteInput
    data class Tap(val point: PadPoint, val at: Long) : RemoteInput
    data object Cancel : RemoteInput
}

/** One IO consumer per cast; the UI never waits for the host Binder. */
internal class RemoteMailbox(val sessionId: String, private val cursorAvailable: Boolean) : AutoCloseable {
    private val pending = ArrayDeque<RemoteInput>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var generation = 0L
    private var closed = false

    @Synchronized fun open(): ProjectionRemote? {
        if (closed) return null
        val token = ++generation
        reset()
        return object : ProjectionRemote {
            override val supportsCursor = cursorAvailable
            override fun cursor(point: PadPoint?) = offer(token, RemoteInput.Cursor(point))
            override fun tapCursor(point: PadPoint, at: Long) = offer(token, RemoteInput.Tap(point, at))
            override fun touch(frame: PadTouch) = offer(token, RemoteInput.Touch(frame))
            override fun press(button: RemoteButton) = offer(token, RemoteInput.Key(button))
            override fun close() = release(token)
        }
    }

    private fun reset() {
        pending.clear()
        pending.add(RemoteInput.Cancel)
        wake.trySend(Unit)
    }

    @Synchronized private fun offer(token: Long, input: RemoteInput) {
        if (closed || token != generation) return
        val tail = pending.lastOrNull()
        if (input is RemoteInput.Cursor && tail is RemoteInput.Cursor) pending.removeLast()
        if (input is RemoteInput.Touch && input.value.masked == MotionEvent.ACTION_MOVE &&
            tail is RemoteInput.Touch && tail.value.masked == MotionEvent.ACTION_MOVE && tail.value.down == input.value.down) {
            pending.removeLast()
        }
        // Under sustained overload cancel the gesture, never deliver an orphaned UP or a stuck DOWN.
        if (pending.size >= 64) reset()
        pending.add(input)
        wake.trySend(Unit)
    }

    @Synchronized private fun release(token: Long) {
        if (closed || generation != token) return
        generation++
        reset()
    }

    suspend fun consume(deliver: (RemoteInput) -> Unit) {
        for (signal in wake) {
            while (true) deliver(synchronized(this) { pending.removeFirstOrNull() } ?: break)
        }
    }

    @Synchronized override fun close() {
        closed = true
        pending.clear()
        wake.close()
    }
}

/** Mutated only under the same input lock as the vehicle touchscreen. */
internal class RemoteGesture {
    private var held: PadTouch? = null
    val active get() = held != null

    fun tap(point: PadPoint, at: Long, output: (PadTouch) -> Boolean) {
        val down = PadTouch(MotionEvent.ACTION_DOWN, at, at, listOf(point))
        send(down, output)
        send(down.copy(action = MotionEvent.ACTION_UP), output)
    }

    fun send(frame: PadTouch, output: (PadTouch) -> Boolean) {
        if (frame.masked == MotionEvent.ACTION_DOWN) {
            cancel(frame.at, output)
        } else if (held?.down != frame.down) return
        val accepted = output(frame)
        if (!accepted) {
            cancel(frame.at, output)
            return
        }
        held = when (frame.masked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> null
            MotionEvent.ACTION_POINTER_UP -> {
                val lifted = frame.action ushr MotionEvent.ACTION_POINTER_INDEX_SHIFT
                frame.copy(points = frame.points.filterIndexed { i, _ -> i != lifted })
            }
            else -> frame
        }
    }

    fun cancel(now: Long, output: (PadTouch) -> Boolean) {
        val last = held ?: return
        held = null
        output(last.copy(action = MotionEvent.ACTION_CANCEL, at = now))
    }
}

internal fun PadTouch.toHost(width: Int, height: Int): MotionEvent {
    val properties = Array(points.size) { i -> MotionEvent.PointerProperties().apply {
        id = points[i].id
        toolType = MotionEvent.TOOL_TYPE_FINGER
    } }
    val coordinates = Array(points.size) { i -> MotionEvent.PointerCoords().apply {
        x = points[i].x * (width - 1)
        y = points[i].y * (height - 1)
        pressure = 1f
        size = 1f
    } }
    return MotionEvent.obtain(down, at, action, points.size, properties, coordinates,
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
}

internal fun RemoteButton.hostKey(mapper: HostKeyMapper, playback: MediaPlaybackToggle): Int? =
    when (this) {
        RemoteButton.BACK -> mapper.backKey()
        RemoteButton.HOME -> mapper.homeKey()
        RemoteButton.PREVIOUS -> mapper.mediaKey(0xb6)
        RemoteButton.NEXT -> mapper.mediaKey(0xb5)
        RemoteButton.PLAY_PAUSE -> mapper.mediaKey(0xb0)?.let { play ->
            mapper.mediaKey(0xb1)?.let { pause -> playback.choose(play, pause) }
        }
    }
