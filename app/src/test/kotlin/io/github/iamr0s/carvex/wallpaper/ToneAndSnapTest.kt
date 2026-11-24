package io.github.iamr0s.carvex.wallpaper

import org.junit.Assert.*
import org.junit.Test

class ToneAndSnapTest {
    private fun gray(v:Int)=0xff000000.toInt() or (v shl 16) or (v shl 8) or v
    private fun pixels(t:Tone,vararg colors:Int)=colors.clone().also { ToneRows(t,it.size).apply(it) }

    @Test fun allCornersAlignWithOddGapsAndOversizedSource() {
        for(mode in listOf(Placement.FREE,Placement.COVER)) for(zoom in listOf(70,100,250)) {
            val s=Sheet(mode=mode,zoom=zoom,dx=16,dy=-5)
            for((w,h) in listOf(101 to 81, 200 to 120)) for(c in Corner.entries) {
                val b=s.snap(c).rect(w,h,120,61)
                assertEquals(if(c.right) w-b.w else 0,b.x)
                assertEquals(if(c.bottom) h-b.h else 0,b.y)
            }
        }
    }

    @Test fun nudgeUsesSnappedOriginAndStillClampsCover() {
        val s=Sheet(mode=Placement.COVER).snap(Corner.BOTTOM_RIGHT)
        val n=s.copy(dx=7,dy=12).clampOffset(100,100,200,100)
        assertEquals(7,n.dx)
        assertEquals(0,n.dy)
        assertEquals(Box(-93,0,200,100),n.rect(100,100,200,100))
        assertEquals(Box(0,0,200,100),s.copy(dx=1000).clampOffset(100,100,200,100).rect(100,100,200,100))
        assertEquals(Box(-50,0,200,100),s.copy(corner=null).rect(100,100,200,100))
    }

    @Test fun slotAndDestinationProfilesSurviveReadWithoutContaminatingLegacyDefaults() {
        val a=Tone.DEFAULT.with(Knob.EXPOSURE,75)
        val b=Tone.DEFAULT.with(Knob.SHADOWS,-16)
        val c=Tone.DEFAULT.widePreset()
        val d=Tone.DEFAULT.with(Knob.WARMTH,75)
        val book=Wallpapers.from(mapOf("paperMode0" to "COVER","paperPose0.COVER.corner" to "TOP_RIGHT",
            "paperLiveTone0" to a.pack(),"paperExportTone0" to b.pack(),"paperLiveTone1" to c.pack(),"paperExportTone1" to d.pack()))
        assertEquals(listOf(a,b,c,d),book.sheets.flatMap { listOf(it.liveTone,it.exportTone) })
        assertEquals(Corner.TOP_RIGHT,book.sheets[0].corner)
        assertNull(book.sheets[1].corner)
        val legacy=Wallpapers.from(mapOf("wallpaper" to "content://old"))
        assertTrue(legacy.sheets.all { it.liveTone==Tone.DEFAULT && it.exportTone==Tone.DEFAULT && it.corner==null })
        assertEquals(Tone.DEFAULT,Tone.unpack("bad"))
        assertEquals(Tone.DEFAULT,Tone.unpack(Tone.DEFAULT.pack().replaceFirst("0","?")))
        assertEquals(200,Tone.unpack(Tone.DEFAULT.pack().replaceFirst("0","900"))[Knob.EXPOSURE])
    }

    @Test fun neutralIsExactAndGlobalControlsUseBoxOffScales() {
        val source=intArrayOf(gray(0),gray(1),0xff1abe57.toInt(),gray(127),gray(255))
        assertArrayEquals(source,pixels(Tone.DEFAULT,*source))
        val t=Tone.DEFAULT
        assertEquals(gray(128),pixels(t.with(Knob.EXPOSURE,100),gray(64)).single())
        assertEquals(gray(16),pixels(t.with(Knob.GAMMA,200),gray(64)).single())
        assertEquals(gray(54),pixels(t.with(Knob.SATURATION,-100),0xffff0000.toInt()).single())
        assertEquals(gray(128),pixels(t.with(Knob.CONTRAST,-100),gray(0)).single())
        assertEquals(gray(255),pixels(t.with(Knob.BRIGHTNESS,100),gray(12)).single())
        assertEquals(0xff786654.toInt(),pixels(t.with(Knob.WARMTH,100),gray(102)).single())
        assertTrue((pixels(t.with(Knob.SHADOWS,100),gray(50)).single() and 255)>50)
        assertTrue((pixels(t.with(Knob.HIGHLIGHTS,-100),gray(200)).single() and 255)<200)
    }

    @Test fun edgeBlendsOnlyInsideConfiguredWidthAndResetsSeparately() {
        val t=Tone.DEFAULT.with(Knob.EDGE_ON,1).with(Knob.EDGE_WIDTH,50).with(Knob.EDGE_LIGHT,50)
        val p=pixels(t,*IntArray(5){gray(100)})
        assertArrayEquals(intArrayOf(gray(150),gray(125),gray(100),gray(100),gray(100)),p)
        assertEquals(gray(113),pixels(t.with(Knob.EDGE_CURVE,200),*IntArray(5){gray(100)})[1])
        val original=0xff2080a0.toInt()
        assertNotEquals(original,pixels(t.with(Knob.EDGE_LIGHT,0).with(Knob.EDGE_SAT,-100),original).single())
        assertEquals(25,t.resetEdge()[Knob.EDGE_LIGHT])
        assertEquals(1,t.resetEdge()[Knob.EDGE_ON])
    }

    @Test fun maskGradientSoftKneeAndPresetAreIndependentOfGlobalCorrection() {
        val t=Tone.DEFAULT.with(Knob.MASK_ON,1)
        assertEquals(gray(80),pixels(t,gray(64)).single())
        val p=pixels(t.with(Knob.MASK_GRADIENT,1),gray(64),gray(64),gray(64))
        assertTrue((p.first() and 255)>(p.last() and 255))
        assertEquals(gray(255),pixels(t.with(Knob.PROTECT,0),gray(235)).single())
        assertTrue((pixels(t,gray(235)).single() and 255) in 235..254)
        assertEquals(gray(64),pixels(t.with(Knob.MASK_STRENGTH,0),gray(64)).single())
        val preset=t.with(Knob.EXPOSURE,-50).widePreset()
        assertEquals(-50,preset[Knob.EXPOSURE])
        assertTrue(listOf(Knob.MASK_ON,Knob.MASK_GRADIENT,Knob.EDGE_ON,Knob.PROTECT).all{preset[it]==1})
        assertFalse(Tone.DEFAULT.active)
    }
}
