package com.wellsey.sundial

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import java.time.format.DateTimeFormatter

/** Choosing what a countdown widget shows: everything coming up (minus what you hide), or only your picks. */
class CountdownSetupActivity : Activity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private lateinit var prefs: CountdownPrefs
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        styleWindow()
        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        // Backing out still keeps the widget (with its automatic choice)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        prefs = CountdownPrefs(this, widgetId)
        val root = vbox()
        val bar = hbox().apply { setPadding(dp(8), dp(10), dp(14), dp(10)) }
        bar.addView(iconButton(Icon.Kind.BACK, "Back") { done() })
        bar.addView(label("Countdown", 20f, Pal.text, bold = true).apply { setPadding(dp(8), 0, 0, 0) }, lp(0, WRAP, 1f))
        bar.addView(pill("Done", true) { done() })
        root.addView(bar, lp(MATCH, WRAP))
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        body = vbox().apply { setPadding(dp(14), 0, dp(14), dp(32)) }
        scroll.addView(body, FrameLayout.LayoutParams(MATCH, WRAP))
        root.addView(scroll, lp(MATCH, 0, 1f))
        setSkyContent(root)
        if (Cal.hasPermission(this)) build()
        else requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (Cal.hasPermission(this)) build() else done()
    }

    override fun onBackPressed() = done()

    private fun done() {
        CountdownWidget.update(this, AppWidgetManager.getInstance(this), widgetId)
        finish()
    }

    private fun card(content: View) = FrameLayout(this).apply {
        glass(dpf(24f))
        setPadding(0, dp(4), 0, dp(4))
        clipToOutline = true
        addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
        layoutParams = lp(MATCH, WRAP).apply { bottomMargin = dp(10) }
    }

    private fun toggleRow(title: String, sub: String?, checked: Boolean, colour: Int? = null, onChange: (Boolean) -> Unit): View {
        val row = hbox().apply { setPadding(dp(16), dp(10), dp(12), dp(10)); minimumHeight = dp(54) }
        if (colour != null) row.addView(View(this).apply { background = rounded(colour, dpf(5f)) }, lp(dp(10), dp(10)).apply { rightMargin = dp(12) })
        val texts = vbox()
        texts.addView(label(title, 16f, lines = 2))
        if (sub != null) texts.addView(label(sub, 13f, Pal.sub, lines = 2).apply { setPadding(0, dp(3), dp(8), 0) })
        row.addView(texts, lp(0, WRAP, 1f))
        val sw = Switch(this).apply { isChecked = checked; setOnCheckedChangeListener { _, on -> onChange(on) } }
        row.addView(sw)
        row.pressable(dpf(14f))
        row.setOnClickListener { sw.toggle() }
        return row
    }

    private fun section(name: String) {
        body.addView(label(name.uppercase(), 12f, Pal.sub, bold = true).apply { letterSpacing = 0.08f; setPadding(dp(8), dp(14), 0, dp(8)) })
    }

    private fun build() {
        body.removeAllViews()
        section("What it shows")
        val how = vbox()
        how.addView(toggleRow("Show new events automatically",
            if (prefs.automatic) "Everything coming up, apart from what you switch off below" else "Only the events you switch on below", prefs.automatic) {
            prefs.automatic = it
            build()
        })
        how.addView(toggleRow("Leave out all-day events", "Birthdays, holidays and the like", prefs.skipAllDay) {
            prefs.skipAllDay = it
            build()
        })
        val aheadRow = hbox().apply { setPadding(dp(16), dp(10), dp(12), dp(12)) }
        aheadRow.addView(label("Look ahead", 16f), lp(0, WRAP, 1f))
        for ((days, name) in listOf(30 to "1 mo", 90 to "3 mo", 180 to "6 mo", 365 to "1 yr")) {
            aheadRow.addView(pill(name, prefs.ahead == days) { prefs.ahead = days; build() }, lp(WRAP, WRAP).apply { leftMargin = dp(6) })
        }
        how.addView(aheadRow)
        body.addView(card(how))

        val list = upcomingOnce(this, prefs.ahead, prefs.skipAllDay)
        section(if (prefs.automatic) "Coming up (switch off what you don't need)" else "Coming up (switch on what to count down to)")
        if (list.isEmpty()) {
            body.addView(label("Nothing in your calendars in that time.", 15f, Pal.sub, lines = 0).apply { setPadding(dp(10), dp(4), dp(10), dp(4)) })
            return
        }
        val df = DateTimeFormatter.ofPattern("EEE d MMM yyyy")
        val events = vbox()
        for (ev in list) {
            val (num, unit) = CountdownWidget.countdown(ev)
            val whenText = buildString {
                append(ev.startDate.format(df))
                if (!ev.allDay) append(" · ").append(Fmt.time(this@CountdownSetupActivity, ev.begin))
                append(" · ").append(if (unit.isEmpty()) num else "$num $unit")
                if (ev.recurring) append(" · repeats")
            }
            events.addView(toggleRow(ev.title.ifBlank { "(No title)" }, whenText, prefs.shows(ev.eventId), ev.color) { on ->
                if (prefs.automatic) prefs.hidden = if (on) prefs.hidden - ev.eventId else prefs.hidden + ev.eventId
                else prefs.picked = if (on) prefs.picked + ev.eventId else prefs.picked - ev.eventId
            })
        }
        body.addView(card(events))
    }
}
