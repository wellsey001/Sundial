package com.wellsey.sundial

import android.Manifest
import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Adds a gig sent by Earshot (sundial://add?title=…&date=2026-12-31&time=19:00&where=…&sale=<millis>), and a
 * reminder for when its tickets go on sale. Any web page could open this, so it always asks first.
 */
class AddGigActivity : Activity() {
    private var title = ""
    private var where = ""
    private var url = ""
    private var date: LocalDate? = null
    private var time: LocalTime? = null
    private var sale: LocalDateTime? = null
    private var saleOnly = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        styleWindow()
        read(intent.data)
        if (title.isEmpty() || date == null) {
            finish()
            return
        }
        if (Cal.hasPermission(this)) show()
        else requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (Cal.hasPermission(this)) show() else finish()
    }

    private fun read(u: Uri?) {
        if (u == null || !u.isHierarchical) return
        fun get(k: String, max: Int) = u.getQueryParameter(k).orEmpty().trim().take(max)
        title = get("title", 150)
        where = get("where", 200)
        url = get("url", 500).takeIf { it.startsWith("https://") }.orEmpty()
        date = runCatching { LocalDate.parse(get("date", 10)) }.getOrNull()
        time = runCatching { LocalTime.parse(get("time", 8)) }.getOrNull()
        sale = get("sale", 15).toLongOrNull()?.let { runCatching { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()) }.getOrNull() }
            ?.takeIf { it.isAfter(LocalDateTime.now()) }
        saleOnly = get("only", 5) == "sale" && sale != null
    }

    private fun show() {
        val d = date ?: return
        val day = d.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))
        val already = !saleOnly && onCalendar(title, d)
        val root = vbox().apply { gravity = Gravity.CENTER; setPadding(dp(20), dp(20), dp(20), dp(20)) }
        val card = vbox().apply { setPadding(dp(22), dp(22), dp(22), dp(18)); glass(dpf(26f), Pal.glassStrong) }
        fun line(s: String, size: Float, color: Int, bold: Boolean = false, top: Int = 4) =
            card.addView(label(s, size, color, bold = bold, lines = 4).apply { setPadding(0, dp(top), 0, 0) }, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        line(if (already) "Already in your calendar" else if (saleOnly) "Remind you when tickets go on sale?" else "Add this gig?", 14f, Pal.accent, true, 0)
        line(title, 24f, Pal.text, true, 8)
        line(listOfNotNull(day, time?.format(DateTimeFormatter.ofPattern("HH:mm"))).joinToString(", "), 16f, Pal.text)
        if (where.isNotEmpty()) line(where, 15f, Pal.sub)
        sale?.let { line("Tickets on sale ${it.format(DateTimeFormatter.ofPattern("EEE d MMM, HH:mm"))}. You'll be reminded 10 minutes before.", 15f, Pal.sub, top = 12) }
        val row = hbox(Gravity.END).apply { setPadding(0, dp(18), 0, 0) }
        row.addView(pill(if (already) "Close" else "Not now", false) { finish() })
        if (!already) row.addView(pill("Add", true) { add() }, lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        card.addView(row, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(card, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        // Its own frame, because setSkyContent replaces the padding of what it's given
        setSkyContent(FrameLayout(this).apply { addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)) })
    }

    private fun onCalendar(t: String, d: LocalDate) = Cal.instances(this, d, d.plusDays(1), emptySet()).any { it.title.equals(t, ignoreCase = true) }

    private fun calendar(): Long {
        val prefs = Prefs(this)
        fun usable() = Cal.calendars(this).filter { it.writable }.let { all -> all.filter { it.id !in prefs.hidden }.ifEmpty { all } }
        val list = usable().ifEmpty { Cal.createLocalCalendar(this); usable() }
        return (list.firstOrNull { it.id == prefs.defaultCalendar } ?: list.firstOrNull { it.primary && it.accountType == "com.google" }
            ?: list.firstOrNull { it.primary } ?: list.firstOrNull())?.id ?: -1
    }

    private fun add() {
        val d = date ?: return
        val prefs = Prefs(this)
        val cal = calendar()
        val notes = listOf(url, "Added from Earshot").filter { it.isNotEmpty() }.joinToString("\n")
        var ok = cal >= 0
        if (ok && !saleOnly) {
            val start = d.atTime(time ?: LocalTime.MIDNIGHT)
            ok = Cal.save(this, EventData(
                calendarId = cal, title = title, location = where, notes = notes, allDay = time == null,
                start = start, end = if (time == null) start else start.plusHours(3),
                reminders = (if (time == null) prefs.defaultAllDayReminders else (prefs.defaultReminders + 1440).distinct()).toMutableList(),
            ), null, 0) >= 0
        }
        val s = sale
        if (ok && s != null && !onCalendar("Tickets on sale: $title", s.toLocalDate())) {
            ok = Cal.save(this, EventData(
                calendarId = cal, title = "Tickets on sale: $title", notes = notes, start = s, end = s.plusMinutes(15), reminders = mutableListOf(10, 0),
            ), null, 0) >= 0
        }
        Toast.makeText(this, if (ok) "Added to your calendar" else "Couldn't add it. Check Sundial has a calendar it can use.", Toast.LENGTH_SHORT).show()
        finish()
    }
}
