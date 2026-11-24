package io.github.iamr0s.carvex.wallpaper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.iamr0s.carvex.session.CastViewport
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WallpaperPixelsTest {
    @Test fun exportedCropMatchesSamePixelsOfOutputAndUsesOnlyRequestedOpacity() {
        val view=CastViewport(8,8,4,4,1,1)
        val src=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888)
        val full=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888)
        val crop=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888)
        try {
            for(y in 0..7) for(x in 0..7) src.setPixel(x,y,Color.rgb(x*30,y*30,10))
            val pic=Photo(src,8,8)
            val sheet=Sheet(mode=Placement.FREE,rgb=0x123456)
            paintWallpaper(Canvas(full),view,sheet,true,pic,100)
            val rect=view.cropBox()
            val canvas=Canvas(crop).apply { translate(-rect.x.toFloat(),-rect.y.toFloat()) }
            paintWallpaper(canvas,view,sheet,true,pic,100)
            for(y in 0..3) for(x in 0..3) assertEquals(src.getPixel(1+x,3+y),crop.getPixel(x,y))
            paintWallpaper(canvas,view,sheet,true,pic,0)
            assertEquals(Color.rgb(18,52,86),crop.getPixel(2,2))
            assertEquals(src.getPixel(3,5),full.getPixel(3,5))
        } finally { src.recycle();full.recycle();crop.recycle() }
    }
}
