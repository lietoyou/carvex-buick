package io.github.iamr0s.carvex.wallpaper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.iamr0s.carvex.session.CastViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WallpaperPixelsTest {
    @Test fun selectedImageCanBeReopenedWithItsOriginalDimensionsAndFileDetails() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val store=Wallpapers(context)
        assertNull(store.photo(null,128))
        val name="wallpaper-test-${System.nanoTime()}.png"
        val resolver=context.contentResolver
        val uri=checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME,name)
            put(MediaStore.Images.Media.MIME_TYPE,"image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH,Environment.DIRECTORY_PICTURES)
            put(MediaStore.Images.Media.IS_PENDING,1)
        }))
        var imported:String?=null
        try {
            val bitmap=Bitmap.createBitmap(320,160,Bitmap.Config.ARGB_8888)
            try { checkNotNull(resolver.openOutputStream(uri)).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) } }
            finally { bitmap.recycle() }
            val id=checkNotNull(store.importPhoto(uri))
            imported=id
            val reopened=Wallpapers(context)
            val file=checkNotNull(reopened.fileInfo(id))
            assertEquals(name,file.name)
            assertTrue(checkNotNull(file.bytes)>0L)
            val pic=checkNotNull(reopened.photo(id,128))
            try {
                assertEquals(320,pic.originalW)
                assertEquals(160,pic.originalH)
                assertEquals("image/png",pic.mime)
                assertTrue(pic.bitmap.width<=128)
            } finally { pic.bitmap.recycle() }
        } finally {
            imported?.let(store::releaseIfUnused)
            resolver.delete(uri,null,null)
        }
    }
    @Test fun exportBeginsAtItsOwnLeftEdgeAndDoesNotInheritLiveGrade() {
        val view=CastViewport(8,8,4,4,3,1)
        val src=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(64,64,64)) }
        val sheet=Sheet(rgb=0,liveTone=Tone.DEFAULT.with(Knob.EXPOSURE,100),
            exportTone=Tone.DEFAULT.with(Knob.EDGE_ON,1).with(Knob.EDGE_LIGHT,50))
        val pic=Photo(src,8,8)
        val live=renderPaper(view,sheet,true,pic,false,8,8)
        val full=renderPaper(view,sheet,true,pic,true,4,4)
        try {
            assertEquals(Color.rgb(128,128,128),live.getPixel(3,3))
            assertEquals(Color.rgb(96,96,96),full.getPixel(0,0))
            assertEquals(Color.rgb(64,64,64),full.getPixel(3,0))
        } finally { live.recycle();full.recycle();src.recycle() }
    }
    @Test fun exportedCropMatchesOutputAndOnlySolidModeUsesSelectedColor() {
        val view=CastViewport(8,8,4,4,1,1)
        val src=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888)
        val full=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888)
        val crop=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888)
        try {
            for(y in 0..7) for(x in 0..7) src.setPixel(x,y,Color.rgb(x*30,y*30,10))
            val pic=Photo(src,8,8)
            val sheet=Sheet(mode=Placement.FREE,rgb=0x123456)
            paintWallpaper(Canvas(full),view,sheet,true,pic)
            val rect=view.cropBox()
            val canvas=Canvas(crop).apply { translate(-rect.x.toFloat(),-rect.y.toFloat()) }
            paintWallpaper(canvas,view,sheet,true,pic)
            for(y in 0..3) for(x in 0..3) assertEquals(src.getPixel(1+x,3+y),crop.getPixel(x,y))
            paintWallpaper(canvas,view,sheet,true,null)
            assertEquals(PAPER_BASE or Color.BLACK,crop.getPixel(2,2))
            paintWallpaper(canvas,view,sheet.copy(mode=Placement.SOLID),true,pic)
            assertEquals(Color.rgb(18,52,86),crop.getPixel(2,2))
            assertEquals(src.getPixel(3,5),full.getPixel(3,5))
        } finally { src.recycle();full.recycle();crop.recycle() }
    }
}
