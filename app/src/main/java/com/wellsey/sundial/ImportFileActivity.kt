package com.wellsey.sundial

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Adds events from a file: a gig ticket, hotel booking or travel itinerary (PDF, photo or screenshot, Wallet pass).
 * The file is read on the phone, what's found is shown for checking, anything missing can be picked from the file itself,
 * and an end time is always asked for before anything is added. The file is kept with the event.
 */
class ImportFileActivity : Activity() {
    private var uri: Uri? = null
    private var file: FileText? = null
    private val items = ArrayList<Item>()
    private var keepFile = true
    private var reviewScroll = 0
    private var review: ScrollView? = null
    private var previewing = false

    /** One event being checked, as it stands. */
    class Item(
        var on: Boolean, var kind: FoundKind, var title: String, var date: LocalDate?, var start: LocalTime?,
        var endDate: LocalDate?, var end: LocalTime?, var allDay: Boolean, var place: String, var ref: String, var notes: String,
        val reminders: MutableList<Int>, var already: Boolean = false,
    )

    private enum class Field(val ask: String) {
        TITLE("Tap what it's called"), START("Tap the date or start time"), END("Tap the end date or time"),
        PLACE("Tap where it is"), REF("Tap the booking reference"),
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        styleWindow()
        uri = when (intent.action) {
            Intent.ACTION_SEND -> @Suppress("DEPRECATION") (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
        if (uri == null) pick() else start()
    }

    private fun pick() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf", "image/*", "application/vnd.apple.pkpass", "text/plain", "text/calendar")), PICK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code != PICK) return
        uri = data?.data
        if (uri == null) finish() else start()
    }

    private fun start() {
        val u = uri ?: return finish()
        // Calendar files already have everything; the .ics importer handles those
        if (ReadFile.type(this, u) == "ics") {
            startActivity(Intent(this, ImportIcsActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(u, "text/calendar")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            return finish()
        }
        if (!Cal.hasPermission(this)) return requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 1)
        loading()
        Thread {
            val read = runCatching { ReadFile.read(this, u) }
            runOnUiThread {
                read.onSuccess { f -> file = f; found(f) }
                    .onFailure { e -> Toast.makeText(this, e.message ?: "Couldn't read that file", Toast.LENGTH_LONG).show(); finish() }
            }
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (Cal.hasPermission(this)) start()
        else { Toast.makeText(this, "Sundial needs your calendar to add events", Toast.LENGTH_LONG).show(); finish() }
    }

    private fun loading() {
        val box = vbox().apply { gravity = Gravity.CENTER; setPadding(dp(30), dp(30), dp(30), dp(30)) }
        box.addView(ProgressBar(this), lp(dp(48), dp(48)))
        box.addView(label("Reading your file…", 18f, Pal.text, bold = true).apply { setPadding(0, dp(16), 0, 0) })
        box.addView(label("This happens on your phone. Nothing is uploaded.", 14f, Pal.sub, lines = 2).apply { setPadding(0, dp(6), 0, 0); gravity = Gravity.CENTER })
        setSkyContent(FrameLayout(this).apply { addView(box, FrameLayout.LayoutParams(MATCH, MATCH)) })
    }

    private fun found(f: FileText) {
        val prefs = Prefs(this)
        val today = LocalDate.now()
        val got = Detect.read(f.lines, today).ifEmpty { listOf(Found(FoundKind.EVENT, "", null, null, null, null)) }
        for (g in got) {
            val reminders = when {
                g.allDay -> prefs.defaultAllDayReminders
                g.kind == FoundKind.GIG || g.kind == FoundKind.EVENT -> (prefs.defaultReminders + 1440)
                g.kind == FoundKind.HOTEL -> prefs.defaultReminders
                else -> (prefs.defaultReminders + 120) // travel: a couple of hours to get there
            }.distinct().sortedDescending().take(ReminderOptions.MAX).toMutableList()
            val already = g.date != null && g.title.isNotBlank() && Cal.instances(this, g.date, g.date.plusDays(1), emptySet()).any { it.title.equals(g.title, true) }
            items += Item(!already, g.kind, g.title, g.date, g.start, g.endDate, g.end, g.allDay, g.place, g.ref, g.notes, reminders, already)
        }
        showReview()
    }

    // ---------------------------------------------------------------- checking what was found

    private fun showReview() {
        previewing = false
        val col = vbox()
        val top = hbox().apply { setPadding(dp(8), dp(8), dp(16), dp(4)) }
        top.addView(iconButton(Icon.Kind.CLOSE, "Cancel") { finish() })
        top.addView(vbox().apply {
            addView(label("Add from a file", 24f, Pal.text, bold = true))
            addView(label(file?.name.orEmpty(), 14f, Pal.sub))
        }, lp(0, WRAP, 1f).apply { leftMargin = dp(6) })
        col.addView(top, lp(MATCH, WRAP))

        val body = vbox().apply { setPadding(dp(16), dp(4), dp(16), dp(20)) }
        val missing = items.any { it.title.isBlank() || it.date == null || (!it.allDay && (it.start == null || it.end == null)) }
        val headline = when {
            file?.isEmpty == true -> "No text could be read from this file. Fill the details in, or try a clearer photo."
            items.size == 1 && items[0].date == null && items[0].title.isBlank() -> "Couldn't find the details. Use Pick from file to choose them on the file itself."
            missing -> "Check the details. Anything in red wasn't found: set it, or use Pick from file to choose it on the file."
            items.size > 1 -> "Found ${items.size} events. Check them, then add."
            else -> "Check the details, then add."
        }
        body.addView(label(headline, 15f, Pal.sub, lines = 4).apply { setPadding(dp(4), dp(4), dp(4), dp(10)) })
        for (it in items) body.addView(card(it), lp(MATCH, WRAP).apply { bottomMargin = dp(12) })
        body.addView(hbox().apply {
            setPadding(dp(4), dp(4), dp(4), 0)
            addView(label(if (keepFile) "☑  Keep the file with the event" else "☐  Keep the file with the event", 15f, Pal.text).apply {
                pressable(dpf(10f)); setPadding(dp(6), dp(8), dp(6), dp(8))
                setOnClickListener { keepFile = !keepFile; showReview() }
            })
        })
        val scroll = ScrollView(this).apply { addView(body); isFillViewport = true }
        review = scroll
        col.addView(scroll, lp(MATCH, 0, 1f))

        val foot = hbox().apply { setPadding(dp(16), dp(8), dp(16), dp(12)) }
        foot.addView(pill("Show file", false) { showFile(null, null) })
        foot.addView(spacer())
        val n = items.count { it.on }
        foot.addView(pill(if (n <= 1) "Add to calendar" else "Add $n to calendar", true) { add() })
        col.addView(foot, lp(MATCH, WRAP))
        setSkyContent(col)
        scroll.post { scroll.scrollTo(0, reviewScroll) }
    }

    private fun remember() { reviewScroll = review?.scrollY ?: 0 }

    private fun card(it: Item): View {
        val c = vbox().apply { setPadding(dp(16), dp(14), dp(16), dp(14)); glass(dpf(22f), Pal.glassStrong) }
        val head = hbox()
        head.addView(label(it.kind.label.uppercase(), 13f, Pal.accent, bold = true), lp(0, WRAP, 1f))
        if (it.already) head.addView(label("Already in your calendar", 13f, Pal.sub).apply { setPadding(0, 0, dp(8), 0) })
        if (items.size > 1 || it.already) head.addView(pill(if (it.on) "Adding" else "Skip", it.on) { remember(); it.on = !it.on; showReview() })
        c.addView(head, lp(MATCH, WRAP))
        if (!it.on) {
            c.addView(label(it.title.ifBlank { "Untitled" }, 17f, Pal.sub, bold = true).apply { setPadding(0, dp(6), 0, 0) })
            return c
        }

        fun fromFile(f: Field) = label("Pick from file", 13f, Pal.accent, bold = true).apply {
            setPadding(dp(10), dp(8), dp(4), dp(8)); pressable(dpf(10f))
            setOnClickListener { _ -> remember(); showFile(f, it) }
        }
        fun field(hint: String, value: String, f: Field?, multi: Boolean = false, caps: Boolean = false, set: (String) -> Unit) {
            val row = hbox(Gravity.TOP)
            val e = EditText(this).apply {
                this.hint = hint; setText(value); textSize = 17f; setTextColor(Pal.text); setHintTextColor(Pal.faint)
                background = rounded(Pal.surface, dpf(12f)); setPadding(dp(12), dp(10), dp(12), dp(10))
                inputType = InputType.TYPE_CLASS_TEXT or (if (caps) InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) or
                    (if (multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable?) = set(s?.toString().orEmpty())
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                })
            }
            row.addView(e, lp(0, WRAP, 1f))
            if (f != null) row.addView(fromFile(f))
            c.addView(row, lp(MATCH, WRAP).apply { topMargin = dp(8) })
        }

        field("What is it?", it.title, Field.TITLE) { v -> it.title = v }
        if (it.title.isBlank()) c.addView(warn("Give it a name"))

        // When
        val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM yyyy")
        fun whenRow(heading: String, date: LocalDate?, time: LocalTime?, f: Field, onDate: (LocalDate) -> Unit, onTime: (LocalTime) -> Unit) {
            c.addView(label(heading, 14f, Pal.sub, bold = true).apply { setPadding(dp(2), dp(14), 0, dp(4)) })
            val row = hbox()
            row.addView(pill(date?.format(dayFmt) ?: "Set date", false) {
                val d = date ?: this.items.firstNotNullOfOrNull { x -> x.date } ?: LocalDate.now()
                remember()
                DatePickerDialog(this, { _, y, m, day -> onDate(LocalDate.of(y, m + 1, day)); showReview() }, d.year, d.monthValue - 1, d.dayOfMonth).show()
            }.apply { if (date == null) setTextColor(Pal.danger) })
            if (!it.allDay) row.addView(pill(time?.let(Detect::hm) ?: "Set time", false) {
                val t = time ?: LocalTime.of(19, 0)
                remember()
                TimePickerDialog(this, { _, h, m -> onTime(LocalTime.of(h, m)); showReview() }, t.hour, t.minute, true).show()
            }.apply { if (time == null) setTextColor(Pal.danger) }, lp(WRAP, WRAP).apply { leftMargin = dp(8) })
            row.addView(spacer())
            row.addView(fromFile(f))
            c.addView(row, lp(MATCH, WRAP))
        }
        whenRow("Starts", it.date, it.start, Field.START, { d -> it.date = d; if (it.endDate == null || it.endDate!!.isBefore(d)) it.endDate = d }, { t -> it.start = t })
        whenRow("Ends", it.endDate ?: it.date, it.end, Field.END, { d -> it.endDate = d }, { t -> it.end = t })
        if (!it.allDay && it.end == null) c.addView(warn("No end time found. Set one, or pick it from the file."))
        c.addView(label(if (it.allDay) "☑  All day" else "☐  All day", 15f, Pal.text).apply {
            setPadding(dp(4), dp(10), dp(4), dp(4)); pressable(dpf(10f))
            setOnClickListener { _ ->
                remember(); it.allDay = !it.allDay
                it.reminders.clear(); it.reminders += if (it.allDay) Prefs(this@ImportFileActivity).defaultAllDayReminders else Prefs(this@ImportFileActivity).defaultReminders
                showReview()
            }
        })

        field("Where", it.place, Field.PLACE) { v -> it.place = v }
        field("Booking reference", it.ref, Field.REF, caps = true) { v -> it.ref = v }
        field("Notes", it.notes, null, multi = true) { v -> it.notes = v }

        // Reminders: tap to turn each one on or off
        c.addView(label("Reminders", 14f, Pal.sub, bold = true).apply { setPadding(dp(2), dp(14), 0, dp(6)) })
        val options = (if (it.allDay) ReminderOptions.allDay else ReminderOptions.timed).let { o -> (o + it.reminders).distinct().sortedDescending() }
        val flow = FlowBox(this)
        for (m in options) {
            val on = m in it.reminders
            flow.addView(pill(ReminderOptions.label(this, m, it.allDay), on) {
                remember()
                if (on) it.reminders.remove(m)
                else if (it.reminders.size >= ReminderOptions.MAX) Toast.makeText(this, "Up to ${ReminderOptions.MAX} reminders", Toast.LENGTH_SHORT).show()
                else it.reminders += m
                showReview()
            })
        }
        c.addView(flow, lp(MATCH, WRAP))
        if (it.reminders.isEmpty()) c.addView(label("No reminders", 13f, Pal.sub).apply { setPadding(dp(2), dp(4), 0, 0) })
        // Something on another date that wasn't spotted (the return journey, a second night): a copy to set the date on
        c.addView(label("+ Add another date", 15f, Pal.accent, bold = true).apply {
            setPadding(dp(4), dp(14), dp(4), dp(4)); pressable(dpf(10f))
            setOnClickListener { _ ->
                remember()
                val copy = Item(true, it.kind, it.title, null, it.start, null, it.end, it.allDay, it.place, it.ref, it.notes, it.reminders.toMutableList())
                items.add(items.indexOf(it) + 1, copy)
                showReview()
                val d = it.date ?: LocalDate.now()
                // Straight to choosing its date
                DatePickerDialog(this@ImportFileActivity, { _, y, m, day ->
                    copy.date = LocalDate.of(y, m + 1, day); copy.endDate = copy.date; showReview()
                }, d.year, d.monthValue - 1, d.dayOfMonth).show()
            }
        })
        return c
    }

    private fun warn(s: String) = label(s, 13f, Pal.danger, bold = true, lines = 2).apply { setPadding(dp(4), dp(4), 0, 0) }

    // ---------------------------------------------------------------- the file itself, to look at or pick from

    private fun showFile(f: Field?, item: Item?) {
        previewing = true
        val pages = file?.pages.orEmpty()
        val col = vbox()
        val top = hbox().apply { setPadding(dp(8), dp(8), dp(16), dp(4)) }
        top.addView(iconButton(Icon.Kind.BACK, "Back") { showReview() })
        top.addView(vbox().apply {
            addView(label(f?.ask ?: (file?.name ?: "File"), 20f, Pal.text, bold = true, lines = 2))
            if (f != null) addView(label("Words that were read are outlined. Tap one to use it.", 13f, Pal.sub, lines = 2))
        }, lp(0, WRAP, 1f).apply { leftMargin = dp(6) })
        col.addView(top, lp(MATCH, WRAP))
        val body = vbox().apply { setPadding(dp(12), dp(4), dp(12), dp(20)) }
        val width = resources.displayMetrics.widthPixels - dp(24)
        for (p in pages) {
            val img = p.image
            if (img != null) {
                val scale = width.toFloat() / img.width
                val frame = FrameLayout(this)
                frame.addView(ImageView(this).apply { setImageBitmap(img); scaleType = ImageView.ScaleType.FIT_XY }, FrameLayout.LayoutParams(width, (img.height * scale).toInt()))
                for (l in p.lines) {
                    val b = l.box ?: continue
                    frame.addView(View(this).apply {
                        background = rounded(if (f != null) 0x1A2F80ED else 0, dpf(4f), if (f != null) dp(1) else 0, 0x992F80ED.toInt())
                        contentDescription = l.text
                        if (f != null) { pressable(dpf(4f)); setOnClickListener { use(f, item!!, l.text) } }
                    }, FrameLayout.LayoutParams((b.width() * scale).toInt() + dp(4), (b.height() * scale).toInt() + dp(4)).apply {
                        leftMargin = (b.left * scale).toInt() - dp(2); topMargin = (b.top * scale).toInt() - dp(2)
                    })
                }
                body.addView(frame, lp(width, WRAP).apply { bottomMargin = dp(12) })
            } else {
                // No picture (a Wallet pass or plain text): the lines, to tap
                for (l in p.lines) body.addView(label(l.text, 16f, Pal.text, lines = 3).apply {
                    setPadding(dp(14), dp(12), dp(14), dp(12)); glass(dpf(14f))
                    if (f != null) { pressable(dpf(14f)); setOnClickListener { use(f, item!!, l.text) } }
                }, lp(MATCH, WRAP).apply { bottomMargin = dp(8) })
            }
        }
        if (pages.all { it.lines.isEmpty() }) body.addView(label("No words could be read from this file.", 16f, Pal.sub).apply { setPadding(dp(8), dp(20), dp(8), 0) })
        col.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        setSkyContent(col)
    }

    /** Fills [f] in from a tapped line, reading dates and times out of it where that's what's wanted. */
    private fun use(f: Field, item: Item, text: String) {
        val today = LocalDate.now()
        when (f) {
            Field.TITLE -> item.title = text.trim()
            Field.PLACE -> item.place = text.trim()
            Field.REF -> item.ref = (Regex("[A-Z0-9][A-Z0-9./-]{3,}[A-Z0-9]").findAll(text.uppercase()).map { it.value }.lastOrNull { it.any(Char::isDigit) } ?: text).trim()
            Field.START, Field.END -> {
                val d = Detect.firstDate(text, today)
                val ts = Detect.times(text).map { it.first }
                if (d == null && ts.isEmpty()) return Toast.makeText(this, "There's no date or time in that. Try another bit.", Toast.LENGTH_SHORT).show()
                if (f == Field.START) {
                    d?.let { item.date = it; if (item.endDate == null || item.endDate!!.isBefore(it)) item.endDate = it }
                    ts.firstOrNull()?.let { item.start = it; item.allDay = false }
                    // "19:00 - 23:00" gives the end too
                    if (ts.size >= 2 && item.end == null) item.end = ts[1]
                } else {
                    d?.let { item.endDate = it }
                    ts.lastOrNull()?.let { item.end = it; item.allDay = false }
                }
            }
        }
        showReview()
    }

    // ---------------------------------------------------------------- adding

    private fun add() {
        val adding = items.filter { it.on }
        if (adding.isEmpty()) return Toast.makeText(this, "Nothing to add", Toast.LENGTH_SHORT).show()
        // Ask for what's still missing, one thing at a time
        for (it in adding) {
            if (it.date == null) {
                remember()
                Toast.makeText(this, "When is ${it.title.ifBlank { "it" }}?", Toast.LENGTH_SHORT).show()
                val d = LocalDate.now()
                DatePickerDialog(this, { _, y, m, day -> it.date = LocalDate.of(y, m + 1, day); if (it.endDate == null) it.endDate = it.date; add() }, d.year, d.monthValue - 1, d.dayOfMonth).show()
                return
            }
            if (!it.allDay && it.start == null) {
                remember()
                TimePickerDialog(this, { _, h, m -> it.start = LocalTime.of(h, m); add() }, 19, 0, true).apply {
                    setTitle("What time does ${it.title.ifBlank { "it" }} start?")
                }.show()
                return
            }
            if (!it.allDay && it.end == null) {
                remember()
                val s = it.start!!
                TimePickerDialog(this, { _, h, m -> it.end = LocalTime.of(h, m); add() }, (s.hour + 3) % 24, s.minute, true).apply {
                    setTitle("What time does ${it.title.ifBlank { "it" }} end?")
                }.show()
                return
            }
        }
        val cal = calendar()
        if (cal < 0) return Toast.makeText(this, "Couldn't add it. Check Sundial has a calendar it can use.", Toast.LENGTH_LONG).show()
        var added = 0
        var firstDay: LocalDate? = null
        for (it in adding) {
            val date = it.date!!
            val start: LocalDateTime
            var end: LocalDateTime
            if (it.allDay) {
                start = date.atStartOfDay()
                end = (it.endDate?.takeIf { e -> !e.isBefore(date) } ?: date).atStartOfDay()
            } else {
                start = date.atTime(it.start!!)
                end = (it.endDate?.takeIf { e -> !e.isBefore(date) } ?: date).atTime(it.end!!)
                // Ending at or before it starts on the same day means it runs past midnight
                if (!end.isAfter(start)) end = end.plusDays(1)
            }
            val notes = listOf(if (it.ref.isNotBlank()) "Booking reference: ${it.ref}" else "", it.notes).filter { s -> s.isNotBlank() }.joinToString("\n")
            val id = Cal.save(this, EventData(
                calendarId = cal, title = it.title.ifBlank { it.kind.label }, location = it.place, notes = notes, allDay = it.allDay,
                start = start, end = end, reminders = it.reminders.toMutableList(),
            ), null, 0)
            if (id >= 0) {
                added++
                if (firstDay == null) firstDay = date
                if (keepFile) uri?.let { u -> Attach.add(this, id, u) }
            }
        }
        Toast.makeText(this, when (added) {
            0 -> "Couldn't add it. Check Sundial has a calendar it can use."
            1 -> "Added to your calendar"
            else -> "Added $added events"
        }, Toast.LENGTH_SHORT).show()
        if (added > 0) firstDay?.let { d ->
            // Open the calendar on the day it was added to
            val ms = d.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            startActivity(Intent(Intent.ACTION_VIEW, android.provider.CalendarContract.CONTENT_URI.buildUpon().appendPath("time").appendPath(ms.toString()).build())
                .setClass(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }

    private fun calendar(): Long {
        val prefs = Prefs(this)
        fun usable() = Cal.calendars(this).filter { it.writable }.let { all -> all.filter { it.id !in prefs.hidden }.ifEmpty { all } }
        val list = usable().ifEmpty { Cal.createLocalCalendar(this); usable() }
        return (list.firstOrNull { it.id == prefs.defaultCalendar } ?: list.firstOrNull { it.primary && it.accountType == "com.google" }
            ?: list.firstOrNull { it.primary } ?: list.firstOrNull())?.id ?: -1
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Back from looking at the file goes back to checking the details
        if (previewing) showReview()
        else if (review == null || file == null) super.onBackPressed()
        else AlertDialog.Builder(this).setTitle("Leave without adding?").setPositiveButton("Leave") { _, _ -> finish() }.setNegativeButton("Keep checking", null).show()
    }

    companion object { private const val PICK = 7 }
}

/** Lays buttons out in rows, wrapping onto the next line. */
class FlowBox(ctx: android.content.Context) : android.view.ViewGroup(ctx) {
    private val gap = ctx.dp(8)
    override fun onMeasure(w: Int, h: Int) {
        val max = MeasureSpec.getSize(w)
        var x = 0; var y = 0; var line = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            c.measure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
            if (x > 0 && x + c.measuredWidth > max) { x = 0; y += line + gap; line = 0 }
            x += c.measuredWidth + gap; line = maxOf(line, c.measuredHeight)
        }
        setMeasuredDimension(max, y + line)
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val max = r - l
        var x = 0; var y = 0; var line = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (x > 0 && x + c.measuredWidth > max) { x = 0; y += line + gap; line = 0 }
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
            x += c.measuredWidth + gap; line = maxOf(line, c.measuredHeight)
        }
    }
}
