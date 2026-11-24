package io.github.iamr0s.carvex.ui.page

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.session.CanvasLayout
import io.github.iamr0s.carvex.session.CastViewport
import io.github.iamr0s.carvex.sessioncore.BridgeStore
import io.github.iamr0s.carvex.ui.component.*
import io.github.iamr0s.carvex.wallpaper.*
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.*

@Composable
internal fun WallpaperSettings(layout: CanvasLayout) {
    val context = LocalContext.current
    val store = remember(context) { Wallpapers(context) }
    var book by remember(store) { mutableStateOf(store.read()) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val change: (WallpaperBook) -> Unit = { if (it != book) { store.save(it); book = it } }
    SectionLabel(stringResource(R.string.paper_title))
    Panel {
        SwitchRow(stringResource(R.string.paper_enabled),book.enabled) { change(book.copy(enabled=it)) }
        TextButton(onClick={ expanded = !expanded }, modifier=Modifier.padding(horizontal=8.dp)) {
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,null)
            Text(stringResource(R.string.paper_edit))
        }
        if (expanded) WallpaperEditor(store,book,layout,change)
    }
}

@Composable
private fun WallpaperEditor(store: Wallpapers, book: WallpaperBook, layout: CanvasLayout, change: (WallpaperBook) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val session by BridgeStore.state.collectAsStateWithLifecycle()
    val video = session.videoEncoding
    val active = if (session.stage.connected && video != null && session.width > 1 && session.height > 1)
        CastViewport(session.width,session.height,video.inputWidth,video.inputHeight,video.left,video.bottom) else null
    val view = active ?: layout.explicitViewport()
    val slot = book.manual
    val sheet = book.sheets[slot]
    val reference = remember(layout) {
        val w = layout.canvas?.width ?: max(1280,layout.left+(layout.content?.width ?: 0))
        val h = layout.canvas?.height ?: max(720,layout.bottom+(layout.content?.height ?: 0))
        val x=layout.left.coerceAtMost(w-2)
        val y=layout.bottom.coerceAtMost(h-2)
        CastViewport(w,h,layout.content?.width ?: w-x,layout.content?.height ?: h-y,x,y)
    }
    val preview = view ?: reference
    val pic by produceState<Photo?>(null,sheet.uri,book.enabled,sheet.mode==Placement.SOLID) {
        value=null
        if (book.enabled && sheet.mode!=Placement.SOLID) value=withContext(Dispatchers.IO){store.photo(sheet.uri,1200)}
    }
    fun set(s: Sheet) {
        val adjusted = pic?.takeIf { s.uri==sheet.uri }?.let {
            s.clampOffset(preview.width,preview.height,it.originalW,it.originalH)
        } ?: s
        change(book.withSheet(slot,adjusted))
    }
    var pickSlot by rememberSaveable { mutableIntStateOf(slot) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && store.retain(uri)) change(book.withSheet(pickSlot,book.sheets[pickSlot].copy(uri=uri.toString())))
        else if (uri != null) Toast.makeText(context,R.string.box_wallpaper_failed,Toast.LENGTH_SHORT).show()
    }
    val movable = book.enabled && (sheet.mode == Placement.FREE || sheet.mode == Placement.COVER)
    var step by rememberSaveable { mutableIntStateOf(1) }
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    val slots = listOf(stringResource(R.string.paper_one),stringResource(R.string.paper_two))
    var tuneExport by rememberSaveable(slot) { mutableStateOf<Boolean?>(null) }
    tuneExport?.let { export ->
        key(slot,export) {
            WallpaperTuningDialog(preview,sheet,pic,book.enabled,if(export) book.exportOpacity ?: sheet.opacity else sheet.opacity,
                export,onDismiss={tuneExport=null}) { tone ->
                change(book.withSheet(slot,if(export) sheet.copy(exportTone=tone) else sheet.copy(liveTone=tone)))
                tuneExport=null
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,bottom=16.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            slots.forEachIndexed { i,title ->
                SegmentedButton(i==slot,{ change(book.copy(manual=i)) },SegmentedButtonDefaults.itemShape(i,2)) { Text(title) }
            }
        }
        key(slot) {
            Preview(pic,preview,sheet,book.enabled,movable) { x,y -> set(sheet.copy(dx=x,dy=y)) }
        }
        Text(if (view==null) stringResource(R.string.paper_reference) else
            stringResource(R.string.paper_geometry,view.width,view.height,view.inputWidth,view.inputHeight,view.left,view.bottom),
            style=MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick={ pickSlot=slot; picker.launch(arrayOf("image/*")) }) {
                Icon(Icons.Default.PhotoLibrary,null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.box_wallpaper))
            }
            TextButton(onClick={set(sheet.copy(uri=null))},enabled=sheet.uri!=null) { Text(stringResource(R.string.box_default_wallpaper)) }
        }
        Choices(stringResource(R.string.paper_place), sheet.mode.ordinal, listOf(R.string.paper_free,R.string.paper_cover,
            R.string.paper_stretch,R.string.paper_solid).map { stringResource(it) }) { set(store.switchMode(slot,sheet,Placement.entries[it])) }
        if (movable) {
            Percent(R.string.paper_zoom,sheet.zoom,10..400) { set(sheet.copy(zoom=it)) }
            FlowRow(verticalArrangement=Arrangement.Center) {
                listOf(Icons.Default.West to (-step to 0),Icons.Default.ArrowUpward to (0 to -step),
                    Icons.Default.ArrowDownward to (0 to step),Icons.Default.East to (step to 0)).forEachIndexed { i,(icon,d) ->
                    IconButton(onClick={set(sheet.copy(dx=(sheet.dx+d.first).coerceIn(-65536,65536),dy=(sheet.dy+d.second).coerceIn(-65536,65536)))}) {
                        Icon(icon,stringResource(listOf(R.string.paper_left,R.string.paper_up,R.string.paper_down,R.string.paper_right)[i]))
                    }
                }
                TextButton(onClick={step=if(step==1) 5 else 1}) { Text("$step px") }
                IconButton(onClick={set(sheet.copy(dx=0,dy=0,zoom=100,corner=null))}) { Icon(Icons.Default.RestartAlt,stringResource(R.string.paper_reset)) }
            }
            val corners=androidx.compose.ui.res.stringArrayResource(R.array.paper_corners).toList()
            Choices(stringResource(R.string.paper_snap),sheet.corner?.let { it.ordinal+1 } ?: 0,corners) { i ->
                set(if(i==0) sheet.copy(corner=null,dx=0,dy=0) else sheet.snap(Corner.entries[i-1]))
            }
            Text("X: ${sheet.dx} px    Y: ${sheet.dy} px",style=MaterialTheme.typography.bodySmall)
        }
        var color by rememberSaveable(slot,sheet.rgb) { mutableStateOf("%06X".format(Locale.ROOT,sheet.rgb)) }
        OutlinedTextField(color,{ raw ->
            val hex=raw.removePrefix("#").uppercase(Locale.ROOT)
            if(hex.length<=6 && hex.all{it in "0123456789ABCDEF"}) {
                color=hex
                if(hex.length==6) set(sheet.copy(rgb=hex.toInt(16)))
            }
        },label={Text(stringResource(R.string.paper_color))},prefix={Text("#")},singleLine=true,
            leadingIcon={Icon(Icons.Default.Circle,null,tint=androidx.compose.ui.graphics.Color(sheet.rgb or 0xff000000.toInt()))},
            isError=color.length!=6,modifier=Modifier.fillMaxWidth())
        Percent(R.string.paper_alpha,sheet.opacity) { set(sheet.copy(opacity=it)) }
        OutlinedButton(onClick={tuneExport=false},enabled=book.enabled) {
            Icon(Icons.Default.Tune,null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.paper_grade_live))
        }
        HorizontalDivider()
        Choices(stringResource(R.string.paper_switch),book.rotation.ordinal,listOf(R.string.paper_manual,R.string.paper_timer,
            R.string.paper_solar).map { stringResource(it) }) { change(book.copy(rotation=Rotation.entries[it])) }
        when(book.rotation) {
            Rotation.TIMER -> {
                var text by rememberSaveable { mutableStateOf(book.interval.toString()) }
                OutlinedTextField(text,{ raw->
                    if(raw.length<=4 && raw.all(Char::isDigit)) {
                        text=raw
                        raw.toIntOrNull()?.takeIf{it in 1..1440}?.let{change(book.copy(interval=it))}
                    }
                },label={Text(stringResource(R.string.paper_minutes))},isError=text.toIntOrNull() !in 1..1440,
                    singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth())
            }
            Rotation.SOLAR -> {
                var text by rememberSaveable { mutableStateOf(book.region) }
                OutlinedTextField(text,{ raw->
                    text=raw.take(64)
                    if(location(text)!=null) change(book.copy(region=text))
                },label={Text(stringResource(R.string.paper_region))},placeholder={Text("39.9042, 116.4074")},
                    isError=location(text)==null,singleLine=true,modifier=Modifier.fillMaxWidth())
                Choices(stringResource(R.string.paper_day),book.day,slots) { change(book.copy(day=it)) }
            }
            Rotation.MANUAL -> Unit
        }
        HorizontalDivider()
        SwitchRow(stringResource(R.string.paper_export_link),book.exportOpacity==null) {
            change(book.copy(exportOpacity=if(it) null else sheet.opacity))
        }
        book.exportOpacity?.let { value -> Percent(R.string.paper_export_alpha,value) {change(book.copy(exportOpacity=it))} }
        OutlinedButton(onClick={tuneExport=true},enabled=book.enabled && view!=null) {
            Icon(Icons.Default.Tune,null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.paper_grade_export))
        }
        Button(enabled=view!=null && !exporting,onClick={
            if(view!=null) {
                exporting=true
                scope.launch {
                    try {
                        val name=withContext(Dispatchers.IO){ store.export(view,sheet,book.enabled,book.exportOpacity ?: sheet.opacity) }
                        Toast.makeText(context,resources.getString(R.string.paper_exported,name),Toast.LENGTH_LONG).show()
                    } catch(e:CancellationException){throw e}
                    catch(_:Exception){Toast.makeText(context,R.string.paper_export_fail,Toast.LENGTH_LONG).show()}
                    catch(_:OutOfMemoryError){Toast.makeText(context,R.string.paper_export_fail,Toast.LENGTH_LONG).show()}
                    finally{exporting=false}
                }
            }
        }) { Icon(Icons.Default.SaveAlt,null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.paper_export)) }
    }
}

