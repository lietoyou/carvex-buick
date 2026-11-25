package io.github.iamr0s.carvex

import android.content.Context
import androidx.core.content.edit
import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.Codec
import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.MusicChannel
import io.github.iamr0s.carvex.session.AvcOptions
import io.github.iamr0s.carvex.session.EncodingSettings

internal class EncodingPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("box_encoding", Context.MODE_PRIVATE)

    fun read(): EncodingSettings {
        val codec = prefs.getString("playback_codec", null)
        fun preset(key: String, choices: Collection<Int>) = prefs.getInt(key, -1).takeIf { it in choices }
        return EncodingSettings(
            preset("bitrate_mbps", EncodingSettings.bitrates),
            preset("fps_cap", EncodingSettings.frameRates),
            preset("keyframe_seconds", EncodingSettings.keyframeIntervals),
            Codec.entries.find { it.name == codec },
            AvcOptions(preset("avc_profile", AvcOptions.profiles.keys), preset("avc_level", AvcOptions.levels.keys),
                preset("avc_bitrate_mode", AvcOptions.modes.keys)),
            playbackSampleRate = preset("playback_sample_rate_hz", EncodingSettings.playbackSampleRates),
            musicChannel = MusicChannel.fromStoredType(prefs.getInt("music_stream_type", MusicChannel.MAIN.route.type)),
        )
    }

    fun save(value: EncodingSettings) {
        prefs.edit {
            putInt("bitrate_mbps", value.bitrateMbps ?: 0)
            putInt("fps_cap", value.fpsCap ?: 0)
            putInt("keyframe_seconds", value.keyframeSeconds ?: 0)
            putString("playback_codec", value.playbackCodec?.name)
            putInt("playback_sample_rate_hz", value.playbackSampleRate ?: -1)
            putInt("music_stream_type", value.musicChannel.route.type)
            putInt("avc_profile", value.avc.profile ?: -1)
            putInt("avc_level", value.avc.level ?: -1)
            putInt("avc_bitrate_mode", value.avc.mode ?: -1)
        }
    }
}
