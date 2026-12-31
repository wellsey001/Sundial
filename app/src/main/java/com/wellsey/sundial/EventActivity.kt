package com.wellsey.sundial

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ContentUris
import android.content.Intent
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import android.text.InputType
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Adds, edits, views and deletes one event. */
class EventActivity : Activity() {
    private lateinit var prefs: Prefs
    private var d = EventData()
    private var oldRrule: String? = null
    private var instanceBegin = 0L
    private var isNew = true
    private var readOnly = false
    private var calendars: List<CalInfo> = emptyList()

    private lateinit var titleEdit: EditText
    private lateinit var allDaySwitch: Switch
    private lateinit var startDate: TextView
    private lateinit var startTime: TextView
    private lateinit var endDate: TextView
    private lateinit var endTime: TextView
    private lateinit var repeatText: TextView
    private lateinit var repeatNote: TextView
    private lateinit var calDot: View
    private lateinit var calText: TextView
    private lateinit var remindersBox: LinearLayout
    private lateinit var locationEdit: EditText
    private lateinit var notesEdit: EditText
    private lateinit var suggestBox: LinearLayout
    private lateinit var formScroll: ScrollView
    private lateinit var formBody: LinearLayout
    private lateinit var locationCard: View
    private lateinit var mapCard: MapCard
    private lateinit var filesBox: LinearLayout
    private val searchIo = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val mapIo = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private var settingLocation = false
    private var searchToken = 0
    private var mapToken = 0
    private val searchRun = Runnable { searchPlaces() }

