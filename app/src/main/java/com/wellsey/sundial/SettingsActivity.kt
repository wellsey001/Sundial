package com.wellsey.sundial

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.provider.CalendarContract
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.Toast
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        styleWindow()
        prefs = Prefs(this)
        val root = vbox()
        val bar = hbox().apply { setPadding(dp(8), dp(10), dp(14), dp(10)) }
        bar.addView(iconButton(Icon.Kind.BACK, "Back") { finish() })
        bar.addView(label("Settings", 20f, Pal.text, bold = true).apply { setPadding(dp(8), 0, 0, 0) })
        root.addView(bar, lp(MATCH, WRAP))
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        body = vbox().apply { setPadding(dp(14), 0, dp(14), dp(32)) }
        scroll.addView(body, FrameLayout.LayoutParams(MATCH, WRAP))
        root.addView(scroll, lp(MATCH, 0, 1f))
        setSkyContent(root)
        build()
        body.staggerIn(this)
    }

    private fun build() {
        body.removeAllViews()
        val cals = Cal.calendars(this)

        section("General")
        val general = vbox()
        general.addView(item("Week starts on", prefs.weekStart.getDisplayName(TextStyle.FULL, Locale.getDefault())) {
            val days = listOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY, DayOfWeek.SATURDAY)
            AlertDialog.Builder(this).setTitle("Week starts on")
                .setSingleChoiceItems(days.map { it.getDisplayName(TextStyle.FULL, Locale.getDefault()) }.toTypedArray(),
                    days.indexOf(prefs.weekStart)) { dlg, which ->
                    prefs.weekStart = days[which]; dlg.dismiss(); build()
                }.show()
        })
        val writable = cals.filter { it.writable }
        val def = writable.firstOrNull { it.id == prefs.defaultCalendar }
        general.addView(item("New events go in", def?.name ?: "Your main calendar") {
            if (writable.isEmpty()) return@item
            AlertDialog.Builder(this).setTitle("New events go in")
                .setSingleChoiceItems(writable.map { "${it.name}  ·  ${it.account}" }.toTypedArray(),
                    writable.indexOfFirst { it.id == prefs.defaultCalendar }) { dlg, which ->
                    prefs.defaultCalendar = writable[which].id; dlg.dismiss(); build()
                }.show()
        })
        general.addView(defaultsItem("Default reminders", "For new events", ReminderOptions.timed, false,
            prefs.defaultReminders) { prefs.defaultReminders = it })
        general.addView(defaultsItem("All-day default reminders", "For new all-day events", ReminderOptions.allDay, true,
            prefs.defaultAllDayReminders) { prefs.defaultAllDayReminders = it })
        general.addView(toggle("Reminder notifications",
            "If you also get reminders from another calendar app, turn its notifications off", prefs.notify) { on ->
            prefs.notify = on
            if (on && android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2)
        })
        general.addView(toggle("Opening animation", "Plays when you open Sundial", Opening.isOn(this)) { on ->
            Opening.setOn(this, on)
        })
        general.addView(item("Google Maps key (optional)",
            if (prefs.googleKey.isBlank()) "Not set: place search and maps use OpenStreetMap"
            else "Set: place search and maps come from Google") {
            val field = android.widget.EditText(this).apply {
                setText(prefs.googleKey)
                hint = "AIza…"
                setSingleLine()
                textSize = 14f
            }
            val box = vbox().apply {
                setPadding(dp(22), dp(4), dp(22), 0)
                addView(label("With a Google Maps Platform API key (Places API (New) and Maps Static API turned on), " +
                    "location suggestions and map previews come from Google. Leave it empty to use OpenStreetMap, " +
                    "which needs no key. Either way, tapping a map opens Google Maps.", 13f, Pal.sub, lines = 0)
                    .apply { setPadding(0, 0, 0, dp(10)) })
                addView(field)
            }
            AlertDialog.Builder(this).setTitle("Google Maps key")
                .setView(box)
                .setPositiveButton("Save") { _, _ -> prefs.googleKey = field.text.toString(); build() }
                .setNeutralButton("Clear") { _, _ -> prefs.googleKey = ""; build() }
                .setNegativeButton("Cancel", null)
                .show()
        })
        general.addView(item("Seasonal looks", Seasonal.mode(this).label + " · " + Seasonal.BLURB) {
            Seasonal.choose(this) { recreate() }
        })
        general.addView(item("Import an .ics file", "Add the events from a calendar file: bookings, flights, school terms, other calendars") {
            startActivity(android.content.Intent(this, ImportIcsActivity::class.java))
        })
        general.addView(item("Sync now", "Ask your accounts to fetch the latest events") {
            Cal.syncNow(this)
            Toast.makeText(this, "Syncing…", Toast.LENGTH_SHORT).show()
        })
        body.addView(card(general))

        section("Calendars")
        val hidden = prefs.hidden.toMutableSet()
        for ((account, list) in cals.groupBy { it.account }) {
            val box = vbox()
            val accountName = if (list.first().accountType == CalendarContract.ACCOUNT_TYPE_LOCAL) "On this phone" else account
            box.addView(label(accountName, 13f, Pal.sub, bold = true).apply { setPadding(dp(16), dp(10), dp(16), dp(4)) })
            for (cal in list) {
                val row = hbox().apply { setPadding(dp(16), dp(8), dp(12), dp(8)); minimumHeight = dp(50) }
                row.addView(View(this).apply { background = rounded(cal.color, dpf(7f)) },
                    lp(dp(14), dp(14)).apply { rightMargin = dp(14) })
                val names = vbox()
                names.addView(label(cal.name, 16f))
                if (!cal.writable) names.addView(label("Read-only", 12f, Pal.sub).apply { setPadding(0, dp(2), 0, 0) })
                row.addView(names, lp(0, WRAP, 1f))
                val sw = Switch(this).apply {
                    isChecked = cal.id !in hidden
                    setOnCheckedChangeListener { _, on ->
                        if (on) hidden.remove(cal.id) else hidden.add(cal.id)
                        prefs.hidden = hidden.toSet()
                        AgendaWidget.refresh(this@SettingsActivity)
                    }
                }
                row.addView(sw)
                row.pressable(dpf(14f))
                row.setOnClickListener { sw.toggle() }
                box.addView(row)
            }
            body.addView(card(box))
        }
        if (cals.isEmpty()) {
            body.addView(label("No calendars found. Add a Google or other account in your phone's settings, or make one below.",
                14f, Pal.sub, lines = 0).apply { setPadding(dp(8), 0, dp(8), dp(12)) })
        }
        if (cals.none { it.accountType == CalendarContract.ACCOUNT_TYPE_LOCAL }) {
            body.addView(card(item("Add a calendar on this phone", "Stays on this phone and isn't synced") {
                if (Cal.createLocalCalendar(this) >= 0) build()
                else Toast.makeText(this, "Couldn't make the calendar", Toast.LENGTH_SHORT).show()
            }))
        }

        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "" }
        body.addView(label("Sundial $version", 12f, Pal.faint).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(20), 0, 0)
        }, lp(MATCH, WRAP))
    }

    private fun section(name: String) {
        body.addView(label(name.uppercase(), 12f, Pal.sub, bold = true).apply {
            letterSpacing = 0.08f
            setPadding(dp(8), dp(18), 0, dp(8))
        })
    }

    private fun card(content: View): View = FrameLayout(this).apply {
        glass(dpf(24f))
        setPadding(0, dp(4), 0, dp(4))
        clipToOutline = true
        addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
        layoutParams = lp(MATCH, WRAP).apply { bottomMargin = dp(8) }
    }

    private fun toggle(title: String, value: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = hbox().apply { setPadding(dp(16), dp(12), dp(12), dp(12)) }
        val texts = vbox()
        texts.addView(label(title, 16f))
        texts.addView(label(value, 13f, Pal.sub, lines = 3).apply { setPadding(0, dp(3), dp(8), 0) })
        row.addView(texts, lp(0, WRAP, 1f))
        val sw = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        row.addView(sw)
        row.pressable(dpf(14f))
        row.setOnClickListener { sw.toggle() }
        return row
    }

    /** A row that opens a tick-list of reminder times. */
    private fun defaultsItem(title: String, hint: String, options: List<Int>, allDay: Boolean, current: List<Int>,
                             save: (List<Int>) -> Unit): View {
        val summary = if (current.isEmpty()) "None" else current.joinToString(", ") { ReminderOptions.label(this, it, allDay) }
        return item(title, summary) {
            val opts = (options + current.filter { it !in options }).distinct()
            val checked = BooleanArray(opts.size) { opts[it] in current }
            AlertDialog.Builder(this).setTitle(title)
                .setMultiChoiceItems(opts.map { ReminderOptions.label(this, it, allDay) }.toTypedArray(), checked) { _, i, on ->
                    checked[i] = on
                }
                .setPositiveButton("Save") { _, _ ->
                    val picked = opts.filterIndexed { i, _ -> checked[i] }
                    if (picked.size > ReminderOptions.MAX) {
                        Toast.makeText(this, "Only the first ${ReminderOptions.MAX} were kept", Toast.LENGTH_SHORT).show()
                    }
                    save(picked.sortedDescending().take(ReminderOptions.MAX))
                    build()
                }
                .setNegativeButton("Cancel", null)
                .setOnDismissListener { }
                .show()
        }.also { it.contentDescription = "$title. $hint" }
    }

    private fun item(title: String, value: String, onClick: () -> Unit): View {
        val row = vbox().apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            pressable(dpf(14f))
            setOnClickListener { onClick() }
        }
        row.addView(label(title, 16f))
        row.addView(label(value, 13f, Pal.sub, lines = 2).apply { setPadding(0, dp(3), 0, 0) })
        return row
    }
}
