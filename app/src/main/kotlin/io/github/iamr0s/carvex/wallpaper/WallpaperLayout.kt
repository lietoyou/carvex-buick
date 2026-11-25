package io.github.iamr0s.carvex.wallpaper

import io.github.iamr0s.carvex.session.CanvasLayout
import io.github.iamr0s.carvex.session.CastViewport
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.*

internal enum class Placement { FREE, COVER, STRETCH, SOLID }
internal const val PAPER_BASE = 0x0f1115
internal enum class Rotation { MANUAL, TIMER, SOLAR, VEHICLE }
internal enum class Corner(val right:Boolean,val bottom:Boolean) {
    TOP_LEFT(false,false), TOP_RIGHT(true,false), BOTTOM_LEFT(false,true), BOTTOM_RIGHT(true,true)
}

private fun origin(gap:Int, far:Boolean?) = when(far) {
    true -> gap
    false -> 0
    null -> (gap / 2.0).roundToInt()
}

internal data class Sheet(
    val uri: String? = null, val mode: Placement = Placement.STRETCH,
    val zoom: Int = 100, val dx: Int = 0, val dy: Int = 0, val rgb: Int = PAPER_BASE,
    val corner: Corner? = null, val liveTone: Tone = Tone.DEFAULT, val exportTone: Tone = Tone.DEFAULT,
) {
    fun snap(to:Corner) = copy(corner=to,dx=0,dy=0)
    fun rect(w: Int, h: Int, imageW: Int, imageH: Int): Box {
        if (mode == Placement.STRETCH) return Box(0, 0, w, h)
        val scale = zoom / 100.0 * if (mode == Placement.COVER)
            max(w.toDouble() / imageW, h.toDouble() / imageH) else 1.0
        fun axis(outer: Int, inner: Int, offset: Int, far:Boolean?): Int {
            val gap = outer - inner
            val pos = origin(gap,far) + offset
            return if (mode == Placement.COVER && gap <= 0) pos.coerceIn(gap, 0) else pos
        }
        val width = max(1, (imageW * scale).roundToInt())
        val height = max(1, (imageH * scale).roundToInt())
        return Box(axis(w, width, dx,corner?.right), axis(h, height, dy,corner?.bottom), width, height)
    }
    fun clampOffset(w:Int,h:Int,imageW:Int,imageH:Int): Sheet {
        if (mode!=Placement.COVER) return this
        val b=rect(w,h,imageW,imageH)
        return copy(dx=b.x-origin(w-b.w,corner?.right),dy=b.y-origin(h-b.h,corner?.bottom))
    }
}

internal data class Box(val x: Int, val y: Int, val w: Int, val h: Int)
internal fun CastViewport.cropBox() = Box(left, height - bottom - inputHeight, inputWidth, inputHeight)
internal fun CanvasLayout.explicitViewport(): CastViewport? {
    val outer = canvas ?: return null
    val inner = content ?: return null
    return CastViewport(outer.width, outer.height, inner.width, inner.height, left, bottom)
}

internal data class WallpaperBook(
    val enabled: Boolean = true, val sheets: List<Sheet> = listOf(Sheet(), Sheet()),
    val rotation: Rotation = Rotation.MANUAL,
    val manual: Int = 0, val interval: Int = 10, val region: String = "北京", val day: Int = 0,
) {
    fun slot(ms: Long, vehicleNight: Boolean? = null): Int = when (rotation) {
        Rotation.MANUAL -> manual
        Rotation.TIMER -> Math.floorMod(Math.floorDiv(ms, interval.coerceAtLeast(1) * 60_000L), 2L).toInt()
        Rotation.SOLAR -> if (location(region)?.daylight(ms) != false) day else 1 - day
        Rotation.VEHICLE -> when (vehicleNight) {
            false -> day
            true -> 1 - day
            null -> manual
        }
    }
    fun withSheet(index: Int, sheet: Sheet) = copy(sheets = sheets.mapIndexed { i, old -> if (i == index) sheet else old })
}

internal enum class Polar { DAY, NIGHT }
internal data class SolarTimes(val sunrise: Instant?, val sunset: Instant?, val polar: Polar?)

internal data class Coordinates(val lat: Double, val lon: Double) {
    fun storedRegion() = "$lat,$lon"
    private fun utcTimes(date: LocalDate): SolarTimes {
        val a = 2 * PI / 365 * (date.dayOfYear - 0.5)
        val equation = 229.18 * (0.000075 + 0.001868*cos(a) - 0.032077*sin(a) -
            0.014615*cos(2*a) - 0.040849*sin(2*a))
        val dec = 0.006918 - 0.399912*cos(a) + 0.070257*sin(a) - 0.006758*cos(2*a) +
            0.000907*sin(2*a) - 0.002697*cos(3*a) + 0.00148*sin(3*a)
        val latitude = Math.toRadians(lat)
        val c = cos(Math.toRadians(90.833)) / (cos(latitude) * cos(dec)) - tan(latitude)*tan(dec)
        if (c !in -1.0..1.0) return SolarTimes(null,null,if(c < -1.0) Polar.DAY else Polar.NIGHT)
        val span = 4 * Math.toDegrees(acos(c))
        val noon = 720 - 4*lon - equation
        val midnight=date.atStartOfDay().toInstant(ZoneOffset.UTC)
        fun event(minutes:Double)=midnight.plusSeconds(60L*Math.floorMod(minutes.roundToInt(),1440))
        return SolarTimes(event(noon-span),event(noon+span),null)
    }

