package io.github.iamr0s.carvex

import android.content.Context
import androidx.core.content.edit
import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.MusicChannel
import io.github.iamr0s.carvex.session.AvcOptions
import io.github.iamr0s.carvex.session.EncodingSettings

internal class EncodingPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("box_encoding", Context.MODE_PRIVATE)

    fun read(): EncodingSettings {
        fun preset(key: String, choices: Collection<Int>) = prefs.getInt(key, -1).takeIf { it in choices }
        return EncodingSettings(
            preset("bitrate_mbps", EncodingSettings.bitrates),
            preset("fps_cap", EncodingSettings.frameRates),
            preset("keyframe_seconds", EncodingSettings.keyframeIntervals),
            AvcOptions(preset("avc_profile", AvcOptions.profiles.keys), preset("avc_level", AvcOptions.levels.keys),
                preset("avc_bitrate_mode", AvcOptions.modes.keys)),
            musicChannel = MusicChannel.fromPreference(prefs.getString("music_channel", null), prefs.getInt("music_stream_type", -1)),
        )
    }

    fun save(value: EncodingSettings) {
        prefs.edit {
            putInt("bitrate_mbps", value.bitrateMbps ?: 0)
            putInt("fps_cap", value.fpsCap ?: 0)
            putInt("keyframe_seconds", value.keyframeSeconds ?: 0)
            putString("music_channel", value.musicChannel.label)
            remove("music_stream_type")
            remove("playback_codec")
            remove("playback_sample_rate_hz")
            putInt("avc_profile", value.avc.profile ?: -1)
            putInt("avc_level", value.avc.level ?: -1)
            putInt("avc_bitrate_mode", value.avc.mode ?: -1)
        }
    }
}
