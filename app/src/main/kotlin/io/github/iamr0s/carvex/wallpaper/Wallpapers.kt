package io.github.iamr0s.carvex.wallpaper

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.edit
import io.github.iamr0s.carvex.session.BackdropSource
import io.github.iamr0s.carvex.session.CastViewport
import io.github.iamr0s.carvex.sessioncore.BridgeStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.*

internal data class Photo(val bitmap: Bitmap, val originalW: Int, val originalH: Int, val mime: String? = null)
internal data class ImageFile(val name: String?, val bytes: Long?)

internal fun liveSheets(books: Flow<Pair<Long, WallpaperBook>>, nights: Flow<Boolean?>) =
    books.combine(nights) { (ms, book), night ->
        book.enabled to book.sheets[book.slot(ms, night)].copy(exportTone=Tone.DEFAULT)
    }.distinctUntilChanged()

internal class Wallpapers(context: Context) : BackdropSource {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("box_projection", Context.MODE_PRIVATE)
    private val resolver = app.contentResolver

    fun read() = from(prefs.all)

    fun switchMode(slot: Int, sheet: Sheet, mode: Placement): Sheet {
        if (mode == sheet.mode) return sheet
        val key = "paperPose$slot.${mode.name}."
        return sheet.copy(mode=mode,zoom=prefs.getInt(key+"zoom",100),
            dx=prefs.getInt(key+"x",0),dy=prefs.getInt(key+"y",0),
            corner=Corner.entries.find { it.name == prefs.getString(key+"corner",null) })
    }

    fun save(book: WallpaperBook) {
        val old = read().sheets.mapNotNull { it.uri }.toSet()
        prefs.edit {
            putBoolean("paperOn", book.enabled)
            putString("paperRotation", book.rotation.name)
            putInt("paperManual", book.manual)
            putInt("paperInterval", book.interval)
            putString("paperRegion", book.region)
            putInt("paperDay", book.day)
            remove("paperExport")
            book.sheets.forEachIndexed { i, s ->
                putString(uriKey(i), s.uri)
                putString("paperMode$i", s.mode.name)
                putInt("paperZoom$i", s.zoom)
                putInt("paperX$i", s.dx)
                putInt("paperY$i", s.dy)
                putInt("paperColor$i", s.rgb)
                remove("paperAlpha$i")
                val pose = "paperPose$i.${s.mode.name}."
                putString(pose+"corner",s.corner?.name)
                for ((key,tone) in listOf("paperLiveTone$i" to s.liveTone,"paperExportTone$i" to s.exportTone)) {
                    if (tone == Tone.DEFAULT) remove(key) else putString(key,tone.pack())
                }
                putInt(pose+"zoom",s.zoom)
                putInt(pose+"x",s.dx)
                putInt(pose+"y",s.dy)
            }
        }
        for (uri in old - book.sheets.mapNotNull { it.uri }.toSet()) releaseIfUnused(uri)
    }