    fun daylight(ms: Long): Boolean {
        val now=Instant.ofEpochMilli(ms)
        val times=utcTimes(now.atZone(ZoneOffset.UTC).toLocalDate())
        val rise=times.sunrise ?: return true // BOX OFF uses the day slot for both polar cases.
        val set=checkNotNull(times.sunset)
        return if(rise<=set) now>=rise && now<set else now>=rise || now<set
    }

    /** A phone-calendar day can include events from two different UTC dates. */
    fun timesOn(date: LocalDate, zone: ZoneId): SolarTimes {
        val start=date.atStartOfDay(zone).toInstant()
        val end=date.plusDays(1).atStartOfDay(zone).toInstant()
        val first=start.atZone(ZoneOffset.UTC).toLocalDate()
        val last=end.minusNanos(1).atZone(ZoneOffset.UTC).toLocalDate()
        val days=generateSequence(first) { it.plusDays(1) }.takeWhile { it<=last }.map(::utcTimes).toList()
        fun event(select:(SolarTimes)->Instant?)=days.mapNotNull(select).firstOrNull { it>=start && it<end }
        return SolarTimes(event { it.sunrise },event { it.sunset },days.map { it.polar }.distinct().singleOrNull())
    }
}

private val cities = """
    北京,39.9042,116.4074;上海,31.2304,121.4737;广州,23.1291,113.2644;深圳,22.5431,114.0579;天津,39.0842,117.2009;重庆,29.5630,106.5516;成都,30.5728,104.0668;杭州,30.2741,120.1551;南京,32.0603,118.7969;武汉,30.5928,114.3055;西安,34.3416,108.9398;沈阳,41.8057,123.4315;哈尔滨,45.8038,126.535;长春,43.8171,125.3235;济南,36.6512,117.1201;郑州,34.7466,113.6254;石家庄,38.0428,114.5149;太原,37.8706,112.5489;呼和浩特,40.8426,111.7492;兰州,36.0611,103.8343;西宁,36.6171,101.7782;银川,38.4872,106.2309;乌鲁木齐,43.8256,87.6168;拉萨,29.652,91.1721;昆明,25.0389,102.7183;贵阳,26.6477,106.6302;南宁,22.817,108.3665;海口,20.0444,110.1999;福州,26.0745,119.2965;南昌,28.682,115.8579;合肥,31.8206,117.2272;长沙,28.2282,112.9388;香港,22.3193,114.1694;澳门,22.1987,113.5439;台北,25.033,121.5654;高雄,22.6273,120.3014;厦门,24.4798,118.0894;青岛,36.0671,120.3826;大连,38.914,121.6147;苏州,31.2989,120.5853;宁波,29.8683,121.544;无锡,31.4912,120.3119;温州,27.9938,120.6994;东莞,23.0207,113.7518;佛山,23.0219,113.1214;珠海,22.2707,113.5767;三亚,18.2528,109.5119;桂林,25.234,110.18;洛阳,34.6197,112.4539;唐山,39.6304,118.1804;烟台,37.4638,121.4479;常州,31.8112,119.974;徐州,34.2058,117.2841;泉州,24.8741,118.6757;新加坡,1.3521,103.8198;东京,35.6762,139.6503;首尔,37.5665,126.978;伦敦,51.5074,-0.1278;巴黎,48.8566,2.3522;纽约,40.7128,-74.006;洛杉矶,34.0522,-118.2437;悉尼,-33.8688,151.2093
""".trim().split(';').associate {
    val (name, lat, lon) = it.split(',')
    name to Coordinates(lat.toDouble(), lon.toDouble())
}

internal fun coordinateFields(longitude: String, latitude: String): Coordinates? {
    val lon=longitude.trim().toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
    val lat=latitude.trim().toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
    return Coordinates(lat,lon)
}

internal data class PlaceMatch(val name: String, val point: Coordinates)

internal fun localPlaces(text: String): List<PlaceMatch> {
    val query=text.trim().removeSuffix("特别行政区").removeSuffix("市")
    if(query.isBlank()) return emptyList()
    cities[query]?.let { return listOf(PlaceMatch(query,it)) }
    return cities.filterKeys { it.contains(query,ignoreCase=true) }.entries.take(5).map { PlaceMatch(it.key,it.value) }
}

internal fun location(text: String): Coordinates? {
    val name = text.trim()
    cities[name.removeSuffix("特别行政区").removeSuffix("市")]?.let { return it }
    val parts = name.split(Regex("[,，\\s]+"))
    if (parts.size != 2) return null
    return coordinateFields(longitude=parts[1],latitude=parts[0])
}
