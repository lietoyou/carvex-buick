package io.github.iamr0s.carvex.ui.page

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.session.AvcOptions
import io.github.iamr0s.carvex.sessioncore.*
import io.github.iamr0s.carvex.ui.component.Panel
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun Stage.encodingPlaceholder():Int? = when {
    connected -> null
    this==Stage.IDLE || this==Stage.FAILED || this==Stage.STOPPING || this==Stage.RETRY -> R.string.enc_inactive
    else -> R.string.enc_waiting
}

@Composable
internal fun EncodingInfoPanel() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Panel {
        Disclosure(stringResource(R.string.enc_info_title), expanded) { expanded = !expanded }
        if (expanded) {
            val state by BridgeStore.state.collectAsStateWithLifecycle()
            Column(Modifier.fillMaxWidth().padding(start=16.dp, end=16.dp, bottom=12.dp),
                verticalArrangement=Arrangement.spacedBy(6.dp)) {
                val placeholder=state.stage.encodingPlaceholder()
                if (placeholder==null) {
                    CanvasAndVideo(state)
                    Heading(stringResource(R.string.enc_audio))
                    AudioDetails(state.audioEncoding)
                    ReceiverDetails(state.receiverInfo, state.id)
                    ReceiverNightModeLine(state.receiverNightMode)
                } else {
                    Detail(stringResource(placeholder))
                }
            }
        }
    }
}

/** 编码信息的正文，供详情页直接嵌入；外壳（Panel/折叠）由调用方决定。 */
@Composable
internal fun EncodingDetailsContent() {
    val state by BridgeStore.state.collectAsStateWithLifecycle()
    val placeholder = state.stage.encodingPlaceholder()
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (placeholder == null) {
            CanvasAndVideo(state)
            Heading(stringResource(R.string.enc_audio))
            AudioDetails(state.audioEncoding)
            ReceiverDetails(state.receiverInfo, state.id)
            ReceiverNightModeLine(state.receiverNightMode)
        } else {
            Detail(stringResource(placeholder))
        }
    }
}

@Composable
private fun CanvasAndVideo(state:SessionState) {
    Heading(stringResource(R.string.enc_canvases))
    val video=state.videoEncoding
    if (video==null) {
        Detail(stringResource(if (state.receiverInfo?.let{it.selectedDisplay==null}==true)
            R.string.enc_no_display else R.string.enc_waiting))
        return
    }
    Detail(stringResource(R.string.enc_base, state.width, state.height))
    Detail(stringResource(R.string.enc_composed, frameText(state.canvasFrames?.composed)))
    Detail(stringResource(R.string.enc_input, video.inputWidth, video.inputHeight, video.left, video.bottom))
    Detail(stringResource(R.string.enc_callbacks, frameText(state.canvasFrames?.input)))
    Heading(stringResource(R.string.enc_video))
    Detail(video.encoderName)
    val auto=stringResource(R.string.encoding_auto)
    fun option(value:Int?, names:Map<Int,String>)=value?.let{names[it]?:it.toString()}?:auto
    Detail(stringResource(R.string.enc_avc_options, option(video.profile,AvcOptions.profiles),
        option(video.level,AvcOptions.levels), option(video.bitrateMode,AvcOptions.modes)))
    Detail(stringResource(R.string.enc_video_target, state.targetFps, state.targetBitrate/1_000_000.0, video.keyframeSeconds))
    Detail(stringResource(R.string.enc_encoded, frameText(state.canvasFrames?.encoded)))
    Detail(stringResource(R.string.enc_sent, state.frames, state.sentFps))
    state.avcStream?.let {
        Detail(stringResource(R.string.enc_sps, it.profileIdc, it.levelIdc, hex(it.constraints.toLong())))
    } ?: Detail(stringResource(R.string.enc_sps_pending))
}

@Composable
private fun frameText(sample:FrameSample?):String {
    if (sample==null) return stringResource(R.string.enc_no_sample)
    return sample.fps?.let{stringResource(R.string.enc_frames, sample.count, it)}
        ?: stringResource(R.string.enc_first_sample, sample.count)
}

