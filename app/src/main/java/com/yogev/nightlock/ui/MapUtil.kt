package com.yogev.nightlock.ui

import android.content.Context
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

/** Map helpers. Tiles: OpenFreeMap (free, no API key; data © OpenStreetMap contributors). */
object MapUtil {
    const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
    const val SOURCE = "home-radius"

    /** False where the native map library can't load (e.g. JVM tests); callers show a fallback. */
    fun init(ctx: Context): Boolean = try { MapLibre.getInstance(ctx); true } catch (_: Throwable) { false }

    /** A circle of [radiusM] meters around a point, as a 64-sided polygon. */
    fun circle(lat: Double, lon: Double, radiusM: Double): Polygon {
        val r = radiusM / 6_371_000.0
        val la = Math.toRadians(lat); val lo = Math.toRadians(lon)
        val pts = (0..64).map { i ->
            val b = 2 * PI * i / 64
            val pLat = asin(sin(la) * cos(r) + cos(la) * sin(r) * cos(b))
            val pLon = lo + atan2(sin(b) * sin(r) * cos(la), cos(r) - sin(la) * sin(pLat))
            Point.fromLngLat(Math.toDegrees(pLon), Math.toDegrees(pLat))
        }
        return Polygon.fromLngLats(listOf(pts))
    }

    fun radiusSource(lat: Double, lon: Double, radiusM: Double) =
        GeoJsonSource(SOURCE, circle(lat, lon, radiusM))

    fun radiusLayers(color: Int) = listOf(
        FillLayer("$SOURCE-fill", SOURCE).withProperties(
            PropertyFactory.fillColor(color), PropertyFactory.fillOpacity(0.18f)),
        LineLayer("$SOURCE-line", SOURCE).withProperties(
            PropertyFactory.lineColor(color), PropertyFactory.lineWidth(2f)),
    )

    fun style(): Style.Builder = Style.Builder().fromUri(STYLE_URL)

    /** Zoom at which a circle of [radiusM] spans [fraction] of a [widthDp]-wide map. */
    fun zoomFor(lat: Double, radiusM: Double, widthDp: Float, fraction: Double = 0.55): Double {
        val metersPerDpAtZ0 = 78_271.517 * cos(Math.toRadians(lat))
        val want = 2 * radiusM / (widthDp * fraction)
        return (ln(metersPerDpAtZ0 / want) / ln(2.0)).coerceIn(2.0, 19.0)
    }
}
