package com.yogev.nightlock

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.yogev.nightlock.ui.Fmt
import com.yogev.nightlock.ui.HomePin
import com.yogev.nightlock.ui.LocationFetcher
import com.yogev.nightlock.ui.MapUtil
import com.yogev.nightlock.ui.NightLockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.sources.GeoJsonSource
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Full-screen "move the map under the pin" picker for a place: location, radius and name. */
class MapPickerActivity : ComponentActivity() {

    data class Result(val lat: Double, val lon: Double, val radiusM: Int, val name: String)

    /** Launch contract: input = the place being edited (lat/lon NaN for a new one). */
    class Contract : ActivityResultContract<Result, Result?>() {
        override fun createIntent(context: Context, input: Result) =
            Intent(context, MapPickerActivity::class.java)
                .putExtra("lat", input.lat).putExtra("lon", input.lon).putExtra("radius", input.radiusM)
                .putExtra("name", input.name)

        override fun parseResult(resultCode: Int, intent: Intent?) =
            if (resultCode != RESULT_OK || intent == null) null
            else Result(intent.getDoubleExtra("lat", 0.0), intent.getDoubleExtra("lon", 0.0),
                intent.getIntExtra("radius", 150), intent.getStringExtra("name").orEmpty())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Enforcer.isLocked(this) || !MapUtil.init(this)) { finish(); return }
        enableEdgeToEdge()
        val start = Result(
            intent.getDoubleExtra("lat", Double.NaN), intent.getDoubleExtra("lon", Double.NaN),
            intent.getIntExtra("radius", 150), intent.getStringExtra("name") ?: "Home",
        )
        setContent {
            NightLockTheme {
                PickerScreen(start, onBack = ::finish, onDone = { r ->
                    setResult(RESULT_OK, Intent().putExtra("lat", r.lat).putExtra("lon", r.lon)
                        .putExtra("radius", r.radiusM).putExtra("name", r.name))
                    finish()
                })
            }
        }
    }
}

private data class SearchHit(val name: String, val lat: Double, val lon: Double)

/** OpenStreetMap Nominatim search (one request per submitted query, per its usage policy). */
private suspend fun searchPlaces(q: String): List<SearchHit> = withContext(Dispatchers.IO) {
    val url = URL("https://nominatim.openstreetmap.org/search?format=jsonv2&limit=6&q=" + URLEncoder.encode(q, "UTF-8"))
    val c = url.openConnection() as HttpURLConnection
    try {
        c.setRequestProperty("User-Agent", "NightLock-Android/${BuildConfigLite.VERSION}")
        c.setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag())
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        val arr = JSONArray(c.inputStream.bufferedReader().readText())
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            SearchHit(o.getString("display_name"), o.getString("lat").toDouble(), o.getString("lon").toDouble())
        }
    } finally { c.disconnect() }
}

private object BuildConfigLite { const val VERSION = "2.7.1" }

