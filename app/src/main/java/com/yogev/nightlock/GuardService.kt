package com.yogev.nightlock

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast

/**
 * Standard-mode enforcement (no device owner):
 *  - during a lock, anything that isn't NightLock or an excluded app is sent back to the lock screen,
 *    and the notification shade is closed;
 *  - while protected, the Settings pages that could switch NightLock off are blocked until the
 *    removal cool-down has passed;
 *  - if automatic date/time is off, only Settings, excluded apps and NightLock can be used.
 */
class GuardService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastSettingsCheck = Long.MIN_VALUE / 2
    private var lastKick = Long.MIN_VALUE / 2

    private val loop = object : Runnable {
        override fun run() {
            Enforcer.tick(this@GuardService)
            handler.postDelayed(this, 30_000)
        }
    }

    override fun onServiceConnected() {
        instance = this
        EnforcerService.start(this)
        handler.post(loop)
    }

    override fun onDestroy() {
        handler.removeCallbacks(loop)
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        if (Policy.isOwner(this)) return // lock-task mode does the work
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> onWindow(pkg, e.className?.toString())
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ->
                if (isSettings(pkg) && Protection.guarding(this)) checkSettingsPage(pkg)
        }
    }

    private fun onWindow(pkg: String, cls: String?) {
        if (pkg == SYSTEM_UI) {
            // The notification shade / quick settings: close it during a lock.
            if (Enforcer.isLocked(this) && !Store(this).settings.blockMode)
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            return
        }
        if (isKeyboard(pkg) || pkg == "android") return
        foreground = pkg

        val locked = Enforcer.isLocked(this)
        if (locked) {
            if (!allowedDuringLock(pkg)) { toLockScreen(); return }
            // Allow list: everything else (Settings included) is already blocked.
            if (!Store(this).settings.blockMode) return
        }
        if (Store(this).configured && Protection.standard(this).complete && Protection.autoTimeOff(this) &&
            pkg != packageName && !isSettings(pkg) && !Store(this).settings.let { s ->
                if (s.blockMode) pkg !in Policy.blockedPackages(this, s) else pkg in Policy.allowedPackages(this, s)
            }
        ) {
            kick(Intent(this, MainActivity::class.java), "Turn automatic date & time back on to use your phone")
            return
        }
        if (isSettings(pkg) && Protection.guarding(this)) checkSettingsPage(pkg)
    }

    fun allowedDuringLock(pkg: String): Boolean {
        if (pkg == packageName) return true
        val s = Store(this).settings
        return if (s.blockMode) pkg !in Policy.blockedPackages(this, s) else pkg in Policy.allowedPackages(this, s)
    }

    fun toLockScreen() = kick(Intent(this, LockActivity::class.java), null)

    private fun kick(intent: Intent, message: String?) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastKick < 400) return
        lastKick = now
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        message?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
    }

    /**
     * Blocks NightLock's own pages in Settings (app info, accessibility toggle, device admin,
     * permissions) and the uninstall dialog. Those pages show "NightLock" as their title,
     * near the top of the screen; lists that merely contain NightLock further down are left alone.
     */
    private fun checkSettingsPage(pkg: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSettingsCheck < 250) return
        lastSettingsCheck = now
        val root = rootInActiveWindow ?: return
        val name = getString(R.string.app_name)
        val nodes = root.findAccessibilityNodeInfosByText(name)
        val limit = resources.displayMetrics.heightPixels * if (pkg.contains("packageinstaller")) 1.0 else 0.4
        val r = Rect()
        val hit = nodes.any { n ->
            n.getBoundsInScreen(r)
            val t = n.text?.toString() ?: n.contentDescription?.toString() ?: ""
            t.trim().startsWith(name, ignoreCase = true) && r.top < limit
        }
        if (hit) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            kick(Intent(this, MainActivity::class.java),
                "NightLock is protected. To turn it off, use Remove NightLock in the app (it waits for the cool-down).")
        }
    }

    private fun isSettings(pkg: String) =
        pkg == "com.android.settings" || pkg.endsWith(".settings") || pkg.contains("packageinstaller") ||
            pkg == "com.google.android.permissioncontroller" || pkg == "com.android.permissioncontroller" ||
            pkg == "com.miui.securitycenter" || pkg == "com.coloros.safecenter"

    private fun isKeyboard(pkg: String) = try {
        getSystemService(InputMethodManager::class.java).enabledInputMethodList.any { it.packageName == pkg }
    } catch (_: Exception) { false }

    companion object {
        private const val SYSTEM_UI = "com.android.systemui"
        @Volatile var instance: GuardService? = null
        /** Package of the app in front, as last seen by the guard. */
        @Volatile var foreground: String? = null
    }
}
