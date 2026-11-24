package io.github.iamr0s.carvex.ui.page

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.wallpaper.*
import kotlinx.coroutines.*
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Composable
internal fun SolarLocationFields(region: String, onRegion: (String) -> Unit) {
    val context=LocalContext.current
    val initial=remember(region) { location(region) }
    var lon by rememberSaveable { mutableStateOf(initial?.lon?.toString().orEmpty()) }
    var lat by rememberSaveable { mutableStateOf(initial?.lat?.toString().orEmpty()) }
    var query by rememberSaveable { mutableStateOf("") }
    var request by remember { mutableStateOf<String?>(null) }
    var matches by remember { mutableStateOf(emptyList<PlaceMatch>()) }
    var message by remember { mutableIntStateOf(0) }
    val save by rememberUpdatedState(onRegion)
    fun resetSearch() { request=null; matches=emptyList(); message=0 }
    fun applyPoint(point: Coordinates) {
        lon=point.lon.toString(); lat=point.lat.toString()
        save(point.storedRegion())
        resetSearch()
    }
    fun edit(x: String, y: String) {
        resetSearch()
        lon=x; lat=y
        coordinateFields(longitude=x,latitude=y)?.let { save(it.storedRegion()) }
    }
    fun search() {
        if(query.isNotBlank() && request==null) {
            matches=emptyList(); message=0; request=query.trim()
        }
    }
    LaunchedEffect(request) {
        val term=request ?: return@LaunchedEffect
        try {
            val result=withTimeoutOrNull(12_000) { findPlaces(context,term) }
            if(request!=term) return@LaunchedEffect
            when {
                result==null -> message=R.string.paper_search_unavailable
                result.isEmpty() -> message=R.string.paper_no_place
                result.size==1 -> applyPoint(result.single().point)
                else -> matches=result
            }
        } catch(e:CancellationException) { throw e }
        catch(_:IOException) { if(request==term) message=R.string.paper_search_unavailable }
        catch(_:RuntimeException) { if(request==term) message=R.string.paper_search_unavailable }
        if(request==term) request=null
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        for (longitude in listOf(true,false)) {
            val value=if(longitude) lon else lat
            val limit=if(longitude) 180.0 else 90.0
            val invalid=value.toDoubleOrNull()?.let { it !in -limit..limit } ?: true
            OutlinedTextField(value,{ raw ->
                if(raw.length<=32) {
                    if(longitude) edit(raw,lat) else edit(lon,raw)
                }
            },modifier=Modifier.weight(1f),label={ Text(stringResource(if(longitude) R.string.paper_lon else R.string.paper_lat)) },
                isError=invalid,singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Ascii,
                    imeAction=if(longitude) ImeAction.Next else ImeAction.Done))
        }
    }
    coordinateFields(longitude=lon,latitude=lat)?.let { SolarTimesReadout(it) }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(query,{ query=it.take(128); resetSearch() },label={ Text(stringResource(R.string.paper_place_name)) },
            modifier=Modifier.weight(1f),singleLine=true,keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={search()}))
        val label=stringResource(R.string.paper_search)
        FilledTonalIconButton(onClick=::search,enabled=query.isNotBlank() && request==null) {
            if(request!=null) CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
            else Icon(Icons.Default.Search,label)
        }
    }
    if(message!=0) Text(stringResource(message),style=MaterialTheme.typography.bodySmall)
    matches.forEach { match ->
        TextButton(onClick={ applyPoint(match.point) }) { Text(match.name) }
    }
}

@Composable
private fun SolarTimesReadout(point: Coordinates) {
    fun phoneDay()=ZoneId.systemDefault().let { LocalDate.now(it) to it }
    val owner=LocalLifecycleOwner.current
    val day by produceState(phoneDay(),owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while(isActive) {
                value=phoneDay()
                delay(60_000L-Math.floorMod(System.currentTimeMillis(),60_000L))
            }
        }
    }
    val (date,zone)=day
    val times=remember(point,date,zone) { point.timesOn(date,zone) }
    val locale=LocalConfiguration.current.locales[0]
    val dateText=remember(date,locale) { date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)) }
    val clock=remember(zone,locale) { DateTimeFormatter.ofPattern("HH:mm",locale).withZone(zone) }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(2.dp)) {
        Text(stringResource(R.string.paper_solar_date,dateText,zone.id),style=MaterialTheme.typography.bodySmall)
        when(times.polar) {
            Polar.DAY -> Text(stringResource(R.string.paper_polar_day))
            Polar.NIGHT -> Text(stringResource(R.string.paper_polar_night))
            null -> Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                val none=stringResource(R.string.paper_no_event)
                Text(stringResource(R.string.paper_sunrise,times.sunrise?.let(clock::format) ?: none),Modifier.weight(1f))
                Text(stringResource(R.string.paper_sunset,times.sunset?.let(clock::format) ?: none),Modifier.weight(1f))
            }
        }
    }
}

private suspend fun findPlaces(context: Context, term: String): List<PlaceMatch> {
    val local=localPlaces(term)
    if (local.isNotEmpty()) return local
    if(!Geocoder.isPresent()) throw IOException("No geocoder")
    val geocoder=Geocoder(context)
    val addresses=if(Build.VERSION.SDK_INT>=33) {
        suspendCancellableCoroutine<List<Address>> { cont ->
            geocoder.getFromLocationName(term,5,object:Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) { cont.resume(addresses) }
                override fun onError(errorMessage: String?) { cont.resumeWithException(IOException(errorMessage)) }
            })
        }
    } else {
        @Suppress("DEPRECATION")
        runInterruptible(Dispatchers.IO) { geocoder.getFromLocationName(term,5).orEmpty() }
    }
    return addresses.mapNotNull { address ->
        if(!address.hasLongitude() || !address.hasLatitude()) return@mapNotNull null
        val point=coordinateFields(address.longitude.toString(),address.latitude.toString()) ?: return@mapNotNull null
        PlaceMatch(address.getAddressLine(0) ?: "$term (${point.lon}, ${point.lat})",point)
    }.distinctBy { it.point }
}