@SuppressLint("MissingPermission")
private fun lastKnown(ctx: Context): LatLng? {
    if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
    val lm = ctx.getSystemService(LocationManager::class.java)
    return lm.allProviders.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
        .maxByOrNull { it.time }?.let { LatLng(it.latitude, it.longitude) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickerScreen(start: MapPickerActivity.Result, onBack: () -> Unit, onDone: (MapPickerActivity.Result) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val color = MaterialTheme.colorScheme.primary.toArgb()

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var mapError by remember { mutableStateOf<String?>(null) }
    var styleLoaded by remember { mutableStateOf(false) }
    var center by remember { mutableStateOf<LatLng?>(null) }
    var radius by remember { mutableStateOf(start.radiusM) }
    var name by remember { mutableStateOf(start.name) }
    var source by remember { mutableStateOf<GeoJsonSource?>(null) }

    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }

    val fetcher = remember { LocationFetcher(ctx) }
    var locating by remember { mutableStateOf(false) }

    fun moveTo(p: LatLng, zoom: Double? = null, animate: Boolean = true) {
        val m = map ?: return
        val z = zoom ?: maxOf(m.cameraPosition.zoom, MapUtil.zoomFor(p.latitude, radius.toDouble(), 360f))
        val u = CameraUpdateFactory.newLatLngZoom(p, z)
        if (animate) m.animateCamera(u, 600) else m.moveCamera(u)
    }

    fun updateCircle() {
        val c = map?.cameraPosition?.target ?: return
        center = c
        source?.setGeoJson(MapUtil.circle(c.latitude, c.longitude, radius.toDouble()))
    }

    fun locate() {
        locating = true
        fetcher.fetch(timeoutMs = 15_000, onProgress = { moveTo(LatLng(it.latitude, it.longitude)) }) { loc ->
            locating = false
            loc?.let { moveTo(LatLng(it.latitude, it.longitude)) }
        }
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) locate() }
    fun onMyLocation() {
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) locate()
        else permLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun search() {
        val q = query.trim(); if (q.isEmpty()) return
        focus.clearFocus()
        searching = true; searchError = null
        scope.launch {
            try {
                results = searchPlaces(q)
                if (results.isEmpty()) searchError = "No results for \"$q\""
            } catch (e: Exception) {
                searchError = "Search failed. Check your connection."
            } finally { searching = false }
        }
    }

    // ---- map view with lifecycle
    val mapView = remember {
        MapView(ctx).apply {
            onCreate(null)
            addOnDidFailLoadingMapListener { msg -> mapError = msg ?: "unknown error" }
            addOnDidFinishLoadingStyleListener { mapError = null; styleLoaded = true }
        }
    }
    DisposableEffect(Unit) {
        mapView.onStart(); mapView.onResume()
        onDispose { fetcher.cancel(); mapView.onPause(); mapView.onStop(); mapView.onDestroy() }
    }
    LaunchedEffect(Unit) {
        mapView.getMapAsync { m ->
            m.uiSettings.isRotateGesturesEnabled = false
            m.uiSettings.isTiltGesturesEnabled = false
            m.uiSettings.isCompassEnabled = false
            m.uiSettings.isLogoEnabled = false
            val initial = if (!start.lat.isNaN()) LatLng(start.lat, start.lon) else lastKnown(ctx)
            m.cameraPosition = CameraPosition.Builder()
                .target(initial ?: LatLng(31.5, 34.9))
                .zoom(if (initial != null) MapUtil.zoomFor(initial.latitude, start.radiusM.toDouble(), 360f) else 6.0)
                .build()
            m.setStyle(MapUtil.style()) { style ->
                val t = m.cameraPosition.target!!
                val src = MapUtil.radiusSource(t.latitude, t.longitude, radius.toDouble())
                style.addSource(src)
                MapUtil.radiusLayers(color).forEach { style.addLayer(it) }
                source = src
                updateCircle()
            }
            m.addOnCameraMoveListener { updateCircle() }
            m.addOnCameraIdleListener { updateCircle() }
            map = m
            if (initial == null) onMyLocation()
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ mapView }, Modifier.fillMaxSize())

        if (!styleLoaded && mapError == null) {
            Surface(
                shape = MaterialTheme.shapes.large, tonalElevation = 3.dp,
                modifier = Modifier.align(Alignment.Center).padding(top = 140.dp),
            ) {
                Row(Modifier.padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(12.dp))
                    Text("Loading map…", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        mapError?.let { err ->
            Surface(
                shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.align(Alignment.Center).padding(32.dp),
            ) {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("The map didn't load", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(err, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = {
                        mapError = null
                        map?.let { m ->
                            m.setStyle(MapUtil.style()) { style ->
                                val t = m.cameraPosition.target!!
                                val src = MapUtil.radiusSource(t.latitude, t.longitude, radius.toDouble())
                                style.addSource(src)
                                MapUtil.radiusLayers(color).forEach { style.addLayer(it) }
                                source = src
                                updateCircle()
                            }
                        }
                    }) { Text("Retry") }
                }
            }
        }

        // Fixed pin in the middle: the map moves under it.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { HomePin(44.dp) }

        // ---- top: back + search
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp)) {
            Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 3.dp, shadowElevation = 6.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    TextField(
                        value = query, onValueChange = { query = it; if (it.isEmpty()) { results = emptyList(); searchError = null } },
                        placeholder = { Text("Search address") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search() }),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        ),
                    )
                    when {
                        searching -> CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
                        query.isNotEmpty() -> IconButton(onClick = { query = ""; results = emptyList(); searchError = null }) {
                            Icon(Icons.Filled.Clear, "Clear")
                        }
                        else -> IconButton(onClick = ::search) { Icon(Icons.Filled.Search, "Search") }
                    }
                }
            }
            if (results.isNotEmpty() || searchError != null) {
                Spacer(Modifier.height(8.dp))
                Surface(shape = MaterialTheme.shapes.large, tonalElevation = 3.dp, shadowElevation = 6.dp) {
                    if (searchError != null) Text(searchError!!, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                    else LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(results) { p ->
                            ListItem(
                                onClick = {
                                    results = emptyList()
                                    moveTo(LatLng(p.lat, p.lon), MapUtil.zoomFor(p.lat, radius.toDouble(), 360f))
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                leadingContent = { Icon(Icons.Filled.Place, null) },
                            ) { Text(p.name, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }

        // ---- bottom: my-location FAB + radius + confirm
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            SmallFloatingActionButton(
                onClick = ::onMyLocation,
                modifier = Modifier.align(Alignment.End).padding(16.dp),
            ) {
                if (locating) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Icon(Icons.Filled.LocationOn, "My location")
            }
            Surface(
                shape = MaterialTheme.shapes.extraLarge.copy(
                    bottomStart = androidx.compose.foundation.shape.CornerSize(0.dp),
                    bottomEnd = androidx.compose.foundation.shape.CornerSize(0.dp)),
                tonalElevation = 3.dp, shadowElevation = 8.dp,
            ) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(24.dp, 20.dp, 24.dp, 16.dp)) {
                    Text("Move the map to put the pin on the place", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    androidx.compose.material3.OutlinedTextField(
                        value = name, onValueChange = { name = it.take(40) },
                        label = { Text("Name") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Radius", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text(Fmt.distance(radius.toFloat()), style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary)
                    }
                    val slider = rememberSliderState(radius.toFloat(), 37, 50f..1000f)
                    Slider(state = slider, onValueChange = {
                        slider.value = it; radius = (it / 25).toInt() * 25; updateCircle()
                    })
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("© OpenStreetMap", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Button(
                            enabled = center != null,
                            onClick = { center?.let {
                                onDone(MapPickerActivity.Result(it.latitude, it.longitude, radius, name.trim().ifEmpty { "Place" }))
                            } },
                        ) { Text("Save place") }
                    }
                }
            }
        }
    }
}