    fun releaseIfUnused(id: String) {
        if (read().sheets.any { it.uri==id }) return
        runCatching {
            val source=Uri.parse(id)
            val imported=privateFile(source)
            if(imported!=null) { imported.delete(); imported.parentFile?.delete() }
            else resolver.releasePersistableUriPermission(source, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private val imports get() = File(app.filesDir,"wallpaper-imports")

    private fun privateFile(uri: Uri): File? {
        if(uri.scheme!="file") return null
        return uri.path?.let { File(it).canonicalFile }?.takeIf { it.parentFile?.parentFile==imports.canonicalFile }
    }

    /** Older gallery apps grant temporary access. Copy only when a durable grant is unavailable. */
    fun importPhoto(uri: Uri): String? {
        if(uri.scheme!="content") return null
        val id=uri.toString()
        val probe=photo(id,128) ?: return null
        probe.bitmap.recycle()
        if(runCatching { resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess)
            return id
        val dir=File(imports,UUID.randomUUID().toString())
        val name=fileInfo(id)?.name.orEmpty().replace(Regex("""[/\\\p{Cntrl}]"""),"_")
            .trim().trim('.').take(60).ifBlank { "image" }
        val file=File(dir,name)
        return try {
            check(dir.mkdirs())
            resolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output ->
                    val buffer=ByteArray(64*1024)
                    var total=0L
                    while(true) {
                        val n=input.read(buffer)
                        if(n<0) break
                        total+=n
                        if(total>128L*1024*1024) throw IOException("Image exceeds private copy limit")
                        output.write(buffer,0,n)
                    }
                }
            } ?: throw IOException("Image stream unavailable")
            Uri.fromFile(file).toString()
        } catch(_:Exception) { file.delete(); dir.delete(); null }
    }

    fun fileInfo(uri: String): ImageFile? = runCatching {
        privateFile(Uri.parse(uri))?.let { return@runCatching ImageFile(it.name,it.length()) }
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        resolver.query(Uri.parse(uri), columns, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val name = c.getColumnIndex(columns[0]).takeIf { it >= 0 }?.let(c::getString)
            val size = c.getColumnIndex(columns[1]).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong)
            ImageFile(name, size?.takeIf { it >= 0 })
        }
    }.getOrNull()

    fun photo(uri: String?, limit: Int): Photo? {
        if (uri == null) return null
        return try {
            val source=Uri.parse(uri)
            fun open() = if(source.scheme=="content") resolver.openInputStream(source) else privateFile(source)?.inputStream()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w < 1 || h < 1) return null
            var sample = 1
            while (max(w,h).toLong() > limit.toLong()*sample || w.toLong()*h/sample/sample > 4_000_000)
                sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            open()?.use { BitmapFactory.decodeStream(it, null, options) }?.let { Photo(it,w,h,bounds.outMimeType) }
        } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
    }

    override fun frames(view: CastViewport, limit: Int) = flow {
        val sessionId = BridgeStore.state.value.id
        val books = flow {
            while (currentCoroutineContext().isActive) {
                emit(System.currentTimeMillis() to read())
                delay(1000)
            }
        }
        var cached: Photo? = null
        var cachedUri: String? = null
        try {
            liveSheets(books, BridgeStore.vehicleNightFor(sessionId)).collect { (enabled, sheet) ->
                val needPhoto = enabled && sheet.mode != Placement.SOLID && sheet.uri != null
                if (!needPhoto || sheet.uri != cachedUri || cached == null) {
                    cached?.bitmap?.recycle()
                    cached = if (needPhoto) photo(sheet.uri, limit) else null
                    cachedUri = sheet.uri
                }
                val scale = minOf(1.0, limit.toDouble()/max(view.width, view.height),
                    sqrt(4_000_000.0 / view.width / view.height))
                val flat = cached==null && !(enabled && sheet.mode==Placement.SOLID && sheet.liveTone.active)
                val w = if (flat) 1 else max(1,(view.width*scale).roundToInt())
                val h = if (flat) 1 else max(1,(view.height*scale).roundToInt())
                val job = currentCoroutineContext()
                val image = renderPaper(view,sheet,enabled,cached,false,w,h) { job.ensureActive() }
                emit(image)
            }
        } finally { cached?.bitmap?.recycle() }
    }

