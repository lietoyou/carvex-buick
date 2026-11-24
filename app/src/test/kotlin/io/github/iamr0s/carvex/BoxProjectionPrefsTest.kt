package io.github.iamr0s.carvex

import io.github.iamr0s.carvex.session.CanvasLayout
import io.github.iamr0s.carvex.session.CanvasSize
import org.junit.Assert.*
import org.junit.Test

class BoxProjectionPrefsTest {
    private val legacy=mapOf("width" to 3082,"height" to 814,"inputWidth" to 2400,
        "inputHeight" to 720,"left" to 340,"top" to 54)

    @Test fun freshAndDisabledLegacyLayoutsFollowReceiver(){
        assertEquals(CanvasLayout(),BoxProjectionPrefs.storedLayout(emptyMap<String,Int>()))
        assertEquals(CanvasLayout(),BoxProjectionPrefs.storedLayout(mapOf("enabled" to true)))
        assertEquals(CanvasLayout(),BoxProjectionPrefs.storedLayout(legacy+("enabled" to false)))
    }
    @Test fun explicitLegacyGeometryKeepsItsPhysicalPosition(){
        val custom=CanvasLayout(CanvasSize(3082,814),CanvasSize(2400,720),340,40)
        assertEquals(custom,BoxProjectionPrefs.storedLayout(legacy))
        assertEquals(custom.copy(bottom=11),BoxProjectionPrefs.storedLayout(legacy+("bottom" to 11)))
        assertEquals(CanvasLayout(),BoxProjectionPrefs.storedLayout(legacy+("top" to 95)))
    }
    @Test fun draftRequiresCompleteDimensionPairsAndAnInBoundsRectangle(){
        val auto=BoxProjectionPrefs.parse(listOf("","","","","",""))
        assertEquals(CanvasLayout(),auto)
        assertNull(BoxProjectionPrefs.parse(listOf("1920","","","","0","0")))
        assertNull(BoxProjectionPrefs.parse(listOf("","","","","1","0")))
        assertNull(BoxProjectionPrefs.parse(listOf("1920","720","1280","720","0","1")))
        assertNull(BoxProjectionPrefs.parse(listOf("1919","720","1280","720","0","0")))
        assertEquals(CanvasLayout(content=CanvasSize(1279,719),left=3,bottom=5),
            BoxProjectionPrefs.parse(listOf("","","1279","719","3","5")))
    }
    @Test fun videoSizeFieldsKeepBothSizesAndLowerLeftCoordinatesInOrder(){
        val layout=CanvasLayout(CanvasSize(1920,1080),CanvasSize(1280,720),640,360)
        val fields=listOf("1920","1080","1280","720","640","360")
        assertEquals(fields,BoxProjectionPrefs.numbers(layout).map{it.toString()})
        assertEquals(layout,BoxProjectionPrefs.parse(fields))
        assertNull(BoxProjectionPrefs.parse(fields.dropLast(1)+"361"))
    }
}
