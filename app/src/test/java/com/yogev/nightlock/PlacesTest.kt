package com.yogev.nightlock

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlacesTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val home = Place("Home", 32.0790, 34.7760, 150)
    private val partner = Place("Partner", 32.1700, 34.8400, 150) // ~11 km away
    private val s = Settings(places = listOf(home, partner))

    private fun at(lat: Double, lon: Double, acc: Float = 10f) = Store(ctx).apply {
        lastFixLat = lat; lastFixLon = lon; lastFixAccuracy = acc; lastFixTime = System.currentTimeMillis()
    }

    @Test fun atAnyPlaceCountsAsHome() {
        val now = System.currentTimeMillis()
        assertTrue(Enforcer.atHome(at(home.lat, home.lon), s, now))
        assertTrue(Enforcer.atHome(at(partner.lat, partner.lon), s, now))
        assertFalse(Enforcer.atHome(at(31.0, 35.0), s, now))
    }

    @Test fun clearlyAwayOnlyWhenOutsideAllPlaces() {
        val now = System.currentTimeMillis()
        assertFalse(Enforcer.clearlyAway(at(partner.lat, partner.lon), s, now))
        assertTrue(Enforcer.clearlyAway(at(31.0, 35.0), s, now))
    }

    @Test fun nearestPrefersThePlaceYoureIn() {
        val (p, d) = Enforcer.nearest(at(partner.lat, partner.lon), s)!!
        assertEquals(partner, p)
        assertTrue(d < 1f)
    }
}