    suspend fun export(view: CastViewport, sheet: Sheet, enabled: Boolean): String {
        val crop = view.cropBox()
        val job = currentCoroutineContext()
        val pic = if (enabled && sheet.mode != Placement.SOLID) checkNotNull(photo(sheet.uri, 8192)) else null
        val bitmap = try {
            renderPaper(view,sheet,enabled,pic,true,crop.w,crop.h) { job.ensureActive() }
        } finally { pic?.bitmap?.recycle() }
        try {
            val name = "CarWith-${crop.w}x${crop.h}-${System.currentTimeMillis()}.png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME,name)
                put(MediaStore.Images.Media.MIME_TYPE,"image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH,"${Environment.DIRECTORY_PICTURES}/BOXOFF")
                put(MediaStore.Images.Media.IS_PENDING,1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values))
            try {
                check(resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) } == true)
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING,0)
                check(resolver.update(uri,values,null,null) > 0)
                return name
            } catch (e: Throwable) {
                resolver.delete(uri,null,null)
                throw e
            }
        } finally { bitmap.recycle() }
    }

    companion object {
        // Slot one deliberately retains the old key and its existing persisted URI permission.
        private fun uriKey(i: Int) = if (i == 0) "wallpaper" else "wallpaper2"
        internal fun from(map: Map<String,*>) : WallpaperBook {
            fun int(key: String, default: Int, range: IntRange) = ((map[key] as? Int) ?: default).coerceIn(range)
            return WallpaperBook(
                enabled = map["paperOn"] as? Boolean ?: true,
                sheets = (0..1).map { i ->
                    val mode=Placement.entries.find { it.name == map["paperMode$i"] } ?: Placement.STRETCH
                    val anchor=map["paperPose$i.${mode.name}.corner"]
                    Sheet(uri = map[uriKey(i)] as? String,mode=mode,
                    zoom = int("paperZoom$i",100,10..400), dx = int("paperX$i",0,-65536..65536),
                    dy = int("paperY$i",0,-65536..65536), rgb = int("paperColor$i",PAPER_BASE,0..0xffffff),
                    corner = Corner.entries.find { it.name == anchor },
                    liveTone=Tone.unpack(map["paperLiveTone$i"] as? String),
                    exportTone=Tone.unpack(map["paperExportTone$i"] as? String)) },
                rotation = Rotation.entries.find { it.name == map["paperRotation"] } ?: Rotation.MANUAL,
                manual = int("paperManual",0,0..1), interval = int("paperInterval",10,1..1440),
                region = map["paperRegion"] as? String ?: "北京", day = int("paperDay",0,0..1),
            )
        }
    }
}

/** Compose at output coordinates first. Export has its own profile and left edge, after cropping. */
internal fun renderPaper(view:CastViewport,sheet:Sheet,enabled:Boolean,pic:Photo?,
                         export:Boolean,w:Int,h:Int,checkActive:()->Unit={}):Bitmap {
    val area=if(export) view.cropBox() else Box(0,0,view.width,view.height)
    val tone=if(export) sheet.exportTone else sheet.liveTone
    val grade=enabled && (sheet.mode==Placement.SOLID || pic!=null) && tone.active
    val image=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    try {
        val canvas=Canvas(image)
        canvas.scale(w.toFloat()/area.w,h.toFloat()/area.h)
        canvas.translate(-area.x.toFloat(),-area.y.toFloat())
        paintWallpaper(canvas,view,sheet,enabled,pic)
        if(grade) {
            val rows=ToneRows(tone,w)
            val row=IntArray(w)
            for(y in 0 until h) {
                if(y%8==0) checkActive()
                image.getPixels(row,0,w,0,y,w,1)
                rows.apply(row)
                image.setPixels(row,0,w,0,y,w,1)
            }
        }
        return image
    } catch(t:Throwable) { image.recycle(); throw t }
}

internal fun paintWallpaper(canvas: Canvas, view: CastViewport, sheet: Sheet, enabled: Boolean, pic: Photo?) {
    val solid = enabled && sheet.mode == Placement.SOLID
    canvas.drawColor((if (solid) sheet.rgb else PAPER_BASE) or 0xff000000.toInt())
    if (enabled && !solid && pic != null) {
        val b = sheet.rect(view.width,view.height,pic.originalW,pic.originalH)
        canvas.drawBitmap(pic.bitmap,null,RectF(b.x.toFloat(),b.y.toFloat(),b.x.toFloat()+b.w,b.y.toFloat()+b.h),Paint(Paint.FILTER_BITMAP_FLAG))
    }
}
