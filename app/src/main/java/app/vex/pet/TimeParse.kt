package app.vex.pet

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/** A parsed time and the words left over (e.g. "call Dave"). [explicitDay] is true when a date/day was named. */
data class When(val at: Long, val rest: String, val explicitDay: Boolean = false, val relative: Boolean = false)

/**
 * Natural-ish time phrases, all local to the phone's zone:
 * "in 20 minutes", "in an hour", "in half an hour", "at 3", "at 3pm", "at 15:30", "at noon",
 * "tomorrow", "tomorrow 9am", "tonight at 8", "on friday at 10", "on 5 dec at 9", "dec 5", "this evening".
 */
object TimeParse {
    private val I = RegexOption.IGNORE_CASE
    private val NUMWORDS = mapOf("a" to 1.0, "an" to 1.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0, "five" to 5.0,
        "six" to 6.0, "seven" to 7.0, "eight" to 8.0, "nine" to 9.0, "ten" to 10.0, "fifteen" to 15.0, "twenty" to 20.0,
        "thirty" to 30.0, "forty" to 40.0, "forty-five" to 45.0, "sixty" to 60.0, "couple of" to 2.0, "few" to 3.0)
    private val UNIT = """(seconds?|secs?|minutes?|mins?|hours?|hrs?|days?|weeks?)"""
    private val IN_REL = Regex("""\b(?:in|after)\s+(half\s+an?\s+hour|an?\s+hour\s+and\s+a\s+half|(\d+(?:\.\d+)?|a|an|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty|thirty|forty|forty-five|sixty|couple of|few)\s*$UNIT(?:\s+and\s+(\d+)\s*(minutes?|mins?))?)\b""", I)
    private val FOR_REL = Regex("""^(?:for\s+)?(\d+(?:\.\d+)?|a|an|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty|thirty|forty|forty-five|sixty)\s*$UNIT\b""", I)
    private val CLOCK = Regex("""\b(?:at\s+|@\s*|for\s+)?(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?(?=\s|$|[,.!?])""", I)
    private val AT_WORD = Regex("""\b(?:at\s+)?(noon|midday|midnight)\b""", I)
    private val TOMORROW = Regex("""\b(?:tomorrow|tmrw|tmr)\b""", I)
    private val TODAY = Regex("""\btoday\b""", I)
    private val TONIGHT = Regex("""\btonight\b""", I)
    private val PART = Regex("""\b(?:this\s+|in\s+the\s+)?(morning|afternoon|evening|arvo)\b""", I)
    private val DAYNAME = Regex("""\b(?:on\s+|this\s+|next\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun)\b""", I)
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val MON = """(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"""
    private val DATE1 = Regex("""\b(?:on\s+)?(?:the\s+)?(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?$MON\b""", I)
    private val DATE2 = Regex("""\b(?:on\s+)?$MON\s+(\d{1,2})(?:st|nd|rd|th)?\b""", I)

    private fun num(s: String) = s.toDoubleOrNull() ?: NUMWORDS[s.lowercase()] ?: 1.0
    private fun unitMs(u: String): Long = when {
        u.startsWith("sec", true) -> 1_000L
        u.startsWith("min", true) -> 60_000L
        u.startsWith("h", true) -> 3_600_000L
        u.startsWith("d", true) -> 86_400_000L
        else -> 7 * 86_400_000L
    }

    /** Duration like "20 minutes", "for 1.5 hours" (used for timers). */
    fun duration(text: String): Long? {
        val t = text.trim()
        IN_REL.find(t)?.let { return relMs(it) }
        FOR_REL.find(t)?.let { m -> return (num(m.groupValues[1]) * unitMs(m.groupValues[2])).toLong() }
        Regex("""(\d+(?:\.\d+)?)\s*$UNIT""", I).find(t)?.let { m -> return (num(m.groupValues[1]) * unitMs(m.groupValues[2])).toLong() }
        return null
    }

    private fun relMs(m: MatchResult): Long {
        val whole = m.groupValues[1].lowercase()
        if (whole.startsWith("half")) return 30 * 60_000L
        if (whole.contains("and a half")) return 90 * 60_000L
        var ms = (num(m.groupValues[2]) * unitMs(m.groupValues[3])).toLong()
        if (m.groupValues[4].isNotEmpty()) ms += m.groupValues[4].toLong() * 60_000L
        return ms
    }

    private fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim().trim(',', '.', ' ')
        .replace(Regex("""^(?:to|that|about|for)\s+""", I), "").replace(Regex("""\s+(?:to|at|on|for)$""", I), "").trim()

