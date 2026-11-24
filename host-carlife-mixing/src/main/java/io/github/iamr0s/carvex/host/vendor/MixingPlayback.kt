package io.github.iamr0s.carvex.host.vendor

import io.github.iamr0s.carvex.sessioncore.HostCallbacks

internal class MixingPlayback(private val events: HostCallbacks) {
    fun pcm(data: ByteArray?, category: Int, sampleRate: Int, channels: Int, encoding: Int) {
        if (data == null || category !in 1..3 || sampleRate !in 8000..192000 ||
            channels !in 1..2 || encoding != 2 || data.size !in 1..32768 ||
            data.size % (channels * 2) != 0) {
            events.event("invalid-pcm")
            return
        }
        events.pcm(data, category, sampleRate, channels, encoding)
    }

    fun state(category: Int, state: Int) {
        if (category !in 1..3 || state !in 0..1) {
            events.event("unknown-audio-state", state)
            return
        }
        events.audioState(category, state)
    }
}
