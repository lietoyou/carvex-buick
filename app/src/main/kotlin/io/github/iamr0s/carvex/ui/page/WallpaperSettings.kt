package io.github.iamr0s.carvex.ui.page

import android.widget.Toast
import android.net.Uri
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.withClip
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.BoxProjectionPrefs
import io.github.iamr0s.carvex.session.CanvasLayout
import io.github.iamr0s.carvex.session.CastViewport
import io.github.iamr0s.carvex.sessioncore.BridgeStore
import io.github.iamr0s.carvex.ui.component.*
import io.github.iamr0s.carvex.ui.tool.LocalAppInsets
import io.github.iamr0s.carvex.ui.tool.toPaddingValues
import io.github.iamr0s.carvex.wallpaper.*
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.*

@Composable
internal fun WallpaperSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { Wallpapers(context) }
    var book by remember(store) { mutableStateOf(store.read()) }
    val layout = remember(context) { BoxProjectionPrefs(context).read() }
    val change: (WallpaperBook) -> Unit = { if (it != book) { store.save(it); book = it } }
    Column(Modifier.fillMaxSize().padding(LocalAppInsets.current.content.toPaddingValues())) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                }
                Box(Modifier.weight(1f)) {
                    CheckRow(stringResource(R.string.paper_enabled), book.enabled) { enabled ->
                        change(book.copy(enabled = enabled))
                    }
                }
            }
        }
        HorizontalDivider()
        WallpaperEditor(store,book,layout,change)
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
    val image by key(sheet.uri) {
        produceState<Pair<Photo?, ImageFile?>?>(null) {
            sheet.uri?.let { uri ->
                value=withContext(Dispatchers.IO){ store.photo(uri,1200) to store.fileInfo(uri) }
            }
        }
    }
    val pic=image?.first
    fun set(s: Sheet) {
        val adjusted = pic?.takeIf { s.uri==sheet.uri }?.let {
            s.clampOffset(preview.width,preview.height,it.originalW,it.originalH)
        } ?: s
        change(book.withSheet(slot,adjusted))
    }
    var pickSlot by rememberSaveable { mutableIntStateOf(slot) }
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    val picked: (Uri?) -> Unit = { uri ->
        if (uri != null) {
            val target=pickSlot
            importing=true
            scope.launch {
                val owner=currentCoroutineContext()
                try {
                    withContext(NonCancellable) {
                        val id=withContext(Dispatchers.IO) { store.importPhoto(uri) }
                        if (!owner.isActive) {
                            if(id!=null) store.releaseIfUnused(id)
                        } else if (id!=null) {
                            val latest=store.read()
                            val old=latest.sheets[target]
                            val pose=if(old.mode==Placement.SOLID) store.switchMode(target,old,Placement.STRETCH) else old
                            change(latest.withSheet(target,pose.copy(uri=id)))
                        } else Toast.makeText(context,R.string.box_wallpaper_failed,Toast.LENGTH_SHORT).show()
                    }
                } finally { importing=false }
            }
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), picked)
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), picked)
    val legacyGallery = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if(it.resultCode==Activity.RESULT_OK) picked(it.data?.data)
    }
    val movable = book.enabled && pic!=null && (sheet.mode == Placement.FREE || sheet.mode == Placement.COVER)
    var step by rememberSaveable { mutableIntStateOf(1) }
    var exporting by remember { mutableStateOf(false) }
    val slots = listOf(stringResource(R.string.paper_one),stringResource(R.string.paper_two))
    var tuneExport by rememberSaveable(slot) { mutableStateOf<Boolean?>(null) }
    tuneExport?.let { export ->
        key(slot,export) {
            WallpaperTuningDialog(preview,sheet,pic,book.enabled,
                export,onDismiss={tuneExport=null}) { tone ->
                change(book.withSheet(slot,if(export) sheet.copy(exportTone=tone) else sheet.copy(liveTone=tone)))
                tuneExport=null
            }
        }
    }
    val modes=listOf(R.string.paper_free,R.string.paper_cover,R.string.paper_stretch,R.string.paper_solid).map { stringResource(it) }
    PinnedWallpaperEditor(header={ maxPreviewHeight ->
        Box(Modifier.fillMaxWidth().heightIn(max=maxPreviewHeight),contentAlignment=Alignment.TopCenter) {
            key(slot,sheet.uri) { Preview(pic,preview,sheet,book.enabled,movable) { x,y -> set(sheet.copy(dx=x,dy=y)) } }
        }
        val detail=buildList {
            add(modes[sheet.mode.ordinal])
            if(pic!=null) {
                add("${pic.originalW} × ${pic.originalH} px")
                pic.mime?.substringAfter('/')?.uppercase(Locale.ROOT)?.let(::add)
                image?.second?.bytes?.let { add(Formatter.formatShortFileSize(context,it)) }
            }
        }.joinToString(" · ")
        val name=image?.second?.name ?: stringResource(when {
            sheet.uri==null && sheet.mode==Placement.SOLID -> R.string.paper_solid
            sheet.uri==null -> R.string.paper_empty
            image==null -> R.string.paper_loading
            pic==null -> R.string.paper_unavailable
            else -> R.string.box_wallpaper
        })
        Text("${slots[slot]} · $name",style=MaterialTheme.typography.labelLarge,maxLines=1,overflow=TextOverflow.Ellipsis)
        Text(if(sheet.uri!=null && image!=null && pic==null) stringResource(R.string.paper_unavailable) else detail,
            style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
        if (movable) Text("${sheet.zoom}%    X: ${sheet.dx} px    Y: ${sheet.dy} px",
            style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
    }) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            slots.forEachIndexed { i,title ->
                SegmentedButton(i==slot,{ change(book.copy(manual=i)) },SegmentedButtonDefaults.itemShape(i,2)) { Text(title) }
            }
        }
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled=!importing,onClick={
                pickSlot=slot
                if(ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(context))
                    gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                else try { legacyGallery.launch(Intent(Intent.ACTION_PICK).setType("image/*")) }
                catch(_:ActivityNotFoundException) { files.launch(arrayOf("image/*")) }
            }) {
                Icon(Icons.Default.PhotoLibrary,null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.paper_gallery))
            }
            OutlinedButton(enabled=!importing,onClick={ pickSlot=slot; files.launch(arrayOf("image/*")) }) {
                Icon(Icons.Default.FolderOpen,null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.paper_files))
            }
        }
        Choices(stringResource(R.string.paper_place), sheet.mode.ordinal, modes) { set(store.switchMode(slot,sheet,Placement.entries[it])) }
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
        }
        if(sheet.mode==Placement.SOLID) {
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
        }
        val hasPaper=book.enabled && (sheet.mode==Placement.SOLID || pic!=null)
        OutlinedButton(onClick={tuneExport=false},enabled=hasPaper) {
            Icon(Icons.Default.Tune,null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.paper_grade_live))
        }
        HorizontalDivider()
        Choices(stringResource(R.string.paper_switch),book.rotation.ordinal,listOf(R.string.paper_manual,R.string.paper_timer,
            R.string.paper_solar,R.string.paper_vehicle).map { stringResource(it) }) { change(book.copy(rotation=Rotation.entries[it])) }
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
            Rotation.SOLAR, Rotation.VEHICLE -> {
                if (book.rotation==Rotation.SOLAR) SolarLocationFields(book.region) { change(book.copy(region=it)) }
                Choices(stringResource(R.string.paper_day),book.day,slots) { change(book.copy(day=it)) }
                if (book.rotation==Rotation.VEHICLE) Text(stringResource(R.string.paper_night_slot, slots[1-book.day]),
                    style=MaterialTheme.typography.bodySmall)
            }
            Rotation.MANUAL -> Unit
        }
        HorizontalDivider()
        Text(if (view==null) stringResource(R.string.paper_reference) else
            stringResource(R.string.paper_geometry,view.width,view.height,view.inputWidth,view.inputHeight,view.left,view.bottom),
            style=MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick={tuneExport=true},enabled=hasPaper && view!=null) {
            Icon(Icons.Default.Tune,null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.paper_grade_export))
        }
        Button(enabled=hasPaper && view!=null && !exporting,onClick={
            if(view!=null) {
                exporting=true
                scope.launch {
                    try {
                        val name=withContext(Dispatchers.IO){ store.export(view,sheet,book.enabled) }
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
private fun PinnedWallpaperEditor(header: @Composable (Dp) -> Unit, menu: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal=16.dp)) {
        val previewHeight=(maxHeight*.28f).coerceAtMost(220.dp)
        Column(Modifier.fillMaxSize()) {
            header(previewHeight)
            HorizontalDivider(Modifier.padding(top=4.dp))
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical=8.dp),
                verticalArrangement=Arrangement.spacedBy(8.dp),content=menu)
        }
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
    val corrected=if(enabled && sheet.liveTone.active) paperPreview(view,placed,pic,true,false) else null
    Canvas(Modifier.aspectRatio(view.width.toFloat()/view.height)
        .pointerInput(view,sheet.dx,sheet.dy,movable) {
            if(movable) detectDragGestures(onDragStart={drag=Offset.Zero},onDragCancel={drag=Offset.Zero},
                onDragEnd={moved((sheet.dx+drag.x.roundToInt()).coerceIn(-65536,65536),
                    (sheet.dy+drag.y.roundToInt()).coerceIn(-65536,65536));drag=Offset.Zero}) { change,delta ->
                change.consume()
                drag+=delta/minOf(size.width.toFloat()/view.width,size.height.toFloat()/view.height)
            }
        }) {
        drawWallpaperPreview(view, placed, enabled, pic, corrected, matte, border)
    }
}

internal fun DrawScope.drawWallpaperPreview(view: CastViewport, placed: Sheet, enabled: Boolean,
                                           pic: Photo?, corrected: Bitmap?, matte: Int, border: Int) {
    val scale = minOf(size.width / view.width, size.height / view.height)
    if (scale <= 0) return
    // drawColor fills the native canvas's current clip, not the Compose node's layout bounds.
    drawContext.canvas.nativeCanvas.withClip(0f, 0f, size.width, size.height) {
        drawColor(matte)
        translate((size.width - view.width * scale) / 2, (size.height - view.height * scale) / 2)
        scale(scale, scale)
        clipRect(0f, 0f, view.width.toFloat(), view.height.toFloat())
        if (corrected == null) paintWallpaper(this, view, placed, enabled, pic)
        else drawBitmap(corrected, null, android.graphics.Rect(0, 0, view.width, view.height),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        val box = view.cropBox()
        val pen = android.graphics.Paint().apply {
            color = border
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 2.dp.toPx() / scale
        }
        drawRect(box.x.toFloat(), box.y.toFloat(), (box.x + box.w).toFloat(), (box.y + box.h).toFloat(), pen)
    }
}
