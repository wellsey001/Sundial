package com.wellsey.sundial

import android.content.Context
import android.text.format.DateFormat
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Reminder choices and how to describe them. A reminder is a number of minutes before the event
 * starts. All-day events start at midnight, so for those 900 minutes means "the day before at 9 AM".
 */
object ReminderOptions {
    const val MAX = 5

    val timed = listOf(0, 5, 10, 15, 30, 60, 120, 1440, 2880, 10080)
    // The day before at 9 AM and 5 PM, on the day at midnight, 2 days and a week before at 9 AM
    val allDay = listOf(900, 420, 0, 2340, 9540)

    fun label(ctx: Context, m: Int, allDay: Boolean): String = if (allDay) allDayLabel(ctx, m) else timedLabel(m)

    fun timedLabel(m: Int): String = when {
        m <= 0 -> "At the time"
        m % 10080 == 0 -> plural(m / 10080, "week") + " before"
        m % 1440 == 0 -> plural(m / 1440, "day") + " before"
        m % 60 == 0 -> plural(m / 60, "hour") + " before"
        m > 60 -> "${plural(m / 60, "hour")} ${plural(m % 60, "minute")} before"
        else -> plural(m, "minute") + " before"
    }

    fun allDayLabel(ctx: Context, m: Int): String {
        if (m <= 0) return "On the day at midnight"
        val days = (m + 1439) / 1440
        val minuteOfDay = days * 1440 - m
        val time = LocalTime.of(minuteOfDay / 60 % 24, minuteOfDay % 60)
            .format(DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(ctx)) "HH:mm" else "h:mm a"))
        return when (days) {
            1 -> "The day before at $time"
            7 -> "A week before at $time"
            else -> "$days days before at $time"
        }
    }

    /** Minutes for "[days] days before at [time]" on an all-day event. */
    fun allDayMinutes(days: Int, time: LocalTime): Int = days * 1440 - (time.hour * 60 + time.minute)

    private fun plural(n: Int, word: String) = if (n == 1) "1 $word" else "$n ${word}s"
}