    fun parse(text: String, now: Long, zone: ZoneId = ZoneId.systemDefault(), preferAm: Boolean = false): When? {
        var t = " " + text.trim() + " "
        val nowZ = Instant.ofEpochMilli(now).atZone(zone)

        IN_REL.find(t)?.let { m ->
            val ms = relMs(m)
            if (ms <= 0) return null
            return When(now + ms, clean(t.removeRange(m.range)), relative = true)
        }

        var date: LocalDate? = null
        var explicitDay = false
        var part: String? = null

        fun cut(r: MatchResult) { t = t.removeRange(r.range).let { " $it " } }

        DATE1.find(t)?.let { m -> date = monthDay(m.groupValues[2], m.groupValues[1].toInt(), nowZ); explicitDay = date != null; if (date != null) cut(m) }
        if (date == null) DATE2.find(t)?.let { m -> date = monthDay(m.groupValues[1], m.groupValues[2].toInt(), nowZ); explicitDay = date != null; if (date != null) cut(m) }
        if (date == null) TOMORROW.find(t)?.let { m -> date = nowZ.toLocalDate().plusDays(1); explicitDay = true; cut(m) }
        if (date == null) TODAY.find(t)?.let { m -> date = nowZ.toLocalDate(); explicitDay = true; cut(m) }
        if (date == null) TONIGHT.find(t)?.let { m -> date = nowZ.toLocalDate(); explicitDay = true; part = "evening"; cut(m) }
        if (date == null) DAYNAME.find(t)?.let { m ->
            val dow = dayOf(m.groupValues[1])
            if (dow != null) {
                val next = m.value.trim().lowercase().startsWith("next")
                var d = nowZ.toLocalDate().with(TemporalAdjusters.nextOrSame(dow))
                if (d == nowZ.toLocalDate() && next) d = d.plusWeeks(1)
                date = d; explicitDay = true; cut(m)
            }
        }
        PART.find(t)?.let { m -> part = m.groupValues[1].lowercase().let { if (it == "arvo") "afternoon" else it }; cut(m) }

        var time: LocalTime? = null
        var ampmKnown = false
        AT_WORD.find(t)?.let { m ->
            time = if (m.groupValues[1].equals("midnight", true)) LocalTime.MIDNIGHT else LocalTime.NOON; ampmKnown = true; cut(m)
        }
        if (time == null) {
            // only accept a bare number as a time when it says "at"/"@" or has :mm / am / pm
            for (m in CLOCK.findAll(t)) {
                val hasAt = m.value.trim().lowercase().let { it.startsWith("at") || it.startsWith("@") }
                val mm = m.groupValues[2]; val ap = m.groupValues[3].lowercase().replace(".", "")
                if (!hasAt && mm.isEmpty() && ap.isEmpty()) continue
                var h = m.groupValues[1].toInt(); val mi = if (mm.isEmpty()) 0 else mm.toInt()
                if (h > 23 || mi > 59) continue
                if (ap == "pm" && h < 12) h += 12
                if (ap == "am" && h == 12) h = 0
                ampmKnown = ap.isNotEmpty() || h > 12 || h == 0 || (mm.isNotEmpty() && m.groupValues[1].length == 2 && m.groupValues[1].startsWith("0"))
                time = LocalTime.of(h, mi); cut(m); break
            }
        }

        if (time == null && date == null && part == null) return null

        val d0 = date ?: nowZ.toLocalDate()
        var tm = time
        if (tm == null) tm = when (part) { "morning" -> LocalTime.of(9, 0); "afternoon" -> LocalTime.of(15, 0); "evening" -> LocalTime.of(19, 0); else -> LocalTime.of(9, 0) }
        else if (!ampmKnown) {
            // "at 3": pick am/pm from the part of day, otherwise the next time it comes round
            val h = tm.hour
            if (part == "afternoon" || part == "evening") { if (h < 12) tm = tm.plusHours(12) }
            else if (part == "morning" || preferAm) { /* keep am ("wake me at 6" means 6am) */ }
            else if (h in 1..11) {
                val am = ZonedDateTime.of(d0, tm, zone)
                val pm = am.plusHours(12)
                tm = if (date == null) { if (am.toInstant().toEpochMilli() > now) tm else if (pm.toInstant().toEpochMilli() > now) tm.plusHours(12) else tm }
                    else if (h < 7) tm.plusHours(12) else tm // "tomorrow at 3" means 3pm; "tomorrow at 9" means 9am
            }
        }
        var z = ZonedDateTime.of(d0, tm, zone)
        if (date == null && z.toInstant().toEpochMilli() <= now) z = z.plusDays(1)
        if (z.toInstant().toEpochMilli() <= now) return null
        return When(z.toInstant().toEpochMilli(), clean(t), explicitDay)
    }

    private fun monthDay(mon: String, day: Int, nowZ: ZonedDateTime): LocalDate? {
        val mi = MONTHS.indexOf(mon.take(3).lowercase()) + 1
        if (mi <= 0) return null
        return try {
            var d = LocalDate.of(nowZ.year, mi, day)
            if (d.isBefore(nowZ.toLocalDate())) d = d.plusYears(1)
            d
        } catch (_: Exception) { null }
    }

    private fun dayOf(s: String): DayOfWeek? = when (s.lowercase().take(3)) {
        "mon" -> DayOfWeek.MONDAY; "tue" -> DayOfWeek.TUESDAY; "wed" -> DayOfWeek.WEDNESDAY; "thu" -> DayOfWeek.THURSDAY
        "fri" -> DayOfWeek.FRIDAY; "sat" -> DayOfWeek.SATURDAY; "sun" -> DayOfWeek.SUNDAY; else -> null
    }

    fun describe(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val z = Instant.ofEpochMilli(at).atZone(zone); val n = Instant.ofEpochMilli(now).atZone(zone)
        val time = java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.ENGLISH).format(z).lowercase()
        val days = java.time.temporal.ChronoUnit.DAYS.between(n.toLocalDate(), z.toLocalDate())
        return when (days) {
            0L -> "today $time"; 1L -> "tomorrow $time"
            in 2..6 -> z.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() } + " $time"
            else -> java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH).format(z) + " $time"
        }
    }
}
