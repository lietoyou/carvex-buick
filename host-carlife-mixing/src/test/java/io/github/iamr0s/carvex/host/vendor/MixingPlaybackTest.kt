package io.github.iamr0s.carvex.host.vendor

import io.github.iamr0s.carvex.sessioncore.HostCallbacks
import org.junit.Assert.assertEquals
import org.junit.Test

class MixingPlaybackTest {
    private class Sink : HostCallbacks {
        val packets = mutableListOf<List<Int>>()
        val states = mutableListOf<Pair<Int, Int>>()
        val errors = mutableListOf<String>()
        override fun event(name: String, value: Int) { errors += name }
        override fun pcm(data: ByteArray, category: Int, rate: Int, channels: Int, encoding: Int) {
            packets += listOf(category, data.first().toInt(), rate, channels, encoding)
        }
        override fun audioState(category: Int, state: Int) { states += category to state }
        override fun fps(value: Int) = Unit
    }

    @Test fun overlappingSourcesRetainTheirPcmFormatsAndOwnStartStopEvents() {
        val sink = Sink()
        val playback = MixingPlayback(sink)
        playback.state(1, 1)
        playback.pcm(byteArrayOf(10, 0, 0, 0), 1, 48000, 2, 2)
        playback.state(2, 1)
        playback.state(3, 1)
        playback.pcm(byteArrayOf(20, 0), 2, 16000, 1, 2)
        playback.pcm(byteArrayOf(30, 0), 3, 24000, 1, 2)
        playback.state(3, 0)
        playback.state(2, 0)
        playback.pcm(byteArrayOf(11, 0, 0, 0), 1, 48000, 2, 2)
        playback.state(1, 0)
        assertEquals(listOf(listOf(1,10,48000,2,2), listOf(2,20,16000,1,2),
            listOf(3,30,24000,1,2), listOf(1,11,48000,2,2)), sink.packets)
        assertEquals(listOf(1 to 1, 2 to 1, 3 to 1, 3 to 0, 2 to 0, 1 to 0), sink.states)
        assertEquals(emptyList<String>(), sink.errors)
    }

    @Test fun invalidCallbacksAreRejectedAndValidPcmDoesNotInventAStart() {
        val sink = Sink()
        val playback = MixingPlayback(sink)
        playback.pcm(byteArrayOf(1, 0), 4, 24000, 1, 2)
        playback.pcm(byteArrayOf(1), 3, 24000, 1, 2)
        playback.state(0, 1)
        playback.state(3, 2)
        playback.pcm(byteArrayOf(7, 0), 3, 24000, 1, 2)
        assertEquals(listOf("invalid-pcm", "invalid-pcm", "unknown-audio-state", "unknown-audio-state"), sink.errors)
        assertEquals(listOf(listOf(3,7,24000,1,2)), sink.packets)
        assertEquals(emptyList<Pair<Int,Int>>(), sink.states)
    }
}
