package io.github.iamr0s.carvex.session

import android.view.MotionEvent.*
import io.github.iamr0s.carvex.sessioncore.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class RemoteInputTest {
    private val one = PadPoint(7, .2f, .4f)
    private val two = PadPoint(3, .8f, .7f)
    private fun frame(action: Int, vararg points: PadPoint, at: Long = 2) =
        PadTouch(action, 1, at, points.toList())

    @Test fun pinchPreservesPointerIdentityActionIndexAndRemainingFingerOnCancel() {
        val delivered = mutableListOf<PadTouch>()
        val gesture = RemoteGesture()
        val steps = listOf(frame(ACTION_DOWN, one),
            frame(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), one, two),
            frame(ACTION_MOVE, one.copy(x = .1f), two.copy(x = .9f)),
            frame(ACTION_POINTER_UP, one, two))
        steps.forEach { gesture.send(it, delivered::add) }
        gesture.cancel(5, delivered::add)
        gesture.send(frame(ACTION_UP, two), delivered::add)
        assertEquals(steps + frame(ACTION_CANCEL, two, at = 5), delivered)
        assertFalse(gesture.active)
    }

    @Test fun singleFingerTapSwipeAndHostRejectionLeaveNoHeldContact() {
        val gesture = RemoteGesture()
        val calls = mutableListOf<PadTouch>()
        val tap = listOf(frame(ACTION_DOWN, one), frame(ACTION_UP, one))
        val swipe = listOf(frame(ACTION_DOWN, one), frame(ACTION_MOVE, two.copy(id = one.id)), frame(ACTION_UP, two.copy(id = one.id)))
        (tap + swipe).forEach { gesture.send(it, calls::add) }
        assertEquals(tap + swipe, calls)
        gesture.send(frame(ACTION_DOWN, one), calls::add)
        gesture.send(frame(ACTION_MOVE, one)) { calls.add(it); false }
        assertEquals(ACTION_CANCEL, calls.last().action)
        assertFalse(gesture.active)
    }

    @Test fun padEdgesAreInclusiveAndClampOutsideDrags() {
        assertEquals(0f, PadPoint.fraction(-3f, 81), 0f)
        assertEquals(.5f, PadPoint.fraction(40f, 81), 0f)
        assertEquals(1f, PadPoint.fraction(80f, 81), 0f)
        assertEquals(1f, PadPoint.fraction(143f, 81), 0f)
        assertEquals(0f, PadPoint.fraction(2f, 1), 0f)
    }

    @Test fun pageReplacementAndDisconnectDropPendingCommandsAndCoalesceOnlyMoves() = runBlocking {
        val mailbox = RemoteMailbox("s1", null)
        val old = mailbox.open()!!
        old.press(RemoteButton.NEXT)
        val current = mailbox.open()!!
        old.close()
        old.press(RemoteButton.HOME)
        val result = mutableListOf<RemoteInput>()
        current.touch(frame(ACTION_DOWN, one))
        repeat(100) { current.touch(frame(ACTION_MOVE, one, at = it + 3L)) }
        current.touch(frame(ACTION_UP, one, at = 103))
        val worker = launch(start = CoroutineStart.UNDISPATCHED) { mailbox.consume(result::add) }
        val actions = result.filterIsInstance<RemoteInput.Touch>().map { it.value }
        assertEquals(listOf(ACTION_DOWN, ACTION_MOVE, ACTION_UP), actions.map { it.action })
        assertEquals(102L, actions[1].at)
        assertFalse(result.any { it is RemoteInput.Key })
        current.press(RemoteButton.NEXT)
        current.close()
        yield()
        assertEquals(RemoteInput.Cancel, result.last())
        mailbox.close()
        current.press(RemoteButton.HOME)
        worker.join()
        assertNull(mailbox.open())
        assertFalse(result.any { it is RemoteInput.Key })
    }

    @Test fun cursorMovesCoalesceButNeverPassAClickOrSurviveClosingThePage() = runBlocking {
        val mailbox = RemoteMailbox("s", CursorSpace(100f, 50f))
        val remote = mailbox.open()!!
        remote.cursor(one)
        remote.cursor(two)
        remote.tapCursor(two, 37)
        remote.cursor(one)
        val result = mutableListOf<RemoteInput>()
        val worker = launch(start = CoroutineStart.UNDISPATCHED) { mailbox.consume(result::add) }
        assertEquals(listOf(RemoteInput.Cancel, RemoteInput.Cursor(two), RemoteInput.Tap(two, 37),
            RemoteInput.Cursor(one)), result)
        remote.close()
        remote.cursor(two)
        remote.tapCursor(two, 40)
        yield()
        assertEquals(RemoteInput.Cancel, result.last())
        assertEquals(5, result.size)
        mailbox.close()
        worker.join()
    }

    @Test fun mouseTapUsesTheDisplayedPointAndDoesNotLeaveAFingerDown() {
        val sent = mutableListOf<PadTouch>()
        val gesture = RemoteGesture()
        gesture.tap(two, 12, sent::add)
        assertEquals(listOf(PadTouch(ACTION_DOWN, 12, 12, listOf(two)), PadTouch(ACTION_UP, 12, 12, listOf(two))), sent)
        assertFalse(gesture.active)
        sent.clear()
        gesture.tap(two, 15) { sent.add(it); false }
        assertEquals(listOf(ACTION_DOWN), sent.map { it.action })
    }

    @Test fun dotMatchesHostPixelsInsideAnOffsetViewportIncludingEdges() {
        val view = CastViewport(1920, 720, 801, 401, 120, 55)
        assertEquals(120 to 455, view.cursorPixel(PadPoint(0, 0f, 0f)))
        assertEquals(920 to 55, view.cursorPixel(PadPoint(0, 1f, 1f)))
        assertEquals(520 to 255, view.cursorPixel(PadPoint(0, .5f, .5f)))
    }

    @Test fun mouseSpaceIncludesTheCanvasToReceiverTransformNotTheWallpaper() {
        val view = CastViewport(3082, 814, 2400, 720, 340, 0)
        val space = view.cursorSpace(1972, 520)
        assertEquals(2399f * 1971 / 3081, space.spanX, 0f)
        assertEquals(719f * 519 / 813, space.spanY, 0f)
    }

    @Test fun buttonsUseHostMappingAndToggleReflectsMainAudio() {
        val mapper = object : HostKeyMapper {
            override fun homeKey() = 8103
            override fun backKey() = 4
            override fun mediaKey(usage: Int) = mapOf(0xb0 to 8109, 0xb1 to 8110, 0xb5 to 8102, 0xb6 to 8101)[usage]
            override fun uiKey(eventId: String): Int? = null
            override fun voiceStart() = 8107
            override fun voiceStop() = 8108
        }
        val playback = MediaPlaybackToggle()
        assertEquals(8103, RemoteButton.HOME.hostKey(mapper, playback))
        assertEquals(4, RemoteButton.BACK.hostKey(mapper, playback))
        assertEquals(8101, RemoteButton.PREVIOUS.hostKey(mapper, playback))
        assertEquals(8102, RemoteButton.NEXT.hostKey(mapper, playback))
        playback.audioLaneActive(true)
        assertEquals(8110, RemoteButton.PLAY_PAUSE.hostKey(mapper, playback))
        assertEquals(8109, RemoteButton.PLAY_PAUSE.hostKey(mapper, playback))
    }
}
