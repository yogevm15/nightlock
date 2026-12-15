package com.yogev.nightlock

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date

class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var status: TextView
    private lateinit var startBtn: Button
    private lateinit var endBtn: Button
    private lateinit var lat: EditText
    private lateinit var lon: EditText
    private lateinit var radius: EditText
    private lateinit var cooldown: EditText
    private lateinit var deactivateBtn: Button
    private lateinit var unlockOnLeave: CheckBox
    private lateinit var shizukuBtn: Button
    private val shizukuListener = rikka.shizuku.Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == ShizukuSetup.REQ && result == PackageManager.PERMISSION_GRANTED) runOnUiThread { setupWithShizuku() }
    }
    private var startMin = 0
    private var endMin = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        if (Enforcer.isLocked(this)) {
            startActivity(android.content.Intent(this, LockActivity::class.java)); finish(); return
        }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        status = TextView(this).apply { textSize = 15f; setPadding(0, 0, 0, pad) }
        root.addView(status)
        shizukuBtn = Button(this).apply { text = "Set up with Shizuku (make device owner)"; setOnClickListener { setupWithShizuku() } }
        root.addView(shizukuBtn)
        rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuListener)

        startBtn = Button(this).apply { setOnClickListener { pickTime(true) } }
        endBtn = Button(this).apply { setOnClickListener { pickTime(false) } }
        root.addView(label("Lock window")); root.addView(startBtn); root.addView(endBtn)

        lat = num("Home latitude"); lon = num("Home longitude")
        root.addView(label("Home location")); root.addView(lat); root.addView(lon)
        root.addView(Button(this).apply { text = "Use my current location as home"; setOnClickListener { useCurrentLocation() } })

        radius = num("Home radius (meters)", decimal = false)
        cooldown = num("Cool-down for changes (hours)", decimal = false)
        root.addView(label("Home radius (meters)")); root.addView(radius)
        unlockOnLeave = CheckBox(this).apply { text = "End the lock early if I leave home" }
        root.addView(unlockOnLeave)
        root.addView(label("Cool-down before any change takes effect (hours)")); root.addView(cooldown)

        root.addView(Button(this).apply { text = "Save"; setOnClickListener { save() } })
        root.addView(Button(this).apply {
            text = "Cancel pending change"
            setOnClickListener { store.pending = null; store.pendingApplyAt = 0; refresh() }
        })

        root.addView(label("Remove NightLock"))
        deactivateBtn = Button(this).apply { setOnClickListener { deactivate() } }
        root.addView(deactivateBtn)

        setContentView(ScrollView(this).apply { addView(root) })

        val s = store.pending ?: store.settings
        startMin = s.startMin; endMin = s.endMin
        if (s.hasHome) { lat.setText(s.homeLat.toString()); lon.setText(s.homeLon.toString()) }
        radius.setText(s.radiusM.toString()); cooldown.setText(s.cooldownHours.toString())
        unlockOnLeave.isChecked = s.unlockOnLeave

        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
        }
        EnforcerService.start(this)
    }

    override fun onResume() { super.onResume(); refresh() }

    override fun onDestroy() {
        rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuListener)
        super.onDestroy()
    }

    private fun setupWithShizuku() {
        when (ShizukuSetup.state()) {
            ShizukuSetup.State.NOT_RUNNING -> AlertDialog.Builder(this)
                .setMessage("Shizuku isn't running. Install Shizuku, start it (Wireless debugging or root), then try again.")
                .setPositiveButton("OK", null).show()
            ShizukuSetup.State.NO_PERMISSION -> ShizukuSetup.requestPermission()
            ShizukuSetup.State.READY -> {
                shizukuBtn.isEnabled = false
                Thread {
                    val (code, out) = try { ShizukuSetup.setDeviceOwner(this) } catch (e: Exception) { -1 to e.toString() }
                    runOnUiThread {
                        shizukuBtn.isEnabled = true
                        val ok = Policy.isOwner(this)
                        if (ok) { Policy.applyBaseline(this); EnforcerService.start(this) }
                        val hint = if (!ok && out.contains("account", true))
                            "\n\nRemove ALL accounts (Settings → Accounts) first, then try again. You can add them back afterwards." else ""
                        AlertDialog.Builder(this)
                            .setTitle(if (ok) "NightLock is now device owner ✅" else "Failed (exit $code)")
                            .setMessage(out.ifBlank { "(no output)" } + hint)
                            .setPositiveButton("OK", null).show()
                        refresh()
                    }
                }.start()
            }
        }
    }

    private fun label(t: String) = TextView(this).apply { text = t; textSize = 13f; setPadding(0, 24, 0, 4) }
    private fun num(hint: String, decimal: Boolean = true) = EditText(this).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_NUMBER or
            (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED else 0)
    }

    private fun fmtTime(ms: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))

    private fun refresh() {
        startBtn.text = "Start: ${Schedule.fmt(startMin)}"
        endBtn.text = "End: ${Schedule.fmt(endMin)}"
        val now = System.currentTimeMillis()
        val s = store.settings
        val sb = StringBuilder()
        sb.append(if (Policy.isOwner(this)) "✅ Device owner: active (can't be uninstalled or bypassed)\n"
                  else "⚠️ NOT device owner — locking can be bypassed. See README to run:\nadb shell dpm set-device-owner com.yogev.nightlock/.AdminReceiver\n")
        if (store.configured) {
            sb.append("Active schedule: ${Schedule.fmt(s.startMin)}–${Schedule.fmt(s.endMin)}, radius ${s.radiusM} m, cool-down ${s.cooldownHours} h\n")
            sb.append("Leaving home ends the lock: ${if (s.unlockOnLeave) "yes" else "no"}\n")
            sb.append("Home: ${if (s.hasHome) "%.5f, %.5f".format(s.homeLat, s.homeLon) else "NOT SET"}\n")
        } else sb.append("Not configured yet — first save applies immediately.\n")
        store.pending?.let { sb.append("⏳ Pending change applies at ${fmtTime(store.pendingApplyAt)}\n") }
        val fixAge = now - store.lastFixTime
        sb.append(if (store.lastFixTime == 0L) "Location: no fix yet\n"
                  else "Location fix ${fixAge / 60000} min ago — ${if (Enforcer.atHome(store, s, now)) "at home" else "not at home"}\n")
        status.text = sb
        shizukuBtn.visibility = if (Policy.isOwner(this)) View.GONE else View.VISIBLE

        deactivateBtn.text = when {
            store.deactivateAt == 0L -> "Request removal (waits cool-down)"
            now < store.deactivateAt -> "Removal allowed at ${fmtTime(store.deactivateAt)} (tap to cancel)"
            else -> "Remove NightLock now"
        }
    }

    private fun pickTime(start: Boolean) {
        val cur = if (start) startMin else endMin
        TimePickerDialog(this, { _, h, m ->
            if (start) startMin = h * 60 + m else endMin = h * 60 + m
            refresh()
        }, cur / 60, cur % 60, true).show()
    }

    @SuppressLint("MissingPermission")
    private fun useCurrentLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 1); return
        }
        val lm = getSystemService(LocationManager::class.java)
        Toast.makeText(this, "Getting GPS fix… (go near a window)", Toast.LENGTH_SHORT).show()
        val listener = object : LocationListener {
            override fun onLocationChanged(l: Location) {
                if (l.hasAccuracy() && l.accuracy > 100) return
                lm.removeUpdates(this)
                lat.setText("%.6f".format(java.util.Locale.US, l.latitude))
                lon.setText("%.6f".format(java.util.Locale.US, l.longitude))
                Toast.makeText(this@MainActivity, "Got location (±${l.accuracy.toInt()} m)", Toast.LENGTH_SHORT).show()
            }
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
        }
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (p in lm.allProviders) lm.requestLocationUpdates(p, 1000L, 0f, listener, Looper.getMainLooper())
        }
    }

    private fun save() {
        val s = try {
            Settings(
                startMin, endMin,
                lat.text.toString().toDouble(), lon.text.toString().toDouble(),
                radius.text.toString().toInt().coerceIn(30, 5000),
                cooldown.text.toString().toInt().coerceIn(0, 24 * 14),
                unlockOnLeave.isChecked,
            )
        } catch (e: NumberFormatException) {
            Toast.makeText(this, "Fill in all fields (home location is required)", Toast.LENGTH_LONG).show(); return
        }
        if (s.startMin == s.endMin) { Toast.makeText(this, "Start and end can't be equal", Toast.LENGTH_LONG).show(); return }
        val now = System.currentTimeMillis()
        val cd = store.settings.cooldownHours
        if (!store.configured || cd == 0) {
            store.settings = s; store.configured = true; store.pending = null; store.pendingApplyAt = 0
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        } else {
            store.pending = s; store.pendingApplyAt = now + cd * 3_600_000L
            Toast.makeText(this, "Change will apply in $cd h", Toast.LENGTH_LONG).show()
        }
        Enforcer.tick(this)
        refresh()
    }

    private fun deactivate() {
        val now = System.currentTimeMillis()
        when {
            store.deactivateAt == 0L -> {
                store.deactivateAt = now + store.settings.cooldownHours * 3_600_000L
            }
            now < store.deactivateAt -> store.deactivateAt = 0
            else -> {
                AlertDialog.Builder(this)
                    .setMessage("Remove device-owner control? NightLock will stop working and can be uninstalled.")
                    .setPositiveButton("Remove") { _, _ ->
                        if (Enforcer.isLocked(this)) return@setPositiveButton
                        Policy.removeEverything(this)
                        store.configured = false; store.deactivateAt = 0
                        stopService(android.content.Intent(this, EnforcerService::class.java))
                        Toast.makeText(this, "Removed. You can uninstall now.", Toast.LENGTH_LONG).show()
                        refresh()
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        }
        refresh()
    }
}
