package com.wellsey.sundial

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.CalendarContract
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * One countdown widget's choices. In "automatic" mode it shows everything coming up except what you've
 * hidden; otherwise only the events you've picked. Events are kept by id, so a repeating event counts
 * down to its next time.
 */
class CountdownPrefs(ctx: Context, widgetId: Int) {
    private val p = ctx.getSharedPreferences("countdown_$widgetId", Context.MODE_PRIVATE)

    var automatic: Boolean
        get() = p.getBoolean("auto", true)
        set(v) = p.edit().putBoolean("auto", v).apply()
    var hidden: Set<Long>
        get() = p.getStringSet("hidden", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()
        set(v) = p.edit().putStringSet("hidden", v.map { it.toString() }.toSet()).apply()
    var picked: Set<Long>
        get() = p.getStringSet("picked", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()
        set(v) = p.edit().putStringSet("picked", v.map { it.toString() }.toSet()).apply()
    /** How far ahead to look, in days. */
    var ahead: Int
        get() = p.getInt("ahead", 90)
        set(v) = p.edit().putInt("ahead", v).apply()
    var skipAllDay: Boolean
        get() = p.getBoolean("skipAllDay", false)
        set(v) = p.edit().putBoolean("skipAllDay", v).apply()

    fun shows(eventId: Long) = if (automatic) eventId !in hidden else eventId in picked

    companion object {
        fun forget(ctx: Context, widgetId: Int) {
            ctx.deleteSharedPreferences("countdown_$widgetId")
        }
    }
}

/** Upcoming events, one per event (the next time, for repeats), soonest first. */
fun upcomingOnce(ctx: Context, ahead: Int, skipAllDay: Boolean): List<Ev> {
    val today = LocalDate.now()
    val now = System.currentTimeMillis()
    return Cal.instances(ctx, today, today.plusDays(ahead.toLong() + 1), Prefs(ctx).hidden)
        .filter { it.end > now && !(skipAllDay && it.allDay) }
        .sortedBy { it.begin }
        .distinctBy { it.eventId }
}

/** Home-screen widget: how long until the events you care about. */
class CountdownWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        for (id in ids) update(ctx, mgr, id)
        scheduleNext(ctx)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle) {
        update(ctx, mgr, id)
    }

    override fun onDeleted(ctx: Context, ids: IntArray) {
        for (id in ids) CountdownPrefs.forget(ctx, id)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        when (intent.action) {
            Intent.ACTION_PROVIDER_CHANGED, Intent.ACTION_DATE_CHANGED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, ACTION_REFRESH,
            -> refresh(ctx)
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.wellsey.sundial.REFRESH_COUNTDOWN"

        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, CountdownWidget::class.java))
            if (ids.isEmpty()) return
            for (id in ids) update(ctx, mgr, id)
            scheduleNext(ctx)
        }

        /** Midnight, or sooner when something's today and counting down in hours. */
        private fun scheduleNext(ctx: Context) {
            val midnight = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() + 5_000
            val hour = System.currentTimeMillis() / 3_600_000 * 3_600_000 + 3_600_000 + 5_000
            val pi = PendingIntent.getBroadcast(
                ctx, 1, Intent(ctx, CountdownWidget::class.java).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            ctx.getSystemService(AlarmManager::class.java)?.set(AlarmManager.RTC, minOf(midnight, hour), pi)
        }

        private fun flags() = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        /** "12" "days", "3" "hrs", "Now". */
        fun countdown(ev: Ev): Pair<String, String> {
            val now = System.currentTimeMillis()
            if (ev.begin <= now) return "Now" to "on"
            val today = LocalDate.now()
            val days = ChronoUnit.DAYS.between(today, ev.startDate)
            if (days <= 0) {
                if (ev.allDay) return "Today" to ""
                val mins = (ev.begin - now) / 60_000
                return if (mins < 60) "${maxOf(1, mins)}" to "mins" else "${(mins + 30) / 60}" to if ((mins + 30) / 60 == 1L) "hr" else "hrs"
            }
            return "$days" to if (days == 1L) "day" else "days"
        }

        fun update(ctx: Context, mgr: AppWidgetManager, id: Int) {
            val v = RemoteViews(ctx.packageName, R.layout.widget_countdown)
            val edit = PendingIntent.getActivity(
                ctx, 200_000 + id,
                Intent(ctx, CountdownSetupActivity::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                flags(),
            )
            v.setOnClickPendingIntent(R.id.c_edit, edit)
            v.setOnClickPendingIntent(R.id.c_empty, edit)
            v.removeAllViews(R.id.c_rows)
            if (!Cal.hasPermission(ctx)) {
                v.setTextViewText(R.id.c_empty, "Open Sundial to allow calendar access")
                v.setViewVisibility(R.id.c_empty, View.VISIBLE)
                mgr.updateAppWidget(id, v)
                return
            }
            val prefs = CountdownPrefs(ctx, id)
            val opts = mgr.getAppWidgetOptions(id)
            val h = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 180).takeIf { it > 0 } ?: 180
            val maxRows = ((h - 46) / 52).coerceIn(1, 10)
            val list = upcomingOnce(ctx, prefs.ahead, prefs.skipAllDay).filter { prefs.shows(it.eventId) }.take(maxRows)
            val df = DateTimeFormatter.ofPattern("EEE d MMM")
            for (ev in list) {
                val row = RemoteViews(ctx.packageName, R.layout.widget_countdown_row)
                val (num, unit) = countdown(ev)
                row.setTextViewText(R.id.c_num, num)
                row.setTextViewText(R.id.c_unit, unit)
                row.setViewVisibility(R.id.c_unit, if (unit.isEmpty()) View.GONE else View.VISIBLE)
                row.setInt(R.id.c_chip, "setColorFilter", ev.color)
                row.setTextViewText(R.id.c_title, ev.title)
                var sub = ev.startDate.format(df)
                if (!ev.allDay) sub += " · " + Fmt.time(ctx, ev.begin)
                if (ev.location.isNotBlank()) sub += " · " + ev.location
                row.setTextViewText(R.id.c_when, sub)
                val open = PendingIntent.getActivity(
                    ctx, (ev.eventId * 37 + id).hashCode(),
                    Intent(ctx, EventActivity::class.java)
                        .putExtra("eventId", ev.eventId)
                        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, ev.begin)
                        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, ev.end)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                    flags(),
                )
                row.setOnClickPendingIntent(R.id.c_row, open)
                v.addView(R.id.c_rows, row)
            }
            if (list.isEmpty()) {
                v.setTextViewText(R.id.c_empty, if (prefs.automatic) "Nothing coming up. Tap the pencil to change what's shown." else "Nothing picked yet. Tap the pencil to choose events.")
                v.setViewVisibility(R.id.c_empty, View.VISIBLE)
            } else v.setViewVisibility(R.id.c_empty, View.GONE)
            mgr.updateAppWidget(id, v)
        }
    }
}
