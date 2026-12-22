package com.wellsey.sundial

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** An event read from an .ics file, already in this phone's time. */
data class IcsEvent(
    val title: String,
    val location: String,
    val notes: String,
    val allDay: Boolean,
    val start: LocalDateTime,
    /** For all-day events, the last day (inclusive), like [EventData.end]. */
    val end: LocalDateTime,
    val rrule: String?,
    val reminders: List<Int>,
)

/** Reads iCalendar (.ics) files: the kind booking sites, airlines, schools and other calendars export. */
object Ics {
    class Result(val events: List<IcsEvent>, val skipped: Int)

    private val zone: ZoneId get() = ZoneId.systemDefault()

    fun parse(text: String): Result {
        // Long lines are folded: a line starting with a space or tab carries on the one before.
        val lines = mutableListOf<String>()
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && lines.isNotEmpty()) lines[lines.size - 1] = lines.last() + raw.substring(1)
            else if (raw.isNotBlank()) lines += raw
        }
        val out = mutableListOf<IcsEvent>()
        var skipped = 0
        var props: MutableList<Prop>? = null
        var alarms = mutableListOf<Int>()
        var inAlarm = false
        var alarmTrigger: Prop? = null
        for (line in lines) {
            val p = prop(line) ?: continue
            when {
                p.name == "BEGIN" && p.value.equals("VEVENT", true) -> { props = mutableListOf(); alarms = mutableListOf() }
                p.name == "BEGIN" && p.value.equals("VALARM", true) -> { inAlarm = true; alarmTrigger = null }
                p.name == "END" && p.value.equals("VALARM", true) -> {
                    inAlarm = false
                    alarmTrigger?.let { t -> reminderOf(t)?.let { alarms += it } }
                }
                p.name == "END" && p.value.equals("VEVENT", true) -> {
                    val ev = props?.let { event(it, alarms) }
                    if (ev != null) out += ev else if (props != null) skipped++
                    props = null
                }
                inAlarm -> if (p.name == "TRIGGER") alarmTrigger = p
                else -> props?.add(p)
            }
        }
        return Result(out, skipped)
    }

    private class Prop(val name: String, val params: Map<String, String>, val value: String)

    private fun prop(line: String): Prop? {
        // NAME;PARAM=x;PARAM="a:b":VALUE. Colons inside quotes belong to the parameter.
        var quoted = false
        var colon = -1
        for (i in line.indices) {
            val c = line[i]
            if (c == '"') quoted = !quoted
            else if (c == ':' && !quoted) { colon = i; break }
        }
        if (colon < 0) return null
        val head = line.substring(0, colon).split(';')
        val params = head.drop(1).mapNotNull { s ->
            val eq = s.indexOf('=')
            if (eq < 0) null else s.substring(0, eq).uppercase() to s.substring(eq + 1).trim('"')
        }.toMap()
        return Prop(head[0].uppercase(), params, line.substring(colon + 1))
    }

    private fun unescape(s: String) = s.replace("\\n", "\n").replace("\\N", "\n").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\")

    private fun event(props: List<Prop>, alarms: List<Int>): IcsEvent? {
        fun one(n: String) = props.firstOrNull { it.name == n }
        if (one("STATUS")?.value.equals("CANCELLED", true)) return null
        // Changed single occurrences of a repeating event: the repeat itself is imported instead.
        if (one("RECURRENCE-ID") != null) return null
        val startProp = one("DTSTART") ?: return null
        val (start, allDay) = time(startProp) ?: return null
        val endProp = one("DTEND")
        var end: LocalDateTime = endProp?.let { time(it)?.first } ?: run {
            val d = one("DURATION")?.value?.let(::duration)
            if (d != null) start.plus(d) else if (allDay) start.plusDays(1) else start.plusHours(1)
        }
        // iCalendar's all-day end is the day after; Sundial wants the last day.
        if (allDay) end = maxOf(start, end.minusDays(1))
        if (end.isBefore(start)) end = start
        return IcsEvent(
            title = unescape(one("SUMMARY")?.value.orEmpty()).trim().ifEmpty { "(No title)" },
            location = unescape(one("LOCATION")?.value.orEmpty()).trim(),
            notes = unescape(one("DESCRIPTION")?.value.orEmpty()).trim(),
            allDay = allDay,
            start = start,
            end = end,
            rrule = one("RRULE")?.value?.trim()?.takeIf { it.isNotEmpty() },
            reminders = alarms.distinct().sortedDescending(),
        )
    }

    /** The start or end of an event, in this phone's time, and whether it's a whole day. */
    private fun time(p: Prop): Pair<LocalDateTime, Boolean>? = try {
        val v = p.value.trim()
        if (p.params["VALUE"].equals("DATE", true) || v.length == 8) {
            LocalDate.parse(v.take(8), DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay() to true
        } else {
            val local = LocalDateTime.parse(v.take(15), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
            val from = when {
                v.endsWith("Z") -> ZoneOffset.UTC
                p.params["TZID"] != null -> zoneOf(p.params["TZID"]!!)
                else -> zone
            }
            local.atZone(from).withZoneSameInstant(zone).toLocalDateTime() to false
        }
    } catch (e: Exception) {
        null
    }

    /** Time zone names from the file: proper ones, or the Windows names Outlook uses. */
    private fun zoneOf(id: String): ZoneId {
        val clean = id.trim().removePrefix("/")
        runCatching { return ZoneId.of(clean) }
        val windows = mapOf(
            "GMT Standard Time" to "Europe/London", "Greenwich Standard Time" to "Atlantic/Reykjavik",
            "W. Europe Standard Time" to "Europe/Berlin", "Romance Standard Time" to "Europe/Paris",
            "Central Europe Standard Time" to "Europe/Budapest", "Central European Standard Time" to "Europe/Warsaw",
            "E. Europe Standard Time" to "Europe/Chisinau", "GTB Standard Time" to "Europe/Bucharest",
            "FLE Standard Time" to "Europe/Kiev", "Eastern Standard Time" to "America/New_York",
            "Central Standard Time" to "America/Chicago", "Mountain Standard Time" to "America/Denver",
            "Pacific Standard Time" to "America/Los_Angeles", "AUS Eastern Standard Time" to "Australia/Sydney",
            "India Standard Time" to "Asia/Kolkata", "China Standard Time" to "Asia/Shanghai",
            "Tokyo Standard Time" to "Asia/Tokyo", "UTC" to "UTC", "Coordinated Universal Time" to "UTC",
        )
        windows[clean]?.let { return ZoneId.of(it) }
        // Some exporters write the city on the end, e.g. "(UTC+00:00) Dublin, Edinburgh, Lisbon, London".
        return if (clean.contains("London", true)) ZoneId.of("Europe/London") else zone
    }

    /** "P1DT2H30M", "-PT15M", "P1W". */
    private fun duration(s: String): Duration? {
        val m = Regex("([+-])?P(?:(\\d+)W)?(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?)?").matchEntire(s.trim()) ?: return null
        fun g(i: Int) = m.groupValues[i].toLongOrNull() ?: 0L
        val d = Duration.ofDays(g(2) * 7 + g(3)).plusHours(g(4)).plusMinutes(g(5)).plusSeconds(g(6))
        return if (m.groupValues[1] == "-") d.negated() else d
    }

    /** A reminder, in minutes before the start. Alarms after the start or tied to the end are left out. */
    private fun reminderOf(t: Prop): Int? {
        if (t.params["RELATED"].equals("END", true) || t.params["VALUE"].equals("DATE-TIME", true)) return null
        val d = duration(t.value) ?: return null
        val minutes = -d.toMinutes()
        return if (minutes in 0..40_320) minutes.toInt() else null
    }
}