@Composable
private fun AudioDetails(lanes:Map<Int,AudioEncodingInfo>) {
    val labels=listOf(R.string.enc_media, R.string.enc_navigation, R.string.enc_voice)
    for ((index,label) in labels.withIndex()) {
        val lane=lanes[index+1]
        val description=if(lane==null) stringResource(R.string.enc_no_channel) else {
            val bitrate=stringResource(if(lane.codec=="PCM16") R.string.enc_pcm_rate else R.string.enc_codec_rate,
                lane.bitrate/1000.0)
            stringResource(R.string.enc_lane, lane.codec, lane.rate, lane.channels, bitrate, lane.framesPerPacket, lane.streamType)
        }
        Detail("${stringResource(label)}: $description")
    }
}

private fun hex(number:Long)="0x"+number.toULong().toString(16)

@Composable
private fun ReceiverNightModeLine(sample:ReceiverNightMode?) {
    if (sample==null) {
        Detail(stringResource(R.string.enc_receiver_night_waiting))
        return
    }
    val mode=when (sample.value) {
        0 -> stringResource(R.string.enc_receiver_day)
        1 -> stringResource(R.string.enc_receiver_night)
        else -> stringResource(R.string.enc_receiver_unknown_mode,sample.value)
    }
    val zone=ZoneId.systemDefault()
    val time=remember(sample.at,zone) {
        DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(zone).format(sample.at)
    }
    Detail(stringResource(R.string.enc_receiver_night_report,mode,sample.source.wireName,time,sample.sequence))
}

@Composable
private fun ReceiverDetails(info:ReceiverInfo?, sessionId:String) {
    Heading(stringResource(R.string.enc_receiver))
    if(info==null) {
        Detail(stringResource(R.string.enc_waiting))
        return
    }
    val missing=stringResource(R.string.enc_not_reported)
    Detail(stringResource(R.string.enc_versions, info.protocolVersion?:missing, info.sourceVersion?:missing,
        info.features?.let(::hex)?:missing))
    for((i,d) in info.displays.withIndex()) {
        val selected=if(i==info.selectedDisplay) stringResource(R.string.enc_selected) else ""
        Detail(stringResource(R.string.enc_display, i, selected, d.width?.toString()?:missing,
            d.height?.toString()?:missing, d.maxFps?.toString()?:missing))
    }
    Detail(stringResource(R.string.enc_declarations, info.displayCount?.toString()?:missing,
        info.audioCount?.toString()?:missing, info.hidCount?.toString()?:missing, info.latencyCount?.toString()?:missing))
    var showAudio by rememberSaveable(sessionId) { mutableStateOf(false) }
    if (info.audio.isNotEmpty()) {
        Disclosure(stringResource(R.string.enc_audio_masks),showAudio) { showAudio=!showAudio }
        if(showAudio) info.audio.forEach {
            Detail(stringResource(R.string.enc_format,it.type,it.purpose?:missing,
                it.input?.let(::hex)?:missing,it.output?.let(::hex)?:missing))
        }
    }
    if ((info.audioCount?:0)>info.audio.size || (info.displayCount?:0)>info.displays.size)
        Detail(stringResource(R.string.enc_limited))
}

@Composable
private fun Disclosure(title:String, expanded:Boolean, onClick:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(role=Role.Button, onClickLabel=stringResource(
        if(expanded) R.string.enc_collapse else R.string.enc_expand), onClick=onClick)
        .heightIn(min=48.dp).padding(horizontal=16.dp), verticalAlignment=Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style=MaterialTheme.typography.titleSmall)
        Icon(Icons.Default.ArrowDropDown, contentDescription=null, modifier=Modifier.rotate(if(expanded) 180f else 0f))
    }
}

@Composable
private fun Heading(text:String) {
    Text(text, Modifier.padding(top=8.dp), style=MaterialTheme.typography.labelLarge,
        color=MaterialTheme.colorScheme.primary)
}

@Composable
private fun Detail(text:String) {
    Text(text, style=MaterialTheme.typography.bodySmall, color=MaterialTheme.colorScheme.onSurfaceVariant)
}
