package com.yogev.nightlock.ui

import android.content.Context
import android.text.format.DateFormat
import java.util.Calendar
import java.util.Date

object Fmt {
    fun minute(ctx: Context, m: Int): String {
        val c = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, m / 60); set(Calendar.MINUTE, m % 60) }
        return DateFormat.getTimeFormat(ctx).format(c.time)
    }

    /** "11:00" + "PM" (or "23:00" + null in 24-hour mode), so the AM/PM can be drawn smaller. */
    fun split(ctx: Context, ms: Long): Pair<String, String?> {
        val is24 = DateFormat.is24HourFormat(ctx)
        val t = DateFormat.format(if (is24) "H:mm" else "h:mm", ms).toString()
        return t to if (is24) null else DateFormat.format("a", ms).toString()
    }

    fun splitMinute(ctx: Context, m: Int): Pair<String, String?> {
        val c = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, m / 60); set(Calendar.MINUTE, m % 60) }
        return split(ctx, c.timeInMillis)
    }

    fun time(ctx: Context, ms: Long): String = DateFormat.getTimeFormat(ctx).format(Date(ms))

    fun dayTime(ctx: Context, ms: Long): String =
        DateFormat.format("EEE", ms).toString() + " " + time(ctx, ms)

    fun duration(ms: Long): String {
        val totalMin = (ms / 60_000).coerceAtLeast(0)
        val h = totalMin / 60; val m = totalMin % 60
        return when {
            h == 0L -> "$m min"
            m == 0L -> "$h h"
            else -> "$h h $m min"
        }
    }

    /** 0 → "Off", 3 → "3 h", 24 → "1 day", 36 → "1 day 12 h", 168 → "7 days". */
    fun hours(h: Int): String {
        if (h <= 0) return "Off"
        val d = h / 24; val r = h % 24
        val days = if (d == 1) "1 day" else "$d days"
        return when { d == 0 -> "$h h"; r == 0 -> days; else -> "$days $r h" }
    }

    fun nightLength(start: Int, end: Int): String {
        val mins = ((end - start) + 24 * 60) % (24 * 60)
        return duration(mins * 60_000L)
    }

    fun distance(m: Float): String = if (m < 1000) "${m.toInt()} m" else "%.1f km".format(m / 1000)
}
