package com.yogev.nightlock

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/** Long-running service: listens to GPS and re-evaluates every 30 s. */
class EnforcerService : Service(), LocationListener {
    private val handler = Handler(Looper.getMainLooper())
    private val loop = object : Runnable {
        override fun run() {
            Enforcer.tick(this@EnforcerService)
            handler.postDelayed(this, 30_000)
        }
    }
    private var listening = false
    /** A call rings during a Maximum-mode lock: lock-task mode hides the call notification, so show the call screen. */
    private val callListener = android.media.AudioManager.OnModeChangedListener { _ ->
        if (Policy.inCall(this) && Enforcer.isLocked(this) && Policy.isOwner(this)) Policy.showCallScreen(this)
    }
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("enforcer", "NightLock", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "enforcer")
            .setSmallIcon(R.drawable.ic_lock)
            .setContentTitle("NightLock is active")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        try {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            // Android 14+ refuses a location service without location permission. Don't crash:
            // the alarms still re-check, and the service is restarted once permission is granted.
            Log.w("NightLock", "can't run as location service yet", e)
            started = false
            stopSelf()
            return
        }
        started = true
        try { getSystemService(android.media.AudioManager::class.java)?.addOnModeChangedListener(mainExecutor, callListener) }
        catch (e: Exception) { Log.w("NightLock", "can't watch calls", e) }
        startLocation()
        handler.post(loop)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) return START_NOT_STICKY
        if (!listening) startLocation()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        val lm = getSystemService(LocationManager::class.java) ?: return
        try {
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER)) {
                if (p in lm.allProviders) {
                    lm.requestLocationUpdates(p, 60_000L, 0f, this, Looper.getMainLooper())
                    lm.getLastKnownLocation(p)?.let { if (System.currentTimeMillis() - it.time < Enforcer.FIX_MAX_AGE_MS) onLocationChanged(it) }
                }
            }
            listening = true
        } catch (e: SecurityException) {
            Log.w("NightLock", "no location permission yet", e)
        }
    }

    override fun onLocationChanged(location: Location) = Enforcer.onLocation(this, location)
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    override fun onDestroy() {
        handler.removeCallbacks(loop)
        getSystemService(LocationManager::class.java)?.removeUpdates(this)
        try { getSystemService(android.media.AudioManager::class.java)?.removeOnModeChangedListener(callListener) } catch (_: Exception) {}
        super.onDestroy()
    }

    companion object {
        fun hasLocationPermission(ctx: Context) =
            ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun start(ctx: Context) {
            // As device owner we can grant ourselves the permission before starting.
            Policy.applyBaseline(ctx)
            if (!hasLocationPermission(ctx)) { Enforcer.tick(ctx); return }
            try { ctx.startForegroundService(Intent(ctx, EnforcerService::class.java)) }
            catch (e: Exception) { Log.w("NightLock", "service start failed", e); Enforcer.tick(ctx) }
        }
    }
}
