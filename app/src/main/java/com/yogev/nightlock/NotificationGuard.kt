package com.yogev.nightlock

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.provider.Settings as AndroidSettings

/**
 * Standard mode, optional (needs notification access): during a lock, notifications from apps that aren't
 * allowed are snoozed, so they can't be read or replied to from the shade. They come back after the lock,
 * like Maximum mode, where suspended apps' notifications are hidden.
 *
 * Snoozed once, until the lock's end. Not in shorter slices: a notification coming back from snooze alerts again
 * (sound, vibration), so slices would buzz all night. If the lock ends early (you left home) or its end moves,
 * the ones NightLock snoozed are snoozed again to the new end (re-snoozing a snoozed notification moves its time).
 */
class NotificationGuard : NotificationListenerService() {
    override fun onListenerConnected() { instance = this; syncHeld(); sweep() }

    override fun onListenerDisconnected() { if (instance === this) instance = null }

    override fun onNotificationPosted(sbn: StatusBarNotification) = handle(sbn)

    /** Snoozes what's already showing (when a lock starts). */
    fun sweep() {
        val list = try { activeNotifications } catch (_: Exception) { null } ?: return
        list.forEach(::handle)
    }

    @Synchronized private fun handle(sbn: StatusBarNotification) {
        try {
            if (Policy.isOwner(this)) return // Maximum mode: suspension hides them
            val st = Store(this)
            val now = System.currentTimeMillis()
            val left = st.lockedUntil - now
            if (left <= 0) return
            val s = st.settings
            if (!shouldHide(this, sbn.packageName, s)) return
            snoozeNotification(sbn.key, left)
            st.heldNotifs = st.heldNotifs + sbn.key
            st.heldUntil = st.lockedUntil
        } catch (_: Exception) {}
    }

    /** Lock ended early or its end moved: bring held notifications back now, or at the new end. */
    @Synchronized fun syncHeld() {
        try {
            val st = Store(this)
            val held = st.heldNotifs
            if (held.isEmpty()) return
            val now = System.currentTimeMillis()
            val target = st.lockedUntil.takeIf { it > now } ?: 0L
            if (target != 0L && target == st.heldUntil) return
            val snoozed = (snoozedNotifications ?: emptyArray()).map { it.key }.toSet()
            val still = held.filter { it in snoozed }
            for (k in still) try { snoozeNotification(k, if (target != 0L) target - now else 1) } catch (_: Exception) {}
            if (target == 0L) { st.heldNotifs = emptySet(); st.heldUntil = 0 }
            else { st.heldNotifs = still.toSet(); st.heldUntil = target }
        } catch (_: Exception) {}
    }

    companion object {
        @Volatile var instance: NotificationGuard? = null

        /** Apps you can't open during this lock. Never NightLock, calls or system notifications. */
        fun shouldHide(ctx: Context, pkg: String, s: Settings): Boolean {
            if (pkg == ctx.packageName || pkg in Policy.alwaysAllowed(ctx)) return false
            // System components (no launcher icon): battery, USB, updates... stay visible.
            if (ctx.packageManager.getLaunchIntentForPackage(pkg) == null) return false
            return if (s.blockMode) pkg in Policy.blockedPackages(ctx, s) else pkg !in Policy.allowedPackages(ctx, s)
        }

        fun enabled(ctx: Context): Boolean {
            val me = ComponentName(ctx, NotificationGuard::class.java)
            val list = AndroidSettings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            return list.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
