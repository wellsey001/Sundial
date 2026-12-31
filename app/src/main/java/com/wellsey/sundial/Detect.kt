package com.wellsey.sundial

import java.time.LocalDate
import java.time.LocalTime
import java.time.Month

/** One line of text read from a file. [size] is how tall the text was (bigger is more prominent), or 0 if unknown. */
data class TextLine(val text: String, val page: Int = 0, val size: Float = 0f)

enum class FoundKind(val label: String) { GIG("Gig"), HOTEL("Hotel"), FLIGHT("Flight"), TRAIN("Train"), COACH("Coach"), EVENT("Event") }

/** An event found in a file. Anything null wasn't found and is asked for. */
data class Found(
    val kind: FoundKind,
    val title: String,
    val date: LocalDate?,
    val start: LocalTime?,
    val endDate: LocalDate?,
    val end: LocalTime?,
    val allDay: Boolean = false,
    val place: String = "",
    val ref: String = "",
    val notes: String = "",
)

/**
 * Finds events in the text of a ticket, booking or itinerary: what it is, when it starts and ends, where, and the booking
 * reference. It reads the wording on the page, so it guesses; everything it finds is shown for checking before it's added.
 * No Android in here, so it's tested on its own.
 */
object Detect {
    private const val I = "(?i)"
    private const val MONTHS = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
    private val ISO = Regex("\\b(20\\d{2})-(\\d{1,2})-(\\d{1,2})\\b")
    private val NUMERIC = Regex("(?<![\\d£$€])(\\d{1,2})[/.](\\d{1,2})[/.](\\d{4}|\\d{2})(?![\\d.])")
    private val DAY_MONTH = Regex("$I\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?$MONTHS\\.?,?(?:\\s+(\\d{4}))?\\b")
    private val MONTH_DAY = Regex("$I\\b$MONTHS\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?,?(?:\\s+(\\d{4}))?\\b")
    private val CLOCK = Regex("$I(?<![\\d£$€.,])\\b([01]?\\d|2[0-3])[:.h]([0-5]\\d)(?!\\d)(?:\\s*([ap])\\.?m\\b\\.?)?(?![\\d%])")
    private val HOUR_AMPM = Regex("$I\\b(1[0-2]|0?[1-9])\\s*([ap])\\.?m\\b\\.?")
    /** Dates on these lines are about the booking, not the event. */
    private val NOT_EVENT = Regex("$I(booked|issued|order date|ordered|purchased|printed|date of birth|dob|transaction|payment|invoice|cancel(?:lation)? by|free cancellation|valid until|expires?)")
    private val BOILER = Regex("$I^(e-?ticket|ticket|tickets|admit one|your tickets?|order|booking confirmation|confirmation|itinerary|receipt|boarding pass|mobile ticket|print at home|keep this|barcode|scan|date|time|doors|venue|seat|row|block|section|entrance|gate|standing|general admission|ga|price|total|qty|quantity|name|customer|lead booker|page \\d+.*)$")
    private val BRANDS = Regex("$I\\b(ticketmaster|axs|dice|see tickets|gigantic|eventim|skiddle|ticketweb|eventbrite|live nation|booking\\.com|expedia|airbnb|hotels\\.com|trainline|national express|megabus|flixbus)\\b")
    private val REF = Regex("$I\\b(?:booking|confirmation|reservation|order|ticket)?\\s*(?:ref(?:erence)?|number|no\\.?|code|#|pnr|id)\\s*[:#]?\\s*([A-Z0-9][A-Z0-9./-]{4,19}[A-Z0-9])")
    private val VENUE_WORDS = Regex("$I\\b(arena|academy|hall|theatre|theater|stadium|club|centre|center|apollo|ballroom|roundhouse|forum|o2|garage|social|pavilion|dome|amphitheatre|warehouse|institute|barrowland|brixton|park|venue|lounge|tavern|cathedral|church|opera)\\b")
    private val HOTEL_WORDS = Regex("$I\\b(hotel|inn|lodge|suites|resort|hostel|apartments?|b&b|guest ?house|travelodge|premier inn|hilton|marriott|holiday inn|ibis|novotel|radisson|hyatt|sheraton|airbnb|cottage|villa)\\b")

    // ---------------------------------------------------------------- dates and times

    fun month(s: String): Month = Month.values().first { it.name.lowercase().startsWith(s.lowercase().take(3)) }

