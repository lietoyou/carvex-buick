package io.github.iamr0s.carvex.ui.page

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.iamr0s.carvex.EncodingPrefs
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.Codec
import io.github.iamr0s.carvex.carplay.core.CarPlayAudioPlan.MusicChannel
import io.github.iamr0s.carvex.session.AvcOptions
import io.github.iamr0s.carvex.session.EncodingSettings
import io.github.iamr0s.carvex.ui.component.Panel
import io.github.iamr0s.carvex.ui.component.SectionLabel
import java.text.NumberFormat

@Composable
internal fun EncodingSettingsPanel() {
    val context = LocalContext.current
    val store = remember(context) { EncodingPrefs(context) }
    var settings by remember(store) { mutableStateOf(store.read()) }
    fun save(next: EncodingSettings) { store.save(next); settings = next }
    SectionLabel(stringResource(R.string.encoding_title))
    Panel {
        val avc=settings.avc
        EncodingChoice(stringResource(R.string.encoding_profile),avc.profile,
            AvcOptions.profiles.keys.toList(),{ AvcOptions.profiles.getValue(it) }) { save(settings.copy(avc=avc.copy(profile=it))) }
        EncodingChoice(stringResource(R.string.encoding_level),avc.level,
            AvcOptions.levels.keys.toList(),{ AvcOptions.levels.getValue(it) }) { save(settings.copy(avc=avc.copy(level=it))) }
        EncodingChoice(stringResource(R.string.encoding_bitrate), settings.bitrateMbps,
            EncodingSettings.bitrates, { "$it Mbps" }) { save(settings.copy(bitrateMbps = it)) }
        EncodingChoice(stringResource(R.string.encoding_bitrate_mode),avc.mode,
            AvcOptions.modes.keys.toList(),{ AvcOptions.modes.getValue(it) }) { save(settings.copy(avc=avc.copy(mode=it))) }
        EncodingChoice(stringResource(R.string.encoding_fps), settings.fpsCap,
            EncodingSettings.frameRates, { "$it fps" }) { save(settings.copy(fpsCap = it)) }
        EncodingChoice(stringResource(R.string.encoding_keyframe), settings.keyframeSeconds,
            EncodingSettings.keyframeIntervals, { stringResource(R.string.seconds_short, it) }) {
            save(settings.copy(keyframeSeconds = it))
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(horizontal=16.dp, vertical=8.dp)) {
            Text(stringResource(R.string.encoding_music_channel))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                MusicChannel.entries.forEachIndexed { index, channel ->
                    SegmentedButton(selected=settings.musicChannel==channel,
                        onClick={ save(settings.copy(musicChannel=channel)) },
                        shape=SegmentedButtonDefaults.itemShape(index, MusicChannel.entries.size)) {
                        Text(channel.label)
                    }
                }
            }
        }
        EncodingChoice(stringResource(R.string.encoding_audio), settings.playbackCodec,
            listOf(Codec.AAC_ELD, Codec.AAC_LC, Codec.OPUS, Codec.PCM16), {
                when (it) {
                    Codec.AAC_ELD -> "AAC-ELD"
                    Codec.AAC_LC -> "AAC-LC"
                    Codec.OPUS -> "Opus"
                    Codec.PCM16 -> "PCM16"
                }
            }) { save(settings.copy(playbackCodec = it)) }
        EncodingChoice(stringResource(R.string.encoding_audio_sample_rate), settings.playbackSampleRate,
            EncodingSettings.playbackSampleRates, { "${NumberFormat.getNumberInstance().format(it / 1000.0)} kHz" }) {
            save(settings.copy(playbackSampleRate = it))
        }
        Text(stringResource(R.string.encoding_note), Modifier.padding(start=16.dp,end=16.dp,bottom=12.dp),
            style=MaterialTheme.typography.bodySmall, color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun <T:Any> EncodingChoice(label: String, selected: T?, choices: List<T>,
    display: @Composable (T) -> String, onChange: (T?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.encoding_auto)
    Row(Modifier.fillMaxWidth().clickable { expanded = true }.heightIn(min=52.dp)
        .padding(horizontal=16.dp,vertical=8.dp), verticalAlignment=Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end=12.dp))
        Box {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(if (selected == null) auto else display(selected))
                Icon(Icons.Default.ArrowDropDown, contentDescription=null)
            }
            DropdownMenu(expanded=expanded, onDismissRequest={ expanded=false }) {
                for (choice in listOf(null) + choices) {
                    DropdownMenuItem(text={ Text(if (choice == null) auto else display(choice)) },
                        onClick={ onChange(choice); expanded=false })
                }
            }
        }
    }
}