    private val repeats = listOf(
        null to "Does not repeat",
        "FREQ=DAILY" to "Every day",
        "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR" to "Every weekday",
        "FREQ=WEEKLY" to "Every week",
        "FREQ=WEEKLY;INTERVAL=2" to "Every two weeks",
        "FREQ=MONTHLY" to "Every month",
        "FREQ=YEARLY" to "Every year",
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        styleWindow()
        prefs = Prefs(this)
        if (!Cal.hasPermission(this)) {
            requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 1)
            return
        }
        setup()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 1) return
        if (Cal.hasPermission(this)) setup() else finish()
    }

    private fun setup() {
        calendars = Cal.calendars(this)
        if (!readIntent()) {
            Toast.makeText(this, "That event couldn't be found", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        buildUi()
        refresh()
        if (isNew) {
            titleEdit.requestFocus()
            titleEdit.postDelayed({
                getSystemService(InputMethodManager::class.java)?.showSoftInput(titleEdit, InputMethodManager.SHOW_IMPLICIT)
            }, 250)
        }
    }

    /** Works out which event to show. Returns false if it doesn't exist. */
    private fun readIntent(): Boolean {
        val i = intent
        var id = i.getLongExtra("eventId", -1)
        val data = i.data
        if (id < 0 && data != null && data.pathSegments.size >= 2 && data.pathSegments[0] == "events") {
            id = try { ContentUris.parseId(data) } catch (_: Exception) { -1 }
        }
        val begin = i.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0)
        val end = i.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0)

        if (id >= 0) {
            d = Cal.load(this, id, begin, end) ?: return false
            isNew = false
            oldRrule = d.rrule
            instanceBegin = if (d.rrule != null) (if (begin > 0) begin else d.dtstart) else 0
            val cal = calendars.firstOrNull { it.id == d.calendarId }
            readOnly = cal == null || !cal.writable
            return true
        }

        // New event
        isNew = true
        val allDay = i.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false)
        val start: LocalDateTime
        var finish: LocalDateTime
        if (begin > 0) {
            start = if (allDay) Cal.utcDate(begin).atStartOfDay() else Cal.localDateTime(begin)
            finish = when {
                end <= 0 -> if (allDay) start else start.plusHours(1)
                allDay -> Cal.utcDate(end).minusDays(1).atStartOfDay()
                else -> Cal.localDateTime(end)
            }
            if (finish.isBefore(start)) finish = start
        } else {
            val day = if (i.hasExtra("date")) LocalDate.ofEpochDay(i.getLongExtra("date", 0)) else LocalDate.now()
            val now = LocalTime.now()
            // Next whole hour today, 9am on other days
            val t = if (day == LocalDate.now() && now.hour < 23) LocalTime.of(now.hour + 1, 0) else LocalTime.of(9, 0)
            start = day.atTime(t)
            finish = start.plusHours(1)
        }
        d = EventData(
            title = i.getStringExtra(Events.TITLE) ?: "",
            location = i.getStringExtra(Events.EVENT_LOCATION) ?: "",
            notes = i.getStringExtra(Events.DESCRIPTION) ?: "",
            allDay = allDay,
            start = start,
            end = finish,
            reminders = (if (allDay) prefs.defaultAllDayReminders else prefs.defaultReminders).toMutableList(),
        )
        i.getStringExtra(Events.RRULE)?.takeIf { it.isNotEmpty() }?.let { d.rrule = it }
        d.calendarId = pickDefaultCalendar()
        return true
    }

    private fun writableCalendars() = calendars.filter { it.writable && it.id !in prefs.hidden }
        .ifEmpty { calendars.filter { it.writable } }

    private fun pickDefaultCalendar(): Long {
        var list = writableCalendars()
        if (list.isEmpty()) {
            Cal.createLocalCalendar(this)
            calendars = Cal.calendars(this)
            list = writableCalendars()
        }
        return list.firstOrNull { it.id == prefs.defaultCalendar }?.id
            ?: list.firstOrNull { it.primary && it.accountType == "com.google" }?.id
            ?: list.firstOrNull { it.primary }?.id
            ?: list.firstOrNull()?.id
            ?: -1
    }

    // ---------------------------------------------------------------- layout

    private fun buildUi() {
        val root = vbox()

        val bar = hbox().apply { setPadding(dp(8), dp(10), dp(14), dp(10)) }
        bar.addView(iconButton(Icon.Kind.CLOSE, "Close") { finish() })
        bar.addView(label(if (readOnly) "Event" else if (isNew) "New event" else "Edit event", 18f, Pal.text, bold = true)
            .apply { setPadding(dp(8), 0, 0, 0) }, lp(0, WRAP, 1f))
        if (!readOnly) bar.addView(pill("Save", true) { save() })
        root.addView(bar, lp(MATCH, WRAP))

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
        val body = vbox().apply { setPadding(dp(14), dp(4), dp(14), dp(32)) }
        scroll.addView(body, FrameLayout.LayoutParams(MATCH, WRAP))
        root.addView(scroll, lp(MATCH, 0, 1f))
        formScroll = scroll
        formBody = body

        // Title
        titleEdit = edit("Add title", 22f, multi = false).apply {
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        body.addView(card(titleEdit))

        // When
        val whenCard = vbox()
        allDaySwitch = Switch(this).apply {
            isEnabled = !readOnly
            setOnCheckedChangeListener { _, on ->
                if (on == d.allDay) return@setOnCheckedChangeListener
                d.allDay = on
                // Untouched defaults switch to the defaults for the other kind of event
                val from = if (on) prefs.defaultReminders else prefs.defaultAllDayReminders
                if (d.reminders.sortedDescending() == from.sortedDescending()) {
                    d.reminders = (if (on) prefs.defaultAllDayReminders else prefs.defaultReminders).toMutableList()
                }
                if (on) {
                    d.start = d.start.toLocalDate().atStartOfDay()
                    d.end = d.end.toLocalDate().atStartOfDay()
                } else {
                    d.start = d.start.toLocalDate().atTime(9, 0)
                    d.end = d.end.toLocalDate().atTime(10, 0)
                }
                refresh()
            }
        }
        whenCard.addView(row(Icon.Kind.CLOCK, label("All day", 16f), allDaySwitch) { if (!readOnly) allDaySwitch.toggle() })
        startDate = chip { pickDate(true) }
        startTime = chip { pickTime(true) }
        endDate = chip { pickDate(false) }
        endTime = chip { pickTime(false) }
        whenCard.addView(timeRow("Starts", startDate, startTime))
        whenCard.addView(timeRow("Ends", endDate, endTime))
        repeatText = label("", 16f)
        whenCard.addView(row(Icon.Kind.REPEAT, repeatText, null) { pickRepeat() })
        repeatNote = label("Changes apply to every repeat of this event.", 12f, Pal.sub, lines = 0)
            .apply { setPadding(dp(52), 0, dp(8), dp(10)) }
        whenCard.addView(repeatNote)
        body.addView(card(whenCard))

        // Calendar + reminder
        val metaCard = vbox()
        val calBox = hbox()
        calDot = View(this)
        calBox.addView(calDot, lp(dp(12), dp(12)).apply { rightMargin = dp(10) })
        calText = label("", 16f)
        calBox.addView(calText, lp(0, WRAP, 1f))
        metaCard.addView(row(Icon.Kind.CALENDAR, calBox, null) { pickCalendar() })
        remindersBox = vbox()
        metaCard.addView(remindersBox, lp(MATCH, WRAP))
        body.addView(card(metaCard))

        // Location + notes
        val moreCard = vbox()
        locationEdit = edit("Add location", 16f, multi = false)
        notesEdit = edit("Add notes", 16f, multi = true)
        moreCard.addView(row(Icon.Kind.PIN, locationEdit, null, null))
        suggestBox = vbox().apply { setPadding(dp(8), 0, dp(8), 0); visibility = View.GONE }
        moreCard.addView(suggestBox, lp(MATCH, WRAP))
        mapCard = MapCard(this).apply {
            visibility = View.GONE
            setOnClickListener { Places.openInMaps(this@EventActivity, locationEdit.text.toString().trim(), shown) }
        }
        moreCard.addView(mapCard, lp(MATCH, dp(150)).apply { setMargins(dp(10), dp(2), dp(10), dp(10)) })
        if (!readOnly) wireLocationSearch()
        moreCard.addView(row(Icon.Kind.NOTES, notesEdit, null, null))
        locationCard = card(moreCard)
        body.addView(locationCard)

        // Files: tickets, boarding passes, confirmations. Kept in Sundial, so even read-only calendars can have them.
        filesBox = vbox()
        body.addView(card(filesBox))
        showFiles()

        if (!isNew) {
            body.addView(label("Share event", 16f, Pal.accent, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(14), dp(14), dp(14))
                pressable(dpf(18f))
                setOnClickListener { shareEvent() }
            }, lp(MATCH, WRAP))
        }
        val whereNext = Intent("com.wellsey.wherenext.ADD").setPackage("com.wellsey.wherenext")
        if (!isNew && packageManager.resolveActivity(whereNext, 0) != null) {
            body.addView(label("Add to Where Next?", 16f, Pal.accent, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(4), dp(14), dp(14))
                pressable(dpf(18f))
                setOnClickListener {
                    // Opens Where Next?'s plan screen filled in, to check and save to a trip
                    startActivity(Intent(whereNext).putExtra("name", d.title).putExtra("place", d.location)
                        .putExtra("date", d.start.toLocalDate().toString())
                        .putExtra("time", if (d.allDay) null else d.start.toLocalTime().withSecond(0).withNano(0).toString())
                        .putExtra("notes", d.notes.take(500)))
                }
            }, lp(MATCH, WRAP))
        }
        if (!isNew && !readOnly) {
            body.addView(label("Delete event", 16f, Pal.danger, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(16))
                pressable(dpf(16f))
                setOnClickListener { confirmDelete() }
            }, lp(MATCH, WRAP).apply { topMargin = dp(8) })
        }
        if (readOnly) {
            body.addView(label("This calendar is read-only, so this event can't be changed here.", 13f, Pal.sub, lines = 0)
                .apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(12), dp(16), 0) })
        }

        titleEdit.setText(d.title)
        settingLocation = true
        locationEdit.setText(d.location)
        settingLocation = false
        loadMap(d.location)
        notesEdit.setText(d.notes)
        allDaySwitch.isChecked = d.allDay
        setSkyContent(root)
    }

    // ---------------------------------------------------------------- location search + map

    private fun wireLocationSearch() {
        locationEdit.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (settingLocation) return
                ui.removeCallbacks(searchRun)
                ui.postDelayed(searchRun, 300)
            }
        })
        locationEdit.setOnFocusChangeListener { _, focused ->
            if (focused) {
                // Lift the location box to the top so suggestions have room above the keyboard
                formBody.setPadding(formBody.paddingLeft, formBody.paddingTop, formBody.paddingRight, dp(480))
                formScroll.postDelayed({ scrollToLocation() }, 250)
                // Knowing roughly where you are puts nearby places first. Asked once.
                if (!prefs.askedLocation &&
                    checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    prefs.askedLocation = true
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), 5)
                }
            } else {
                formBody.setPadding(formBody.paddingLeft, formBody.paddingTop, formBody.paddingRight, dp(32))
                hideSuggestions()
                val t = locationEdit.text.toString().trim()
                if (t != shownText) loadMap(t)
            }
        }
        locationEdit.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        locationEdit.setOnEditorActionListener { v, _, _ ->
            v.clearFocus()
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
            true
        }
    }

    /** The location text the map currently shows. */
    private var shownText = ""

    private fun searchPlaces() {
        val q = locationEdit.text.toString().trim()
        val t = ++searchToken
        if (q.length < 3 || !locationEdit.hasFocus()) { hideSuggestions(); return }
        searchIo.execute {
            val found = Places.search(this, q)
            ui.post { if (t == searchToken && locationEdit.hasFocus()) showSuggestions(found) }
        }
    }

    private fun hideSuggestions() {
        searchToken++
        suggestBox.removeAllViews()
        suggestBox.visibility = View.GONE
    }

    private fun showSuggestions(list: List<Place>) {
        suggestBox.removeAllViews()
        if (list.isEmpty()) { suggestBox.visibility = View.GONE; return }
        for (p in list.take(5)) {
            val r = dpf(14f)
            val row = hbox().apply {
                setPadding(dp(10), dp(9), dp(10), dp(9))
                background = rounded(Pal.surface, r)
                pressable(r)
                setOnClickListener { pickPlace(p) }
                layoutParams = lp(MATCH, WRAP).apply { bottomMargin = dp(6) }
            }
            row.addView(Icon(this, Icon.Kind.PIN, Pal.accent), lp(dp(20), dp(20)).apply { rightMargin = dp(12) })
            val col = vbox()
            col.addView(label(p.name.ifBlank { p.address }, 15f, Pal.text, bold = true))
            if (p.name.isNotBlank() && p.address.isNotBlank()) {
                col.addView(label(p.address, 12.5f, Pal.sub).apply { setPadding(0, dp(2), 0, 0) })
            }
            row.addView(col, lp(0, WRAP, 1f))
            suggestBox.addView(row)
        }
        val credit = if (Places.usingGoogle(this)) "Results from Google" else "Results from OpenStreetMap"
        suggestBox.addView(label(credit, 11f, Pal.faint).apply { setPadding(dp(6), 0, 0, dp(6)) })
        if (suggestBox.visibility != View.VISIBLE) {
            suggestBox.visibility = View.VISIBLE
            suggestBox.staggerIn(this)
        }
        scrollToLocation()
    }

    private fun scrollToLocation() {
        formScroll.smoothScrollTo(0, (locationCard.top - dp(8)).coerceAtLeast(0))
    }

    private fun pickPlace(p: Place) {
        hideSuggestions()
        settingLocation = true
        locationEdit.setText(p.text)
        locationEdit.setSelection(locationEdit.text.length)
        settingLocation = false
        locationEdit.clearFocus()
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(locationEdit.windowToken, 0)
        val text = p.text
        val t = ++mapToken
        mapIo.execute {
            val full = Places.resolve(this, p)
            Places.remember(this, text, full)
            showMapFor(text, full, t)
        }
    }

    private fun loadMap(text: String) {
        val t = ++mapToken
        if (text.isBlank()) {
            shownText = ""
            mapCard.visibility = View.GONE
            return
        }
        mapIo.execute {
            val p = Places.find(this, text)
            if (p == null) ui.post { if (t == mapToken) { mapCard.visibility = View.GONE; shownText = "" } }
            else showMapFor(text, p, t)
        }
    }

    /** Runs on the map thread: fetches the image, then shows it. */
    private fun showMapFor(text: String, p: Place, token: Int) {
        val w = (resources.displayMetrics.widthPixels - dp(76)).coerceAtLeast(dp(200))
        val h = dp(150)
        val bmp = Places.mapImage(this, p, w, h)
        val google = Places.usingGoogle(this)
        ui.post {
            if (token != mapToken) return@post
            if (bmp == null) { mapCard.visibility = View.GONE; return@post }
            shownText = text
            mapCard.show(p, bmp, google)
        }
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        searchIo.shutdownNow()
        mapIo.shutdownNow()
        super.onDestroy()
    }

    private fun showFiles() {
        filesBox.removeAllViews()
        for (f in Attach.list(this, d.id)) {
            val names = vbox()
            names.addView(label(f.name, 16f, Pal.text, lines = 2))
            names.addView(label("${f.extension.uppercase().ifEmpty { "File" }} · ${Attach.size(f)}", 13f, Pal.sub).apply { setPadding(0, dp(2), 0, 0) })
            val r = hbox().apply { setPadding(dp(14), dp(10), dp(6), dp(10)); minimumHeight = dp(52) }
            r.addView(Icon(this, Icon.Kind.CLIP, Pal.accent), lp(dp(22), dp(22)).apply { rightMargin = dp(16) })
            r.addView(names, lp(0, WRAP, 1f))
            r.addView(iconButton(Icon.Kind.MORE, "More") {
                AlertDialog.Builder(this).setTitle(f.name)
                    .setItems(arrayOf("Open", "Share", "Remove")) { _, which ->
                        when (which) {
                            0 -> Attach.open(this, f)
                            1 -> Attach.share(this, f)
                            2 -> AlertDialog.Builder(this).setTitle("Remove ${f.name}?")
                                .setMessage("It's only removed from this event. The original file isn't touched.")
                                .setPositiveButton("Remove") { _, _ -> Attach.remove(f); showFiles(); AgendaWidget.refresh(this) }
                                .setNegativeButton("Cancel", null).show()
                        }
                    }.show()
            })
            r.pressable(dpf(16f))
            r.setOnClickListener { Attach.open(this, f) }
            filesBox.addView(r)
        }
        val add = label(if (filesBox.childCount == 0) "Add tickets or files" else "Add another file", 16f, Pal.sub)
        filesBox.addView(row(Icon.Kind.CLIP, add, null) {
            val pick = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
            try { startActivityForResult(pick, 41) } catch (e: Exception) { Toast.makeText(this, "No file picker on this phone", Toast.LENGTH_SHORT).show() }
        }.apply {
            // Files can be added to read-only calendars too: they live in Sundial, not the calendar.
            if (readOnly) {
                pressable(dpf(16f))
                setOnClickListener {
                    val pick = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE)
                        .setType("*/*").putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
                    try { startActivityForResult(pick, 41) } catch (e: Exception) { }
                }
            }
        })
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 41 || resultCode != RESULT_OK || data == null) return
        val uris = buildList {
            data.clipData?.let { c -> for (i in 0 until c.itemCount) add(c.getItemAt(i).uri) }
            if (isEmpty()) data.data?.let { add(it) }
        }
        if (uris.isEmpty()) return
        Toast.makeText(this, if (uris.size == 1) "Adding the file…" else "Adding ${uris.size} files…", Toast.LENGTH_SHORT).show()
        Thread {
            val failed = uris.count { Attach.add(this, d.id, it) == null }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                showFiles()
                AgendaWidget.refresh(this)
                if (failed > 0) Toast.makeText(this, "Couldn't add $failed ${if (failed == 1) "file" else "files"}", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    override fun finish() {
        // Files picked for a new event that wasn't saved go with it.
        if (isNew && !saved) Attach.clearPending(this)
        super.finish()
    }

    private var saved = false

    private fun card(content: View): View {
        val c = FrameLayout(this).apply {
            glass(dpf(24f))
            setPadding(dp(4), dp(6), dp(4), dp(6))
            layoutParams = lp(MATCH, WRAP).apply { bottomMargin = dp(12) }
        }
        c.addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
        return c
    }

    private fun row(icon: Icon.Kind, content: View, trailing: View?, onClick: (() -> Unit)? = null): View {
        val r = hbox(if (content is EditText && (content.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) Gravity.TOP else Gravity.CENTER_VERTICAL)
        r.setPadding(dp(14), dp(10), dp(14), dp(10))
        r.minimumHeight = dp(52)
        r.addView(Icon(this, icon, Pal.sub), lp(dp(22), dp(22)).apply { rightMargin = dp(16); topMargin = dp(2) })
        r.addView(content, lp(0, WRAP, 1f))
        if (trailing != null) r.addView(trailing)
        if (onClick != null && !readOnly) {
            r.pressable(dpf(16f))
            r.setOnClickListener { onClick() }
        }
        return r
    }

    private fun timeRow(name: String, date: TextView, time: TextView): View {
        val r = hbox()
        r.setPadding(dp(52), dp(4), dp(14), dp(8))
        r.addView(label(name, 15f, Pal.sub), lp(0, WRAP, 1f))
        r.addView(date, lp(WRAP, WRAP).apply { rightMargin = dp(8) })
        r.addView(time)
        return r
    }

    private fun chip(onClick: () -> Unit): TextView = label("", 15f, Pal.text, bold = true).apply {
        val radius = dpf(12f)
        background = rounded(Pal.surface2, radius)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        if (!readOnly) {
            pressable(radius)
            setOnClickListener { onClick() }
        }
    }

    private fun edit(hint: String, size: Float, multi: Boolean): EditText = EditText(this).apply {
        this.hint = hint
        textSize = size
        setTextColor(Pal.text)
        setHintTextColor(Pal.faint)
        background = null
        setPadding(0, dp(4), 0, dp(4))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            (if (multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        if (multi) minLines = 3
        isEnabled = !readOnly
        if (readOnly) setTextColor(Pal.text)
    }

    // ---------------------------------------------------------------- state

    private fun refresh() {
        val dateFmt = DateTimeFormatter.ofPattern(if (d.start.year == d.end.year && d.start.year == LocalDate.now().year) "EEE d MMM" else "EEE d MMM yyyy")
        val timeFmt = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a")
        startDate.text = d.start.format(dateFmt)
        endDate.text = d.end.format(dateFmt)
        startTime.text = d.start.format(timeFmt)
        endTime.text = d.end.format(timeFmt)
        startTime.visibility = if (d.allDay) View.GONE else View.VISIBLE
        endTime.visibility = if (d.allDay) View.GONE else View.VISIBLE
        val badEnd = if (d.allDay) d.end.toLocalDate().isBefore(d.start.toLocalDate()) else d.end.isBefore(d.start)
        endDate.paintFlags = if (badEnd) endDate.paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
        else endDate.paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG.inv()

        repeatText.text = repeats.firstOrNull { it.first == d.rrule }?.second ?: describeRule(d.rrule)
        repeatNote.visibility = if (!isNew && oldRrule != null && !readOnly) View.VISIBLE else View.GONE

        val cal = calendars.firstOrNull { it.id == d.calendarId }
        calText.text = cal?.name ?: "No calendar"
        calDot.background = rounded(cal?.color ?: Pal.faint, dpf(6f))
        showReminders()
    }

    private fun showReminders() {
        remindersBox.removeAllViews()
        d.reminders = d.reminders.filter { it >= 0 }.distinct().sortedDescending().toMutableList()
        for ((i, m) in d.reminders.withIndex()) {
            val remove = if (readOnly) null else Icon(this, Icon.Kind.CLOSE, Pal.sub).apply {
                contentDescription = "Remove reminder"
                setPadding(dp(5), dp(5), dp(5), dp(5))
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
                pressable(dpf(15f))
                setOnClickListener {
                    d.reminders.remove(m)
                    showReminders()
                }
            }
            val r = row(Icon.Kind.BELL, label(ReminderOptions.label(this, m, d.allDay), 16f), remove) { pickReminder(i) }
            if (i > 0) (r as LinearLayout).getChildAt(0).visibility = View.INVISIBLE
            remindersBox.addView(r)
        }
        if (readOnly) {
            if (d.reminders.isEmpty()) remindersBox.addView(row(Icon.Kind.BELL, label("No reminders", 16f, Pal.sub), null))
            return
        }
        if (d.reminders.size < ReminderOptions.MAX) {
            val add = row(Icon.Kind.BELL, label(if (d.reminders.isEmpty()) "Add a reminder" else "Add another reminder",
                16f, Pal.accent, bold = true), null) { pickReminder(-1) }
            if (d.reminders.isNotEmpty()) (add as LinearLayout).getChildAt(0).visibility = View.INVISIBLE
            remindersBox.addView(add)
        }
    }

    private fun describeRule(rule: String?): String {
        if (rule == null) return "Does not repeat"
        val freq = Regex("FREQ=(\\w+)").find(rule)?.groupValues?.get(1)
        return when (freq) {
            "DAILY" -> "Repeats daily (custom)"
            "WEEKLY" -> "Repeats weekly (custom)"
            "MONTHLY" -> "Repeats monthly (custom)"
            "YEARLY" -> "Repeats yearly (custom)"
            else -> "Repeats (custom)"
        }
    }


    private fun pickDate(isStart: Boolean) {
        val cur = if (isStart) d.start else d.end
        DatePickerDialog(this, { _, y, m, day ->
            val chosen = LocalDate.of(y, m + 1, day)
            if (isStart) {
                val length = Duration.between(d.start, d.end)
                d.start = chosen.atTime(d.start.toLocalTime())
                d.end = d.start.plus(if (length.isNegative) Duration.ZERO else length)
            } else {
                d.end = chosen.atTime(d.end.toLocalTime())
                if (d.end.isBefore(d.start)) {
                    d.end = if (d.allDay) d.start else d.start.plusHours(1)
                }
            }
            refresh()
        }, cur.year, cur.monthValue - 1, cur.dayOfMonth).apply {
            datePicker.firstDayOfWeek = prefs.weekStart.value % 7 + 1
        }.show()
    }

    private fun pickTime(isStart: Boolean) {
        val cur = if (isStart) d.start else d.end
        TimePickerDialog(this, { _, h, min ->
            if (isStart) {
                val length = Duration.between(d.start, d.end)
                d.start = d.start.toLocalDate().atTime(h, min)
                d.end = d.start.plus(if (length.isNegative) Duration.ofHours(1) else length)
            } else {
                d.end = d.end.toLocalDate().atTime(h, min)
                if (d.end.isBefore(d.start)) {
                    // Probably meant the next day
                    d.end = d.end.plusDays(1)
                }
            }
            refresh()
        }, cur.hour, cur.minute, DateFormat.is24HourFormat(this)).show()
    }

    private fun pickRepeat() {
        val items = repeats.map { it.second }.toMutableList()
        val custom = d.rrule != null && repeats.none { it.first == d.rrule }
        if (custom) items += describeRule(d.rrule)
        val checked = if (custom) items.size - 1 else repeats.indexOfFirst { it.first == d.rrule }
        AlertDialog.Builder(this)
            .setTitle("Repeat")
            .setSingleChoiceItems(items.toTypedArray(), checked) { dlg, which ->
                if (which < repeats.size) d.rrule = repeats[which].first
                refresh()
                dlg.dismiss()
            }
            .show()
    }

    /** Adds a reminder ([index] = -1) or changes the one at [index]. */
    private fun pickReminder(index: Int) {
        val current = d.reminders.getOrNull(index)
        val base = if (d.allDay) ReminderOptions.allDay else ReminderOptions.timed
        val opts = base.filter { it == current || it !in d.reminders }.toMutableList()
        if (current != null && current !in opts) opts.add(0, current)
        val names = opts.map { ReminderOptions.label(this, it, d.allDay) } + "Custom…"
        val choose = { m: Int ->
            if (index >= 0 && index < d.reminders.size) d.reminders[index] = m
            else if (m !in d.reminders) d.reminders += m
            showReminders()
        }
        AlertDialog.Builder(this)
            .setTitle(if (index < 0) "Add a reminder" else "Reminder")
            .setSingleChoiceItems(names.toTypedArray(), if (current != null) opts.indexOf(current) else -1) { dlg, which ->
                dlg.dismiss()
                if (which < opts.size) choose(opts[which]) else customReminder(choose)
            }
            .show()
    }

    private fun numberPicker(min: Int, max: Int, value: Int, labels: Array<String>? = null) =
        android.widget.NumberPicker(this).apply {
            minValue = min
            maxValue = max
            if (labels != null) displayedValues = labels
            this.value = value
            wrapSelectorWheel = false
        }

    private fun customReminder(choose: (Int) -> Unit) {
        val box = hbox(Gravity.CENTER).apply { setPadding(dp(16), dp(8), dp(16), 0) }
        if (d.allDay) {
            // N days before, then the time of day
            val days = numberPicker(0, 28, 1)
            box.addView(days)
            box.addView(label("days before", 16f, Pal.text).apply { setPadding(dp(12), 0, 0, 0) })
            AlertDialog.Builder(this)
                .setTitle("Custom reminder")
                .setView(box)
                .setPositiveButton("Next") { _, _ ->
                    TimePickerDialog(this, { _, h, min ->
                        val m = ReminderOptions.allDayMinutes(days.value, LocalTime.of(h, min))
                        if (m >= 0) choose(m)
                        else Toast.makeText(this, "Reminders for all-day events must be before midnight on the day",
                            Toast.LENGTH_LONG).show()
                    }, 9, 0, DateFormat.is24HourFormat(this)).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            val units = arrayOf("minutes", "hours", "days", "weeks")
            val sizes = intArrayOf(1, 60, 1440, 10080)
            val amount = numberPicker(1, 99, 20)
            val unit = numberPicker(0, units.size - 1, 0, units)
            box.addView(amount)
            box.addView(unit, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(12) })
            box.addView(label("before", 16f, Pal.text).apply { setPadding(dp(12), 0, 0, 0) })
            AlertDialog.Builder(this)
                .setTitle("Custom reminder")
                .setView(box)
                .setPositiveButton("Add") { _, _ -> choose(amount.value * sizes[unit.value]) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun pickCalendar() {
        if (!isNew) {
            Toast.makeText(this, "Events can't be moved to another calendar", Toast.LENGTH_SHORT).show()
            return
        }
        val list = writableCalendars()
        if (list.isEmpty()) return
        val names = list.map { if (it.account.isNotBlank() && it.account != it.name) "${it.name}  ·  ${it.account}" else it.name }
        AlertDialog.Builder(this)
            .setTitle("Calendar")
            .setSingleChoiceItems(names.toTypedArray(), list.indexOfFirst { it.id == d.calendarId }) { dlg, which ->
                d.calendarId = list[which].id
                prefs.defaultCalendar = d.calendarId
                refresh()
                dlg.dismiss()
            }
            .show()
    }

    private fun save() {
        d.title = titleEdit.text.toString().trim()
        d.location = locationEdit.text.toString().trim()
        d.notes = notesEdit.text.toString().trim()
        if (d.calendarId < 0) {
            Toast.makeText(this, "There's no calendar to save to", Toast.LENGTH_SHORT).show()
            return
        }
        if (d.allDay) {
            if (d.end.toLocalDate().isBefore(d.start.toLocalDate())) d.end = d.start
        } else if (d.end.isBefore(d.start)) {
            Toast.makeText(this, "The event ends before it starts", Toast.LENGTH_SHORT).show()
            return
        }
        val id = Cal.save(this, d, oldRrule, instanceBegin)
        if (id < 0) {
            Toast.makeText(this, "Couldn't save the event", Toast.LENGTH_SHORT).show()
            return
        }
        if (isNew) Attach.adoptPending(this, id)
        saved = true
        setResult(RESULT_OK)
        AgendaWidget.refresh(this)
        finish()
    }

    /** Sends the title, time and place as text. Notes stay private. */
    private fun shareEvent() {
        val day = d.start.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM"))
        val time = if (d.allDay) null else d.start.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        val text = listOf(d.title.ifBlank { "Event" }, listOfNotNull(day, time).joinToString(", "), d.location).filter { it.isNotBlank() }.joinToString("\n")
        startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text), null))
    }

    private fun confirmDelete() {
        if (oldRrule != null && instanceBegin > 0) {
            AlertDialog.Builder(this)
                .setTitle("Delete repeating event")
                .setItems(arrayOf("Only this one", "This and all repeats")) { _, which ->
                    val ok = if (which == 0) Cal.deleteOccurrence(this, d.id, instanceBegin) else Cal.deleteEvent(this, d.id).also { if (it) Attach.deleteAll(this, d.id) }
                    done(ok)
                }
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Delete this event?")
                .setPositiveButton("Delete") { _, _ -> done(Cal.deleteEvent(this, d.id).also { if (it) Attach.deleteAll(this, d.id) }) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun done(ok: Boolean) {
        if (!ok) {
            Toast.makeText(this, "Couldn't delete the event", Toast.LENGTH_SHORT).show()
            return
        }
        AgendaWidget.refresh(this)
        finish()
    }
}
