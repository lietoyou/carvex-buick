package io.github.iamr0s.carvex.ui.page

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.session.CastViewport
import io.github.iamr0s.carvex.ui.component.SwitchRow
import io.github.iamr0s.carvex.wallpaper.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlin.math.*

private data class PreviewSpec(val view:CastViewport,val sheet:Sheet,val pic:Photo?,val enabled:Boolean,
                               val opacity:Int,val export:Boolean)

@Composable
internal fun paperPreview(view:CastViewport,sheet:Sheet,pic:Photo?,enabled:Boolean,opacity:Int,export:Boolean):Bitmap? {
    val spec by rememberUpdatedState(PreviewSpec(view,sheet,pic,enabled,opacity,export))
    return produceState<Bitmap?>(null) {
        // At most one small render in flight; intermediate slider/drag positions can be discarded.
        snapshotFlow { spec }.conflate().collect { p ->
            value=withContext(Dispatchers.Default) {
                val area=if(p.export) p.view.cropBox() else Box(0,0,p.view.width,p.view.height)
                val scale=min(1.0,900.0/max(area.w,area.h))
                val job=currentCoroutineContext()
                renderPaper(p.view,p.sheet,p.enabled,p.pic,p.opacity,p.export,max(1,(area.w*scale).roundToInt()),
                    max(1,(area.h*scale).roundToInt())) { job.ensureActive() }
            }
        }
    }.value
}

@Composable
internal fun WallpaperTuningDialog(view:CastViewport,sheet:Sheet,pic:Photo?,enabled:Boolean,opacity:Int,
                                   export:Boolean,onDismiss:()->Unit,onSave:(Tone)->Unit) {
    val initial=if(export) sheet.exportTone else sheet.liveTone
    var packed by rememberSaveable { mutableStateOf(initial.pack()) }
    val draft=remember(packed) { Tone.unpack(packed) }
    var original by rememberSaveable { mutableStateOf(false) }
    val shown=if(original) Tone.DEFAULT else draft
    val sample=paperPreview(view,if(export) sheet.copy(exportTone=shown) else sheet.copy(liveTone=shown),
        pic,enabled,opacity,export)
    val labels=stringArrayResource(R.array.paper_tone_controls)
    val edit:(Knob,Int)->Unit={k,value -> packed=draft.with(k,value).pack()}
    Dialog(onDismissRequest=onDismiss,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(modifier=Modifier.padding(horizontal=12.dp).widthIn(max=580.dp).fillMaxWidth().fillMaxHeight(.92f),
            shape=MaterialTheme.shapes.medium) {
            Column(Modifier.padding(horizontal=16.dp,vertical=8.dp)) {
                Text(stringResource(if(export) R.string.paper_grade_export else R.string.paper_grade_live),
                    style=MaterialTheme.typography.titleMedium)
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val previewHeight=(maxHeight*.25f).coerceAtMost(150.dp)
                    Column {
                        Box(Modifier.fillMaxWidth().height(previewHeight),contentAlignment=Alignment.Center) {
                            if(sample!=null) Image(sample.asImageBitmap(),stringResource(R.string.paper_grade_preview),Modifier.fillMaxSize())
                        }
                        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                            SwitchRow(stringResource(R.string.paper_grade_original),original){original=it}
                            HorizontalDivider()
                            Text(stringResource(R.string.paper_grade_color),style=MaterialTheme.typography.titleSmall,
                                modifier=Modifier.padding(vertical=10.dp))
                            for(k in Knob.EXPOSURE..Knob.SATURATION) ToneSlider(k,labels[k.ordinal],draft,edit)
                            HorizontalDivider()
                            SwitchRow(labels[Knob.EDGE_ON.ordinal],draft[Knob.EDGE_ON]!=0){edit(Knob.EDGE_ON,if(it) 1 else 0)}
                            if(draft[Knob.EDGE_ON]!=0) {
                                for(k in Knob.EDGE_WIDTH..Knob.EDGE_CURVE) ToneSlider(k,labels[k.ordinal],draft,edit)
                                TextButton(onClick={packed=draft.resetEdge().pack()}){Text(stringResource(R.string.paper_grade_reset_edge))}
                            }
                            SwitchRow(labels[Knob.MASK_ON.ordinal],draft[Knob.MASK_ON]!=0){edit(Knob.MASK_ON,if(it) 1 else 0)}
                            if(draft[Knob.MASK_ON]!=0) {
                                for(k in Knob.MASK_ALPHA..Knob.MASK_STRENGTH) ToneSlider(k,labels[k.ordinal],draft,edit)
                                for(k in listOf(Knob.MASK_GRADIENT,Knob.PROTECT)) {
                                    SwitchRow(labels[k.ordinal],draft[k]!=0){edit(k,if(it) 1 else 0)}
                                }
                            }
                            FlowRow {
                                TextButton(onClick={packed=draft.widePreset().pack()}){Text(stringResource(R.string.paper_grade_wide))}
                                TextButton(onClick={packed=Tone.DEFAULT.pack()}){Text(stringResource(R.string.paper_grade_reset))}
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                    TextButton(onClick=onDismiss){Text(stringResource(android.R.string.cancel))}
                    Button(onClick={onSave(draft)}){Text(stringResource(R.string.box_save))}
                }
            }
        }
    }
}

private operator fun ClosedRange<Knob>.iterator() =
    Knob.entries.subList(start.ordinal,endInclusive.ordinal+1).iterator()

@Composable
private fun ToneSlider(k:Knob,label:String,draft:Tone,edit:(Knob,Int)->Unit) {
    val value=draft[k]
    val text=when(k) {
        Knob.EXPOSURE,Knob.GAMMA,Knob.EDGE_CURVE -> String.format(LocalConfiguration.current.locales[0],"%.2f",value/100f)
        else -> value.toString()
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Text(label,style=MaterialTheme.typography.labelLarge)
        Text(text,style=MaterialTheme.typography.labelLarge)
    }
    Slider(value.toFloat(),{edit(k,it.roundToInt())},valueRange=k.range.first.toFloat()..k.range.last.toFloat())
}
