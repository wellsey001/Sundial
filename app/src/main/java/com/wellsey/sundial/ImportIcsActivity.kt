package com.wellsey.sundial

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.Toast
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.concurrent.thread

/**
 * Imports the events in an .ics file into one of your calendars. Opened from Settings (you pick a file),
 * or when you open or share an .ics file with Sundial. It always shows what's in the file and asks first.
 */
class ImportIcsActivity : Activity() {
    private var uri: Uri? = null
    private var fileName = "Calendar file"
    private var found: Ics.Result? = null
    private var calendarId = -1L
    private var skipDuplicates = true
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        styleWindow()
        uri = when (intent.action) {
            Intent.ACTION_SEND -> if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> intent.data
        }
        val root = vbox()
        val bar = hbox().apply { setPadding(dp(8), dp(10), dp(14), dp(10)) }
        bar.addView(iconButton(Icon.Kind.BACK, "Back") { finish() })
        bar.addView(label("Import events", 20f, Pal.text, bold = true).apply { setPadding(dp(8), 0, 0, 0) })
        root.addView(bar, lp(MATCH, WRAP))
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        body = vbox().apply { setPadding(dp(14), 0, dp(14), dp(32)) }
        scroll.addView(body, FrameLayout.LayoutParams(MATCH, WRAP))
        root.addView(scroll, lp(MATCH, 0, 1f))
        setSkyContent(root)
        if (!Cal.hasPermission(this)) requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 1)
        else start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (Cal.hasPermission(this)) start() else {
            Toast.makeText(this, "Sundial needs calendar access to import events", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun start() {
        if (uri == null) pick() else read()
    }

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/calendar", "text/x-vcalendar", "application/ics", "text/plain", "application/octet-stream"))
        try {
            startActivityForResult(i, 2)
        } catch (e: Exception) {
            Toast.makeText(this, "No file picker on this phone", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 2) return
        val u = data?.data
        if (resultCode != RESULT_OK || u == null) { finish(); return }
        uri = u
        read()
    }

    private fun read() {
        val u = uri ?: return
        message("Reading the file…")
        thread {
            val result = try {
                contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.let { fileName = it }
                }
                val text = contentResolver.openInputStream(u)?.use { s ->
                    // Calendar files are small; anything huge isn't one.
                    s.readBytes().also { if (it.size > 20_000_000) throw IllegalStateException("too big") }
                }?.toString(Charsets.UTF_8)
                if (text == null || !text.contains("BEGIN:VCALENDAR", true)) null else Ics.parse(text)
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (result == null) message("That doesn't look like a calendar (.ics) file.", close = true)
                else if (result.events.isEmpty()) message("There are no events in $fileName.", close = true)
                else { found = result; show() }
            }
        }
    }

    private fun message(s: String, close: Boolean = false) {
        body.removeAllViews()
        val card = vbox().apply { setPadding(dp(22), dp(22), dp(22), dp(18)); glass(dpf(24f)) }
        card.addView(label(s, 16f, Pal.text, lines = 4))
        if (close) card.addView(hbox(Gravity.END).apply {
            setPadding(0, dp(16), 0, 0)
            addView(pill("Close", false) { finish() })
        }, lp(MATCH, WRAP))
        body.addView(card, lp(MATCH, WRAP).apply { topMargin = dp(8) })
    }

    private fun writable() = Cal.calendars(this).filter { it.writable }.let { all ->
        val hidden = Prefs(this).hidden
        all.filter { it.id !in hidden }.ifEmpty { all }
    }

    private fun show() {
        val r = found ?: return
        val prefs = Prefs(this)
        var cals = writable()
        if (cals.isEmpty()) { Cal.createLocalCalendar(this); cals = writable() }
        if (calendarId < 0) calendarId = (cals.firstOrNull { it.id == prefs.defaultCalendar } ?: cals.firstOrNull { it.primary } ?: cals.firstOrNull())?.id ?: -1
        val events = r.events.sortedBy { it.start }
        body.removeAllViews()

        val head = vbox().apply { setPadding(dp(20), dp(18), dp(20), dp(18)); glass(dpf(24f)) }
        head.addView(label(fileName, 14f, Pal.accent, bold = true, lines = 2))
        head.addView(label("${events.size} ${if (events.size == 1) "event" else "events"}", 26f, Pal.text, bold = true).apply { setPadding(0, dp(6), 0, 0) })
        val first = events.first().start.toLocalDate()
        val last = events.last().start.toLocalDate()
        val df = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        head.addView(label(if (first == last) first.format(df) else "${first.format(df)} to ${last.format(df)}", 15f, Pal.sub).apply { setPadding(0, dp(4), 0, 0) })
        val repeats = events.count { it.rrule != null }
        val notes = listOfNotNull(
            if (repeats > 0) "$repeats repeat${if (repeats == 1) "s" else ""}" else null,
            if (r.skipped > 0) "${r.skipped} couldn't be read or were cancelled, so they'll be left out" else null,
        )
        if (notes.isNotEmpty()) head.addView(label(notes.joinToString(". ") + ".", 13f, Pal.sub, lines = 3).apply { setPadding(0, dp(6), 0, 0) })
        body.addView(head, lp(MATCH, WRAP).apply { topMargin = dp(8); bottomMargin = dp(8) })

        // Where they go
        val options = vbox().apply { glass(dpf(24f)); setPadding(0, dp(4), 0, dp(4)) }
        val cal = cals.firstOrNull { it.id == calendarId }
        val calRow = vbox().apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            pressable(dpf(14f))
            setOnClickListener {
                if (cals.isEmpty()) return@setOnClickListener
                AlertDialog.Builder(this@ImportIcsActivity).setTitle("Add them to")
                    .setSingleChoiceItems(cals.map { "${it.name}  ·  ${it.account}" }.toTypedArray(), cals.indexOfFirst { it.id == calendarId }) { d, which ->
                        calendarId = cals[which].id; d.dismiss(); show()
                    }.show()
            }
        }
        calRow.addView(label("Add them to", 16f))
        calRow.addView(hbox().apply {
            setPadding(0, dp(4), 0, 0)
            if (cal != null) addView(View(this@ImportIcsActivity).apply { background = rounded(cal.color, dpf(6f)) }, lp(dp(12), dp(12)).apply { rightMargin = dp(8) })
            addView(label(cal?.let { "${it.name}  ·  ${it.account}" } ?: "No calendar you can add to", 13f, Pal.sub, lines = 2))
        })
        options.addView(calRow)
        val dupRow = hbox().apply { setPadding(dp(16), dp(12), dp(12), dp(12)) }
        val texts = vbox()
        texts.addView(label("Skip ones already there", 16f))
        texts.addView(label("Same name, same start time", 13f, Pal.sub).apply { setPadding(0, dp(3), 0, 0) })
        dupRow.addView(texts, lp(0, WRAP, 1f))
        val sw = Switch(this).apply { isChecked = skipDuplicates; setOnCheckedChangeListener { _, on -> skipDuplicates = on } }
        dupRow.addView(sw)
        dupRow.pressable(dpf(14f))
        dupRow.setOnClickListener { sw.toggle() }
        options.addView(dupRow)
        body.addView(options, lp(MATCH, WRAP).apply { bottomMargin = dp(8) })

        val go = hbox(Gravity.END).apply { setPadding(0, dp(4), 0, dp(12)) }
        go.addView(pill("Cancel", false) { finish() })
        go.addView(pill("Import ${events.size}", true) { import(events) }, lp(WRAP, WRAP).apply { leftMargin = dp(10) })
        body.addView(go, lp(MATCH, WRAP))

        // What's in the file
        val list = vbox().apply { glass(dpf(24f)); setPadding(0, dp(6), 0, dp(6)) }
        val tf = DateTimeFormatter.ofPattern("HH:mm")
        val day = DateTimeFormatter.ofPattern("EEE d MMM yyyy")
        for (e in events.take(100)) {
            val row = vbox().apply { setPadding(dp(16), dp(9), dp(16), dp(9)) }
            row.addView(label(e.title, 15f, Pal.text, bold = true, lines = 2))
            val whenText = buildString {
                append(e.start.format(day))
                if (e.allDay) { if (e.end.toLocalDate() != e.start.toLocalDate()) append(" to ${e.end.format(day)}") else append(", all day") }
                else append(", ${e.start.format(tf)}–${e.end.format(tf)}")
                if (e.rrule != null) append(" · repeats")
            }
            row.addView(label(whenText, 13f, Pal.sub, lines = 2).apply { setPadding(0, dp(2), 0, 0) })
            if (e.location.isNotEmpty()) row.addView(label(e.location, 13f, Pal.sub).apply { setPadding(0, dp(2), 0, 0) })
            list.addView(row)
        }
        if (events.size > 100) list.addView(label("…and ${events.size - 100} more", 13f, Pal.sub).apply { setPadding(dp(16), dp(8), dp(16), dp(10)) })
        body.addView(list, lp(MATCH, WRAP))
        body.staggerIn(this)
    }

    private fun import(events: List<IcsEvent>) {
        val cal = calendarId
        if (cal < 0) { Toast.makeText(this, "Pick a calendar first", Toast.LENGTH_SHORT).show(); return }
        val skip = skipDuplicates
        message("Importing ${events.size} events…")
        thread {
            var added = 0
            var already = 0
            var failed = 0
            for (e in events) {
                val d = e.start.toLocalDate()
                if (skip && Cal.instances(this, d, d.plusDays(1), emptySet()).any {
                        it.calendarId == cal && it.title.equals(e.title, true) &&
                            (if (e.allDay) it.allDay else !it.allDay && Cal.localDateTime(it.begin).withSecond(0) == e.start.withSecond(0).withNano(0))
                    }) { already++; continue }
                val id = Cal.save(this, EventData(
                    calendarId = cal, title = e.title, location = e.location, notes = e.notes, allDay = e.allDay,
                    start = e.start, end = e.end, rrule = e.rrule, reminders = e.reminders.toMutableList(),
                ), null, 0)
                if (id >= 0) added++ else failed++
            }
            runOnUiThread {
                val parts = listOfNotNull(
                    "Imported $added ${if (added == 1) "event" else "events"}",
                    if (already > 0) "$already ${if (already == 1) "was" else "were"} already there" else null,
                    if (failed > 0) "$failed couldn't be added" else null,
                )
                Toast.makeText(this, parts.joinToString(". "), Toast.LENGTH_LONG).show()
                sendBroadcast(Intent(this, AgendaWidget::class.java).setAction(android.appwidget.AppWidgetManager.ACTION_APPWIDGET_UPDATE))
                finish()
            }
        }
    }
}
