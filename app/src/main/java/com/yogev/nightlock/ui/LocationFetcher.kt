package com.yogev.nightlock.ui

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper

/** Listens to GPS + network for up to [timeoutMs] and returns the most accurate fix (stops early at ≤ 20 m). */
class LocationFetcher(ctx: Context) {
    private val lm = ctx.getSystemService(LocationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var listener: LocationListener? = null

    @SuppressLint("MissingPermission")
    fun fetch(timeoutMs: Long = 25_000, onProgress: (Location) -> Unit, onDone: (Location?) -> Unit) {
        cancel()
        var best: Location? = null
        fun finish() { cancel(); onDone(best) }
        val l = LocationListener { loc ->
            if (best == null || loc.accuracy < best!!.accuracy) { best = loc; onProgress(loc) }
            if (loc.accuracy <= 20f) finish()
        }
        listener = l
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (p in lm.allProviders) lm.requestLocationUpdates(p, 1000L, 0f, l, Looper.getMainLooper())
        }
        handler.postDelayed({ if (listener === l) finish() }, timeoutMs)
    }

    fun cancel() {
        listener?.let { lm.removeUpdates(it) }
        listener = null
        handler.removeCallbacksAndMessages(null)
    }
}
