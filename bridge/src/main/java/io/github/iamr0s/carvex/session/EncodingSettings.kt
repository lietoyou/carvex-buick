package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.Codec
import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.MusicChannel

/** Playback preferences sampled once per session. Null means keep the negotiated default. */
data class EncodingSettings(
    val bitrateMbps: Int? = null,
    val fpsCap: Int? = null,
    val keyframeSeconds: Int? = null,
    val playbackCodec: Codec? = null,
    val avc: AvcOptions = AvcOptions.automatic,
    val playbackSampleRate: Int? = null,
    val musicChannel: MusicChannel = MusicChannel.MAIN,
) {
    companion object {
        val bitrates = listOf(2, 4, 8, 12, 16, 24)
        val frameRates = listOf(24, 30, 60)
        val keyframeIntervals = listOf(1, 2, 3)
        val playbackSampleRates = listOf(44_100, 48_000)
    }

    fun startingBitrate(automatic: Int, ceiling: Int?): Int {
        val target = bitrateMbps?.times(1_000_000) ?: automatic
        return minOf(target, ceiling ?: target).coerceAtLeast(1_000_000)
    }

    /** A cap below the codec's minimum is unusable. Keep the negotiated mode in that case. */
    fun fpsLimit(negotiated: Int, supported: (Int) -> Int?): Int {
        val cap = fpsCap ?: return negotiated
        return if (cap < negotiated && supported(cap) != null) cap else negotiated
    }

    fun keyframeInterval(host: Int?): Int = host ?: keyframeSeconds ?: 1
}
