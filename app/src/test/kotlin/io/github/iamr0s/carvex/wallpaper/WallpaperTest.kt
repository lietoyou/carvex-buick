package io.github.iamr0s.carvex.wallpaper

import io.github.iamr0s.carvex.session.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class WallpaperTest {
    @Test fun followVehicleUsesTheManualSlotUntilKnownAndHonorsBothDaySlotAssignments() {
        for (day in 0..1) {
            val book=Wallpapers.from(mapOf("paperRotation" to "VEHICLE","paperManual" to 1,"paperDay" to day))
            assertEquals(1,book.slot(0,null))
            assertEquals(day,book.slot(0,false))
            assertEquals(1-day,book.slot(0,true))
            assertEquals(1,book.manual)
        }
        for (rotation in listOf(Rotation.MANUAL,Rotation.TIMER,Rotation.SOLAR)) {
            val book=WallpaperBook(rotation=rotation)
            assertEquals(book.slot(1234,null),book.slot(1234,true))
            assertEquals(book.slot(1234,null),book.slot(1234,false))
        }
    }

    @Test fun liveWallpapersReactWithoutAnotherClockTickOrDuplicateRenders() = runBlocking {
        val day=Sheet(mode=Placement.SOLID,rgb=0xffffff)
        val night=day.copy(rgb=0)
        val book=WallpaperBook(sheets=listOf(day,night),rotation=Rotation.VEHICLE,manual=1)
        val frames=liveSheets(flowOf(0L to book),flowOf(null,false,false,true,true,false)).toList()
        assertEquals(listOf(night,day,night,day).map { true to it },frames)
    }

    @Test fun legacyDocumentBecomesSlotOneAndSlotsStayIndependent() {
        val old=Wallpapers.from(mapOf("wallpaper" to "content://example/old"))
        assertEquals("content://example/old",old.sheets[0].uri)
        assertEquals(Placement.STRETCH,old.sheets[0].mode)
        assertNull(old.sheets[1].uri)
        val two=old.withSheet(1,Sheet(uri="content://example/new",mode=Placement.FREE,dx=21))
        assertEquals(old.sheets[0],two.sheets[0])
        assertEquals(21,two.sheets[1].dx)
    }

    @Test fun retiredOpacitySettingsHaveNoEffectOnEitherSlotOrExport() {
        val slots=mapOf("wallpaper" to "content://gallery/a","wallpaper2" to "content://files/b",
            "paperMode1" to "SOLID","paperColor1" to 0x123456,"paperManual" to 1)
        val restored=Wallpapers.from(slots+mapOf("paperAlpha0" to 0,"paperAlpha1" to 35,"paperExport" to 0))
        assertEquals(Wallpapers.from(slots),restored)
        assertEquals(0x123456,restored.sheets[1].rgb)
        assertEquals(1,restored.manual)
    }

    @Test fun geometryUsesOriginalPixelsAndClampsCoveredEdges() {
        val s=Sheet(mode=Placement.FREE,dx=-10,dy=3)
        assertEquals(Box(40,28,100,50),s.rect(200,100,100,50))
        assertEquals(Box(-10,3,200,100),s.copy(zoom=200).rect(200,100,100,50))
        assertEquals(Box(-100,0,200,100),s.copy(mode=Placement.COVER,dx=-500).rect(100,100,200,100))
        assertEquals(-50,s.copy(mode=Placement.COVER,dx=-500).clampOffset(100,100,200,100).dx)
        assertEquals(Box(0,0,100,100),s.copy(mode=Placement.STRETCH,zoom=300).rect(100,100,200,100))
    }

    @Test fun exportWaitsForBothSizesAndConvertsLowerLeftToTopLeft() {
        val w=CanvasSize(1920,900)
        val h=CanvasSize(1280,720)
        assertNull(CanvasLayout().explicitViewport())
        assertNull(CanvasLayout(content=h).explicitViewport())
        assertNull(CanvasLayout(canvas=w).explicitViewport())
        val view=CanvasLayout(w,h,160,25).explicitViewport()!!
        assertEquals(Box(160,155,1280,720),view.cropBox())
        assertEquals(Box(0,0,1920,900),CastViewport(1920,900,1920,900,0,0).cropBox())
    }

    @Test fun timerSwitchesOnClockBoundariesWithoutReconnecting() {
        val timer=WallpaperBook(rotation=Rotation.TIMER,interval=5,manual=1)
        assertEquals(0,timer.slot(299999))
        assertEquals(1,timer.slot(300000))
        assertEquals(0,timer.slot(600000))
        assertEquals(1,timer.copy(rotation=Rotation.MANUAL).slot(0))
    }

    @Test fun daylightCanSpanUtcMidnightAndHonorsDaySlotIncludingPolarRegions() {
        val sun=WallpaperBook(rotation=Rotation.SOLAR,region="北京市",day=1)
        fun time(clock:String)=Instant.parse("2026-06-21T${clock}:00Z").toEpochMilli()
        assertEquals(1,sun.slot(time("23:55")))
        assertEquals(1,sun.slot(time("04:00")))
        assertEquals(0,sun.slot(time("16:00")))
        assertEquals(0,sun.copy(day=0).slot(time("04:00")))
        assertEquals(1,sun.copy(region="-89, 0").slot(time("16:00")))
        assertEquals(1,sun.copy(region="89，0").slot(time("16:00")))
        assertEquals(location("北京市"),location("39.9042,116.4074"))
        assertNull(location("NaN,0"))
        assertNull(location("上海市123"))
        assertNull(location("0,181"))
    }

    @Test fun longitudeFirstEntryPreservesLegacyCoordinateOrderAndRejectsInvalidPairs() {
        val ny=coordinateFields("-74.0060","40.7128")!!
        assertEquals(location("纽约"),ny)
        assertEquals(ny,location(ny.storedRegion()))
        assertEquals(Coordinates(-90.0,180.0),coordinateFields("180","-90"))
        for ((lon,lat) in listOf("181" to "0","0" to "91","-" to "3","3" to "", "NaN" to "0"))
            assertNull(coordinateFields(lon,lat))
    }

    @Test fun shownEventsFallOnPhoneDateAndMatchBothSwitchMinutes() {
        val beijing=ZoneId.of("Asia/Shanghai")
        val ny=ZoneId.of("America/New_York")
        val summer=LocalDate.of(2026,6,21)
        for((place,zone,date) in listOf(Triple("北京",beijing,summer),Triple("纽约",ny,LocalDate.of(2026,3,8)),
            Triple("纽约",ny,LocalDate.of(2026,11,1)),Triple("北京",ny,summer))) {
            val point=location(place)!!
            val times=point.timesOn(date,zone)
            assertNull(times.polar)
            val rise=times.sunrise!!
            val set=times.sunset!!
            assertEquals(date,rise.atZone(zone).toLocalDate())
            assertEquals(date,set.atZone(zone).toLocalDate())
            assertFalse(point.daylight(rise.toEpochMilli()-1))
            assertTrue(point.daylight(rise.toEpochMilli()))
            assertTrue(point.daylight(set.toEpochMilli()-1))
            assertFalse(point.daylight(set.toEpochMilli()))
        }
        val summerTimes=location("北京")!!.timesOn(summer,beijing)
        assertEquals(4,summerTimes.sunrise!!.atZone(beijing).hour)
        assertEquals(19,summerTimes.sunset!!.atZone(beijing).hour)
        assertEquals(summer.minusDays(1),summerTimes.sunrise.atZone(ZoneId.of("UTC")).toLocalDate())
    }

    @Test fun polarDaysHaveExplicitStatusInsteadOfInventedTimes() {
        val summer=LocalDate.of(2026,6,21)
        val zone=ZoneId.of("Asia/Shanghai")
        assertEquals(SolarTimes(null,null,Polar.DAY),Coordinates(89.0,0.0).timesOn(summer,zone))
        assertEquals(SolarTimes(null,null,Polar.NIGHT),Coordinates(-89.0,0.0).timesOn(summer,zone))
    }

    @Test fun localSearchCanFillBothFieldsAndDisambiguatePartialNames() {
        assertEquals(location("北京"),localPlaces(" 北京市 ").single().point)
        assertTrue(localPlaces("海").map { it.name }.containsAll(listOf("上海","海口")))
        assertTrue(localPlaces("  ").isEmpty())
        assertTrue(localPlaces("not a local place").isEmpty())
    }
}
