package com.wellsey.sundial

import android.content.Context
import java.time.DayOfWeek
import java.time.temporal.WeekFields
import java.util.Locale

class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("sundial", Context.MODE_PRIVATE)

    var hidden: Set<Long>
        get() = p.getStringSet("hidden", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()
        set(v) = p.edit().putStringSet("hidden", v.map { it.toString() }.toSet()).apply()

    var weekStart: DayOfWeek
        get() {
            val v = p.getInt("weekStart", 0)
            return if (v in 1..7) DayOfWeek.of(v) else WeekFields.of(Locale.getDefault()).firstDayOfWeek
        }
        set(v) = p.edit().putInt("weekStart", v.value).apply()

    var defaultCalendar: Long
        get() = p.getLong("defaultCal", -1)
        set(v) = p.edit().putLong("defaultCal", v).apply()

    /** 0 month, 1 week, 2 day, 3 list. */
    var mode: Int
        get() = p.getInt("mode", if (p.getBoolean("agenda", false)) 3 else 0)
        set(v) = p.edit().putInt("mode", v).apply()

    /** Reminders (minutes before) that new timed events start with. */
    var defaultReminders: List<Int>
        get() {
            val saved = p.getString("defaultReminders", null)
            if (saved != null) return parse(saved)
            // Older versions kept a single reminder
            val old = p.getInt("defaultReminder", 10)
            return if (old >= 0) listOf(old) else emptyList()
        }
        set(v) = p.edit().putString("defaultReminders", v.joinToString(",")).apply()

    /** Reminders that new all-day events start with (900 = the day before at 9 AM). */
    var defaultAllDayReminders: List<Int>
        get() = parse(p.getString("defaultAllDayReminders", "900")!!)
        set(v) = p.edit().putString("defaultAllDayReminders", v.joinToString(",")).apply()

    private fun parse(s: String) = s.split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it >= 0 }
        .distinct().sortedDescending()

    /** Show reminder notifications. */
    var notify: Boolean
        get() = p.getBoolean("notify", true)
        set(v) = p.edit().putBoolean("notify", v).apply()

    /** Optional Google Maps Platform key for place search and map images. */
    var googleKey: String
        get() = p.getString("googleKey", "") ?: ""
        set(v) = p.edit().putString("googleKey", v.trim()).apply()

    var askedLocation: Boolean
        get() = p.getBoolean("askedLocation", false)
        set(v) = p.edit().putBoolean("askedLocation", v).apply()
}
