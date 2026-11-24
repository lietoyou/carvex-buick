package io.github.iamr0s.carvex

import android.content.Context
import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.Codec
import io.github.iamr0s.carvex.session.EncodingSettings

internal class EncodingPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("box_encoding", Context.MODE_PRIVATE)

    fun read(): EncodingSettings {
        val codec = prefs.getString("playback_codec", null)
        fun preset(key: String, choices: List<Int>) = prefs.getInt(key, 0).takeIf { it in choices }
        return EncodingSettings(
            preset("bitrate_mbps", EncodingSettings.bitrates),
            preset("fps_cap", EncodingSettings.frameRates),
            preset("keyframe_seconds", EncodingSettings.keyframeIntervals),
            Codec.entries.find { it.name == codec },
        )
    }

    fun save(value: EncodingSettings) {
        prefs.edit().putInt("bitrate_mbps", value.bitrateMbps ?: 0)
            .putInt("fps_cap", value.fpsCap ?: 0)
            .putInt("keyframe_seconds", value.keyframeSeconds ?: 0)
            .putString("playback_codec", value.playbackCodec?.name).apply()
    }
}