@Composable
private fun Choices(label:String, index:Int, choices:List<String>, onSelect:(Int)->Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f))
        Box {
            TextButton(onClick={open=true}) { Text(choices[index]); Icon(Icons.Default.ArrowDropDown,null) }
            DropdownMenu(open,{open=false}) { choices.forEachIndexed { i,name ->
                DropdownMenuItem(text={Text(name)},onClick={open=false;onSelect(i)})
            } }
        }
    }
}

@Composable
private fun Percent(label:Int,value:Int,range:IntRange=0..100,set:(Int)->Unit) {
    var draft by remember(value) { mutableIntStateOf(value) }
    Text("${stringResource(label)}   $draft%",style=MaterialTheme.typography.labelLarge)
    Slider(draft.toFloat(),{draft=it.roundToInt()},valueRange=range.first.toFloat()..range.last.toFloat(),
        onValueChangeFinished={set(draft)})
}

@Composable
private fun Preview(pic: Photo?, view: CastViewport, sheet: Sheet, enabled: Boolean, movable:Boolean,
                    move:(Int,Int)->Unit) {
    var drag by remember(view,sheet.dx,sheet.dy) { mutableStateOf(Offset.Zero) }
    val moved by rememberUpdatedState(move)
    val border=MaterialTheme.colorScheme.primary.toArgb()
    val matte=MaterialTheme.colorScheme.surfaceContainerHighest.toArgb()
    val placed=sheet.copy(dx=sheet.dx+drag.x.roundToInt(),dy=sheet.dy+drag.y.roundToInt())
    val corrected=if(enabled && sheet.liveTone.active) paperPreview(view,placed,pic,true,sheet.opacity,false) else null
    Canvas(Modifier.fillMaxWidth().heightIn(min=84.dp,max=230.dp).aspectRatio(view.width.toFloat()/view.height)
        .pointerInput(view,sheet.dx,sheet.dy,movable) {
            if(movable) detectDragGestures(onDragStart={drag=Offset.Zero},onDragCancel={drag=Offset.Zero},
                onDragEnd={moved((sheet.dx+drag.x.roundToInt()).coerceIn(-65536,65536),
                    (sheet.dy+drag.y.roundToInt()).coerceIn(-65536,65536));drag=Offset.Zero}) { change,delta ->
                change.consume()
                drag+=delta/minOf(size.width.toFloat()/view.width,size.height.toFloat()/view.height)
            }
        }) {
        val scale=minOf(size.width/view.width,size.height/view.height)
        if(scale<=0) return@Canvas
        val c=drawContext.canvas.nativeCanvas
        c.drawColor(matte)
        val restore=c.save()
        try {
            c.translate((size.width-view.width*scale)/2,(size.height-view.height*scale)/2)
            c.scale(scale,scale)
            c.clipRect(0f,0f,view.width.toFloat(),view.height.toFloat())
            if(corrected==null) paintWallpaper(c,view,placed,enabled,pic,sheet.opacity)
            else c.drawBitmap(corrected,null,android.graphics.Rect(0,0,view.width,view.height),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            val box=view.cropBox()
            val pen=android.graphics.Paint().apply { color=border;style=android.graphics.Paint.Style.STROKE;strokeWidth=2.dp.toPx()/scale }
            c.drawRect(box.x.toFloat(),box.y.toFloat(),(box.x+box.w).toFloat(),(box.y+box.h).toFloat(),pen)
        } finally { c.restoreToCount(restore) }
    }
}
