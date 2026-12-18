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
 * Snoozed in short slices while "unlock when I leave" is on, so they come back soon after a lock ends early
 * (there is no API to un-snooze).
 */
class NotificationGuard : NotificationListenerService() {
    override fun onListenerConnected() { instance = this; sweep() }

    override fun onListenerDisconnected() { if (instance === this) instance = null }

    override fun onNotificationPosted(sbn: StatusBarNotification) = handle(sbn)

    /** Snoozes what's already showing (when a lock starts). */
    fun sweep() {
        val list = try { activeNotifications } catch (_: Exception) { null } ?: return
        list.forEach(::handle)
    }

    private fun handle(sbn: StatusBarNotification) {
        try {
            if (Policy.isOwner(this)) return // Maximum mode: suspension hides them
            val st = Store(this)
            val now = System.currentTimeMillis()
            val left = st.lockedUntil - now
            if (left <= 0) return
            val s = st.settings
            if (!shouldHide(this, sbn.packageName, s)) return
            val slice = if (s.unlockOnLeave) minOf(left, SLICE_MS) else left
            snoozeNotification(sbn.key, slice)
        } catch (_: Exception) {}
    }

    companion object {
        const val SLICE_MS = 15 * 60_000L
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