    /** Every date on a line, with where it is. A missing year means the next one coming up. */
    fun dates(s: String, today: LocalDate): List<Pair<LocalDate, IntRange>> {
        val out = ArrayList<Pair<LocalDate, IntRange>>()
        fun add(d: LocalDate?, r: IntRange) { if (d != null && out.none { it.second.first < r.last && r.first < it.second.last }) out += d to r }
        fun make(y: Int?, m: Int, d: Int): LocalDate? = runCatching {
            if (y != null) LocalDate.of(if (y < 100) 2000 + y else y, m, d)
            else LocalDate.of(today.year, m, d).let { if (it.isBefore(today.minusDays(30))) it.plusYears(1) else it }
        }.getOrNull()
        ISO.findAll(s).forEach { add(make(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()), it.range) }
        DAY_MONTH.findAll(s).forEach { add(make(it.groupValues[3].toIntOrNull(), month(it.groupValues[2]).value, it.groupValues[1].toInt()), it.range) }
        MONTH_DAY.findAll(s).forEach { add(make(it.groupValues[3].toIntOrNull(), month(it.groupValues[1]).value, it.groupValues[2].toInt()), it.range) }
        NUMERIC.findAll(s).forEach {
            val a = it.groupValues[1].toInt(); val b = it.groupValues[2].toInt(); val y = it.groupValues[3].toInt()
            // Day first, as in the UK, unless that can't be right
            add(if (b > 12 && a <= 12) make(y, a, b) else make(y, b, a), it.range)
        }
        return out.sortedBy { it.second.first }
    }

    /** Every time of day on a line, with where it is. */
    fun times(s: String): List<Pair<LocalTime, IntRange>> {
        val out = ArrayList<Pair<LocalTime, IntRange>>()
        CLOCK.findAll(s).forEach { m ->
            var h = m.groupValues[1].toInt()
            val ap = m.groupValues[3].lowercase()
            if (ap.isNotEmpty() && h > 12) return@forEach
            if (ap == "p" && h < 12) h += 12
            if (ap == "a" && h == 12) h = 0
            // "19.99" next to money, or "1.5" in a sentence, aren't times
            val before = s.substring(0, m.range.first).takeLast(2)
            if (m.value.contains('.') && ap.isEmpty() && (before.contains('£') || before.contains('$') || before.contains('€'))) return@forEach
            out += LocalTime.of(h, m.groupValues[2].toInt()) to m.range
        }
        HOUR_AMPM.findAll(s).forEach { m ->
            if (out.any { it.second.first <= m.range.first && m.range.first <= it.second.last }) return@forEach
            var h = m.groupValues[1].toInt()
            val ap = m.groupValues[2].lowercase()
            if (ap == "p" && h < 12) h += 12
            if (ap == "a" && h == 12) h = 0
            out += LocalTime.of(h, 0) to m.range
        }
        return out.sortedBy { it.second.first }
    }

    fun firstDate(s: String, today: LocalDate) = dates(s, today).firstOrNull()?.first
    fun firstTime(s: String) = times(s).firstOrNull()?.first

    // ---------------------------------------------------------------- reading a whole file

