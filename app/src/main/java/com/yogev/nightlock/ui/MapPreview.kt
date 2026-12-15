package com.yogev.nightlock.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.snapshotter.MapSnapshotter

/** A static map image of home with its radius. Rendered off-screen, so it scrolls smoothly in a list. */
@Composable
fun MapPreview(lat: Double, lon: Double, radiusM: Int, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val density = LocalDensity.current.density
    val color = MaterialTheme.colorScheme.primary.toArgb()
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val wDp = maxWidth.value; val hDp = maxHeight.value
        var bmp by remember { mutableStateOf<Bitmap?>(null) }
        var failed by remember { mutableStateOf<String?>(null) }
        var attempt by remember { mutableStateOf(0) }
        DisposableEffect(lat, lon, radiusM, wDp, hDp, color, attempt) {
            failed = null
            var snap: MapSnapshotter? = null
            if (MapUtil.init(ctx)) try {
                val opts = MapSnapshotter.Options(wDp.toInt(), hDp.toInt())
                    .withPixelRatio(density)
                    .withLogo(false)
                    .withStyleBuilder(MapUtil.style().withSource(MapUtil.radiusSource(lat, lon, radiusM.toDouble()))
                        .let { b -> MapUtil.radiusLayers(color).fold(b) { acc, l -> acc.withLayer(l) } })
                    .withCameraPosition(CameraPosition.Builder().target(LatLng(lat, lon))
                        .zoom(MapUtil.zoomFor(lat, radiusM.toDouble(), minOf(wDp, hDp))).build())
                snap = MapSnapshotter(ctx, opts).also { s ->
                    s.start({ bmp = it.bitmap }, { err -> failed = err })
                }
            } catch (t: Throwable) { failed = t.toString() } else failed = "map library unavailable"
            onDispose { snap?.cancel() }
        }
        bmp?.let {
            Image(it.asImageBitmap(), "Map of home", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } ?: if (failed == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        else androidx.compose.foundation.layout.Column(
            Modifier.align(Alignment.BottomCenter).padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            androidx.compose.material3.Text("Map didn't load: $failed",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                maxLines = 3, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            androidx.compose.material3.TextButton(onClick = { attempt++ }) { androidx.compose.material3.Text("Retry") }
        }
        HomePin()
    }
}

/** Pin whose tip sits exactly at the center of its parent. */
@Composable
fun HomePin(size: androidx.compose.ui.unit.Dp = 36.dp) {
    Box(Modifier.offset(y = -size / 2).size(size), contentAlignment = Alignment.Center) {
        Icon(
            androidx.compose.ui.res.painterResource(com.yogev.nightlock.R.drawable.ic_pin), null,
            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.fillMaxSize(),
        )
        Icon(Icons.Filled.Home, null, tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(size * 0.38f).offset(y = -size * 0.08f))
    }
}
