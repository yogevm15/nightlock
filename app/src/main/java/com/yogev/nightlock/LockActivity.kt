package com.yogev.nightlock

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

/** The full-screen "go to sleep" screen, pinned with lock-task mode. */
class LockActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var clock: TextView
    private lateinit var until: TextView

    private val refresh = object : Runnable {
        override fun run() {
            if (!Enforcer.isLocked(this@LockActivity)) { release(); return }
            clock.text = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
            until.text = "Locked until " +
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(Store(this@LockActivity).lockedUntil))
            handler.postDelayed(this, 10_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        if (!Enforcer.isLocked(this)) { finish(); return }

        clock = TextView(this).apply { textSize = 64f; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        until = TextView(this).apply { textSize = 20f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER }
        val msg = TextView(this).apply {
            text = "Go to sleep 🌙"; textSize = 28f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(0, 48, 0, 48)
        }
        val emergency = Button(this).apply {
            text = "Emergency call"
            setOnClickListener { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"))) }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            addView(clock); addView(until); addView(msg); addView(emergency)
        })
    }

    override fun onResume() {
        super.onResume()
        if (!Enforcer.isLocked(this)) { release(); return }
        try { startLockTask() } catch (_: Exception) {}
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun release() {
        try { stopLockTask() } catch (_: Exception) {}
        Policy.releaseLock(this)
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { /* no escape */ }
}