    fun read(all: List<TextLine>, today: LocalDate): List<Found> {
        val lines = all.map { it.copy(text = it.text.replace(Regex("\\s+"), " ").trim()) }.filter { it.text.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()
        val text = lines.joinToString("\n") { it.text }.lowercase()
        val kind = kindOf(text)
        val ref = ref(lines)
        return when (kind) {
            FoundKind.HOTEL -> listOf(hotel(lines, today, ref))
            FoundKind.FLIGHT, FoundKind.TRAIN, FoundKind.COACH -> travel(lines, today, ref, kind)
            else -> listOf(event(lines, today, ref, kind))
        }
    }

    fun kindOf(text: String): FoundKind {
        fun score(vararg w: String) = w.count { text.contains(it) }
        val scores = mapOf(
            FoundKind.FLIGHT to score("flight", "boarding", "gate", "airline", "airport", "terminal", "airways", "easyjet", "ryanair", "jet2", "baggage", "aircraft"),
            FoundKind.TRAIN to score("train", "platform", "carriage", "railcard", "trainline", "rail", "lner", "avanti", "northern", "great western", "eurostar", "coach c", "station"),
            FoundKind.COACH to score("national express", "megabus", "flixbus", "coach station", "bus station", "coach travel"),
            FoundKind.HOTEL to score("check-in", "check in", "check-out", "check out", "hotel", "nights", "room", "guests", "booking.com", "airbnb", "property", "your stay"),
            FoundKind.GIG to score("doors", "venue", "admit", "general admission", "standing", "ticketmaster", "axs", "dice", "see tickets", "gigantic", "eventim", "skiddle", "support", "tour", "live", "curfew"),
        )
        val best = scores.maxByOrNull { it.value }!!
        return if (best.value >= 2) best.key else FoundKind.EVENT
    }

    private fun ref(lines: List<TextLine>): String {
        for (l in lines) {
            val m = REF.find(l.text) ?: continue
            val code = m.groupValues[1]
            // A code has digits or is all capitals, and isn't a date or time
            if ((code.any { it.isDigit() } || code == code.uppercase()) && code.any { it.isLetterOrDigit() } && dates(code, LocalDate.now()).isEmpty() && code.length >= 5) return code
        }
        return ""
    }

    /** The first time on a line containing one of [words], after the word; or on the next line. */
    private fun timeNear(lines: List<TextLine>, vararg words: String): LocalTime? {
        for ((i, l) in lines.withIndex()) {
            val low = l.text.lowercase()
            val at = words.map { low.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: continue
            times(l.text).firstOrNull { it.second.first >= at }?.let { return it.first }
            lines.getOrNull(i + 1)?.let { n -> if (dates(n.text, LocalDate.now()).isEmpty() || times(n.text).isNotEmpty()) firstTime(n.text)?.let { return it } }
        }
        return null
    }

    private fun dateNear(lines: List<TextLine>, today: LocalDate, vararg words: String): LocalDate? {
        for ((i, l) in lines.withIndex()) {
            val low = l.text.lowercase()
            if (words.none { low.contains(it) }) continue
            firstDate(l.text, today)?.let { return it }
            lines.getOrNull(i + 1)?.let { n -> firstDate(n.text, today)?.let { return it } }
        }
        return null
    }

    /** Dates that are about the event (not when it was booked), in order. */
    private fun eventDates(lines: List<TextLine>, today: LocalDate) =
        lines.filter { !NOT_EVENT.containsMatchIn(it.text) }.flatMap { l -> dates(l.text, today).map { it.first } }

    /** What comes after "Venue:" or "Address", or on the next line. */
    private fun labelled(lines: List<TextLine>, vararg labels: String): String? {
        for ((i, l) in lines.withIndex()) {
            for (lab in labels) {
                val m = Regex("$I^$lab\\b\\s*[:\\-]?\\s*(.*)$").find(l.text) ?: continue
                val rest = m.groupValues[1].trim()
                if (rest.length >= 3) return rest
                lines.getOrNull(i + 1)?.text?.takeIf { it.length >= 3 }?.let { return it }
            }
        }
        return null
    }

    /** The most prominent line that reads like a name: big text near the top, not a date, time, price or a ticket word. */
    private fun headline(lines: List<TextLine>, avoid: Regex? = null): String? {
        val candidates = lines.withIndex().filter { (_, l) ->
            val t = l.text
            t.length in 2..70 && t.count { it.isLetter() } >= 2 && !BOILER.matches(t) && !BRANDS.containsMatchIn(t) &&
                dates(t, LocalDate.now()).isEmpty() && times(t).isEmpty() && !t.contains('£') && !t.contains('$') && !t.contains('€') &&
                !t.contains('@') && !t.startsWith("www", true) && !t.startsWith("http", true) && (avoid == null || !avoid.containsMatchIn(t)) &&
                !REF.containsMatchIn(t)
        }
        if (candidates.isEmpty()) return null
        val sized = candidates.any { it.value.size > 0f }
        val best = if (sized) candidates.filter { it.value.page == candidates.first().value.page }.maxByOrNull { it.value.size - it.index * 0.01f }
            else candidates.first()
        return best?.value?.text?.trim(' ', '-', ':', '|')
    }

    private fun lineMatching(lines: List<TextLine>, r: Regex) = lines.firstOrNull { r.containsMatchIn(it.text) && dates(it.text, LocalDate.now()).isEmpty() && it.text.length <= 90 }?.text

    // ---------------------------------------------------------------- kinds

    private fun event(lines: List<TextLine>, today: LocalDate, ref: String, kind: FoundKind): Found {
        val date = dateNear(lines, today, "date", "when", "event date") ?: eventDates(lines, today).firstOrNull { !it.isBefore(today) } ?: eventDates(lines, today).firstOrNull()
        // "19:00 - 23:00" on one line is a start and an end
        val range = lines.firstNotNullOfOrNull { l ->
            val t = times(l.text)
            if (t.size >= 2 && Regex("^\\s*(-|–|—|to|until|till)\\s*$", RegexOption.IGNORE_CASE).matches(l.text.substring(t[0].second.last + 1, t[1].second.first))) t[0].first to t[1].first else null
        }
        val doors = timeNear(lines, "doors")
        val show = timeNear(lines, "show", "starts", "start time", "begins", "performance", "on stage", "kick off", "kick-off")
        val start = doors ?: show ?: range?.first ?: timeNear(lines, "time") ?: lines.firstNotNullOfOrNull { l -> if (NOT_EVENT.containsMatchIn(l.text)) null else firstTime(l.text) }
        val end = timeNear(lines, "curfew", "ends", "end time", "finish", "until", "close") ?: range?.second?.takeIf { range.first == start }
        val place = labelled(lines, "venue", "location", "where", "address", "place") ?: lineMatching(lines, VENUE_WORDS) ?: ""
        val title = headline(lines, if (place.isNotEmpty()) Regex(Regex.escape(place), RegexOption.IGNORE_CASE) else null) ?: kind.label
        val notes = listOfNotNull(doors?.let { "Doors ${hm(it)}" }, show?.takeIf { doors != null && it != doors }?.let { "Show ${hm(it)}" }).joinToString(" · ")
        return Found(kind, title, date, start, date?.let { d -> if (end != null && start != null && end < start) d.plusDays(1) else d }, end, place = place, ref = ref, notes = notes)
    }

    private fun hotel(lines: List<TextLine>, today: LocalDate, ref: String): Found {
        val dates = eventDates(lines, today).distinct()
        val inDate = dateNear(lines, today, "check-in", "check in", "checkin", "arrival", "arriving", "from") ?: dates.firstOrNull()
        val outDate = dateNear(lines, today, "check-out", "check out", "checkout", "departure", "departing", "until")?.takeIf { inDate == null || it.isAfter(inDate) }
            ?: dates.firstOrNull { inDate != null && it.isAfter(inDate) }
        val inTime = timeNear(lines, "check-in", "check in", "checkin", "arrival")
        val outTime = timeNear(lines, "check-out", "check out", "checkout", "departure")
        val name = labelled(lines, "hotel", "property", "accommodation", "where you're staying")?.takeIf { it.length <= 80 }
            ?: lineMatching(lines, HOTEL_WORDS)?.takeIf { !it.lowercase().startsWith("check") } ?: headline(lines) ?: "Hotel"
        val nameAt = lines.indexOfFirst { it.text == name }
        val address = labelled(lines, "address", "location") ?: lines.getOrNull(nameAt + 1)?.text?.takeIf { nameAt >= 0 && (it.any(Char::isDigit) || it.contains(',')) && dates(it, today).isEmpty() } ?: ""
        val nights = if (inDate != null && outDate != null) java.time.temporal.ChronoUnit.DAYS.between(inDate, outDate) else 0
        // No times on the booking: an all-day stay from arriving to leaving
        val allDay = inTime == null && outTime == null
        val clean = name.replace(Regex("(?i)^(your )?(stay|booking|reservation) (at|with) "), "").trim()
        return Found(FoundKind.HOTEL, "Stay: $clean", inDate, inTime, outDate, outTime, allDay,
            place = listOf(clean, address).filter { it.isNotBlank() }.distinct().joinToString(", "), ref = ref,
            notes = if (nights > 0) "$nights night${if (nights == 1L) "" else "s"}" else "")
    }

    /** Each leg of a journey: set off and arrive. A return gives two. */
    private fun travel(lines: List<TextLine>, today: LocalDate, ref: String, kind: FoundKind): List<Found> {
        data class Leg(var date: LocalDate?, var dep: LocalTime? = null, var arr: LocalTime? = null, var from: String = "", var to: String = "")
        val legs = ArrayList<Leg>()
        var day: LocalDate? = null
        val depart = Regex("$I\\b(depart|departs|departure|dep|leaves?|from)\\b")
        val arrive = Regex("$I\\b(arrive|arrives|arrival|arr|to)\\b")
        for ((i, l) in lines.withIndex()) {
            if (!NOT_EVENT.containsMatchIn(l.text)) firstDate(l.text, today)?.let { day = it }
            val t = times(l.text)
            val nextTime = if (t.isEmpty()) lines.getOrNull(i + 1)?.let { firstTime(it.text) } else null
            if (depart.containsMatchIn(l.text) && (t.isNotEmpty() || nextTime != null)) {
                val time = t.firstOrNull()?.first ?: nextTime
                // Two times on one line ("09:30 London - 11:45 Paris") are setting off and arriving, unless the second is about the gate or boarding
                val second = t.getOrNull(1)?.takeIf { !Regex("(?i)gate|board|close|check").containsMatchIn(l.text.substring(t[0].second.last + 1, it.second.first)) }
                legs += Leg(day, time, second?.first)
            } else if (arrive.containsMatchIn(l.text) && (t.isNotEmpty() || nextTime != null) && legs.isNotEmpty() && legs.last().arr == null) {
                legs.last().arr = t.firstOrNull()?.first ?: nextTime
            }
        }
        if (legs.isEmpty()) {
            // No labels: pairs of times on dated lines
            day = null
            for (l in lines) {
                if (NOT_EVENT.containsMatchIn(l.text)) continue
                firstDate(l.text, today)?.let { day = it }
                val t = times(l.text)
                if (t.size >= 2) legs += Leg(day, t[0].first, t[1].first)
                else if (t.size == 1) { if (legs.isNotEmpty() && legs.last().arr == null && legs.last().date == day) legs.last().arr = t[0].first else legs += Leg(day, t[0].first) }
            }
        }
        if (legs.isEmpty()) legs += Leg(eventDates(lines, today).firstOrNull())
        val codes = Regex("\\b([A-Z]{3})\\s*(?:→|->|-|–|to|>)\\s*([A-Z]{3})\\b").find(lines.joinToString(" ") { it.text })
        val from = labelled(lines, "from", "departing from", "departure station", "origin", "departure airport") ?: codes?.groupValues?.get(1) ?: ""
        val to = labelled(lines, "to", "arriving at", "destination", "arrival station", "arrival airport") ?: codes?.groupValues?.get(2) ?: ""
        val flightNo = if (kind != FoundKind.FLIGHT) null else {
            val all = lines.joinToString("\n") { it.text }
            Regex("(?i)flight\\s*(?:no\\.?|number)?\\s*[:#]?\\s*\\b([A-Z0-9]{2,3})\\s?(\\d{2,4})\\b").find(all)?.let { it.groupValues[1].uppercase() + it.groupValues[2] }
                ?: lines.filter { it.text.contains("flight", true) }.firstNotNullOfOrNull { l ->
                    Regex("\\b([A-Z]{2}|[A-Z]\\d|\\d[A-Z])\\s?(\\d{2,4})\\b").find(l.text)?.let { it.groupValues[1] + it.groupValues[2] }
                }
        }
        val word = when (kind) { FoundKind.FLIGHT -> "Flight"; FoundKind.TRAIN -> "Train"; else -> "Coach" }
        return legs.take(4).mapIndexed { n, leg ->
            // A return goes the other way
            val (a, b) = if (n % 2 == 1 && from.isNotEmpty() && to.isNotEmpty()) to to from else from to to
            val title = listOfNotNull(word, flightNo?.takeIf { n == 0 }, b.takeIf { it.isNotEmpty() }?.let { "to ${short(it)}" }).joinToString(" ")
            val endDate = leg.date?.let { d -> if (leg.arr != null && leg.dep != null && leg.arr!! < leg.dep) d.plusDays(1) else d }
            Found(kind, title, leg.date, leg.dep, endDate, leg.arr, place = a, ref = ref,
                notes = listOfNotNull(a.takeIf { it.isNotEmpty() }?.let { "From $it" }, b.takeIf { it.isNotEmpty() }?.let { "To $it" }).joinToString(" · "))
        }
    }

    private fun short(s: String) = s.substringBefore(" (").substringBefore(",").trim()

    fun hm(t: LocalTime) = "%02d:%02d".format(t.hour, t.minute)
}
