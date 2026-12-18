package com.yogev.nightlock

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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
    private var lastSettingsBlock = Long.MIN_VALUE / 2
    private var blockRecheckPending = false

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
        if (Policy.isOwner(this)) return // lock-task mode does the work
        // Window list changes (picture-in-picture, split screen) carry no package.
        if (e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) { sweepWindows(); return }
        val pkg = e.packageName?.toString() ?: return
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> onWindow(pkg, e.className?.toString())
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ->
                if (isSettings(pkg) && Protection.guarding(this)) checkSettingsPage(pkg)
        }
    }

    private fun onWindow(pkg: String, cls: String?) {
        if (BuildConfig.DEBUG) android.util.Log.d("NightLockGuard", "window $pkg/$cls guarding=${Protection.guarding(this)}")
        if (pkg == SYSTEM_UI) {
            // The notification shade / quick settings: close it during a lock.
            // (Not while a call rings or is on: that's how you answer it.)
            if (Enforcer.isLocked(this) && !Store(this).settings.blockMode && !Policy.inCall(this))
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            return
        }
        if (isKeyboard(pkg) || pkg == "android") return
        foreground = pkg

        val locked = Enforcer.isLocked(this)
        if (locked) {
            if (!allowedDuringLock(pkg)) {
                if (pkg in Policy.alarmPackages(this)) {
                    // An alarm's screen can show a moment before its sound starts: give it a second to ring.
                    handler.postDelayed({
                        if (foreground == pkg && Enforcer.isLocked(this) && !allowedDuringLock(pkg)) toLockScreen()
                    }, 1500)
                    return
                }
                toLockScreen(); return
            }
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
        if (isSettings(pkg) && Protection.guarding(this)) {
            checkSettingsPage(pkg)
            // Pages that draw late (Compose-based Settings): look again shortly after.
            for (d in listOf(600L, 1500L)) handler.postDelayed({ if (Protection.guarding(this)) checkSettingsPage(pkg) }, d)
        }
    }

    /**
     * During a lock, blocked apps can stay visible without being "in front": a picture-in-picture video, or the
     * other half of split screen (or a floating window). Close the PiP window, and leave split screen for the
     * lock screen. The app in front is handled by [onWindow].
     */
    fun sweepWindows() {
        if (!Enforcer.isLocked(this)) return
        val ws = try { windows } catch (_: Exception) { return }
        var blockedPane = false
        for (w in ws) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = w.root ?: continue
            val pkg = root.packageName?.toString() ?: continue
            if (allowedDuringLock(pkg)) continue
            // An alarm app gets a moment to start ringing (see onWindow); its alarm screen shows over the PIN screen.
            if (pkg in Policy.alarmPackages(this)) continue
            if (BuildConfig.DEBUG) android.util.Log.d("NightLockGuard", "blocked window $pkg pip=${w.isInPictureInPictureMode} active=${w.isActive}")
            if (w.isInPictureInPictureMode) {
                if (!root.performAction(AccessibilityNodeInfo.ACTION_DISMISS)) blockedPane = true
            } else if (!w.isActive) blockedPane = true
        }
        if (blockedPane) {
            // Going home ends split screen; then the lock screen takes the whole screen.
            performGlobalAction(GLOBAL_ACTION_HOME)
            handler.postDelayed({ toLockScreen() }, 300)
        }
    }

    fun allowedDuringLock(pkg: String): Boolean {
        if (pkg == packageName) return true
        if (pkg in Policy.callPackages(this)) return true // calls always work
        // A ringing alarm can always be stopped.
        if (pkg in Policy.alarmPackages(this) && Policy.alarmRinging(this)) return true
        val s = Store(this).settings
        return if (s.blockMode) pkg !in Policy.blockedPackages(this, s) else pkg in Policy.allowedPackages(this, s)
    }

    /** Runs [sweepWindows] on the main thread (callable from anywhere). */
    fun requestSweep() { handler.post { if (!Policy.isOwner(this)) sweepWindows() } }

    fun toLockScreen() {
        kick(Intent(this, LockActivity::class.java), null)
        handler.postDelayed({ if (!Policy.isOwner(this)) sweepWindows() }, 1000)
    }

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
    private var recheckPending = false

    private fun checkSettingsPage(pkg: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSettingsCheck < 250) {
            // Throttled: check again once the 250 ms are up, so the final burst of content (when the page's
            // title is drawn) is never skipped.
            if (!recheckPending) {
                recheckPending = true
                handler.postDelayed({ recheckPending = false; if (Protection.guarding(this)) checkSettingsPage(pkg) },
                    250 - (now - lastSettingsCheck) + 10)
            }
            return
        }
        lastSettingsCheck = now
        val root = rootInActiveWindow ?: return
        // Only ever act on the Settings window itself (a delayed re-check may run after you've left it).
        if (root.packageName?.toString() != pkg) return
        val name = getString(R.string.app_name)
        // findAccessibilityNodeInfosByText misses text in Compose-based Settings pages (Android 16+), so also walk the tree.
        val nodes = root.findAccessibilityNodeInfosByText(name).ifEmpty { findText(root, name) }
        val limit = resources.displayMetrics.heightPixels * if (pkg.contains("packageinstaller")) 1.0 else 0.4
        val r = Rect()
        val hit = nodes.any { n ->
            n.getBoundsInScreen(r)
            val t = n.text?.toString() ?: n.contentDescription?.toString() ?: ""
            t.trim().startsWith(name, ignoreCase = true) && r.top < limit && !inClickableRow(n)
        }
        if (BuildConfig.DEBUG) android.util.Log.d("NightLockGuard", "settings page $pkg: ${nodes.size} matches, hit=$hit, " +
            "window=${root.packageName} limit=$limit")
        if (hit) {
            // One Back per blocked page: the page reports itself several times while it draws, and extra Backs
            // would close whatever you open next.
            val t = SystemClock.elapsedRealtime()
            if (t - lastSettingsBlock < 1500) {
                // Still there once the window is over (you opened it again)? Then block it again.
                if (!blockRecheckPending) {
                    blockRecheckPending = true
                    handler.postDelayed({ blockRecheckPending = false; if (Protection.guarding(this)) checkSettingsPage(pkg) },
                        1500 - (t - lastSettingsBlock) + 50)
                }
                return
            }
            lastSettingsBlock = t
            performGlobalAction(GLOBAL_ACTION_BACK)
            // Let the Back reach Settings before NightLock comes up, or it would close NightLock instead.
            handler.postDelayed({
                kick(Intent(this, MainActivity::class.java),
                    "NightLock is protected. To turn it off, use Remove NightLock in the app (it waits for the cool-down).")
            }, 350)
        }
    }

    /**
     * A list entry (a row you tap, e.g. NightLock in the Accessibility or Apps list) rather than a page title.
     * Lists stay usable; only NightLock's own pages are blocked.
     */
    private fun inClickableRow(n: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        var p: android.view.accessibility.AccessibilityNodeInfo? = n
        repeat(4) {
            val cur = p ?: return false
            if (cur.isClickable) return true
            p = cur.parent
        }
        return false
    }

    /** Nodes whose text or description starts with [text], breadth-first, bounded. */
    private fun findText(root: android.view.accessibility.AccessibilityNodeInfo, text: String): List<android.view.accessibility.AccessibilityNodeInfo> {
        val out = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
        val queue = ArrayDeque(listOf(root))
        var seen = 0
        while (queue.isNotEmpty() && seen < 600) {
            val n = queue.removeFirst(); seen++
            val t = n.text?.toString() ?: n.contentDescription?.toString()
            if (t != null && t.trim().startsWith(text, ignoreCase = true)) out += n
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::addLast)
        }
        return out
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
