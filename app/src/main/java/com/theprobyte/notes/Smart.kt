package com.theprobyte.notes

import java.util.Calendar

/**
 * Things in a note's words you can act on: a web address, an email, a phone number, a street address,
 * and a time ("tomorrow 9am", "friday at 3pm", "at 17:30") that a reminder could be set for. Found on the
 * phone with plain patterns, so it can be tested off the phone; nothing is looked up anywhere.
 */
object Smart {
    const val LINK = 1
    const val MAIL = 2
    const val PHONE = 3
    const val PLACE = 4
    const val WHEN = 5
    /** A link to another note, written [[Its title]]: [Found.value] is the title. */
    const val NOTE = 6
    /** A line ending in something to work out ("70f to c"): [Found.value] is the answer ("21.11 °C"). */
    const val ANSWER = 7

    /**
     * [start] to [end] of the words is a [kind]; [value] is what to open (or, for [WHEN], [at] is the time,
     * and [repeat] how it comes round again: one of [Repeat]'s).
     */
    class Found(val start: Int, val end: Int, val kind: Int, val value: String, val at: Long = 0L, val repeat: Int = Repeat.NONE)

    private val noteLink = Regex("""\[\[([^\[\]\n]{1,100})]]""")
    private val mail = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)*\.[A-Za-z]{2,}""")
    private val link = Regex("""(?:https?://|www\.)[^\s<>"]+|\b[a-z0-9][a-z0-9-]*(?:\.[a-z0-9-]+)*\.(?:com|org|net|io|dev|app|co|uk|au|nz|ca|de|fr|nl|edu|gov|me|info|xyz)\b(?:/[^\s<>"]*)?""", RegexOption.IGNORE_CASE)
    private val phone = Regex("""(?<![\w/:.])\+?\(?\d[\d ().-]{6,}\d(?![\w/:])""")
    private val isoDate = Regex("""\d{4}-\d{1,2}-\d{1,2}""")
    private val place = Regex(
        """\b\d{1,5}[A-Za-z]?\s+(?:[A-Z][\w'-]*\s+){1,4}(?:Street|St|Road|Rd|Avenue|Ave|Lane|Ln|Drive|Dr|Boulevard|Blvd|Way|Court|Ct|Place|Pl|Parade|Pde|Crescent|Cres|Terrace|Tce|Highway|Hwy|Close|Square|Sq)\b\.?(?:,\s*[A-Z][\w'-]*(?:\s+[A-Z][\w'-]*){0,2})?""")

    private val dayWords = linkedMapOf(
        "today" to -1, "tonight" to -2, "tomorrow" to -3, "tmrw" to -3,
        "monday" to Calendar.MONDAY, "tuesday" to Calendar.TUESDAY, "wednesday" to Calendar.WEDNESDAY,
        "thursday" to Calendar.THURSDAY, "friday" to Calendar.FRIDAY, "saturday" to Calendar.SATURDAY, "sunday" to Calendar.SUNDAY,
        "mon" to Calendar.MONDAY, "tue" to Calendar.TUESDAY, "tues" to Calendar.TUESDAY, "wed" to Calendar.WEDNESDAY,
        "thu" to Calendar.THURSDAY, "thur" to Calendar.THURSDAY, "thurs" to Calendar.THURSDAY, "fri" to Calendar.FRIDAY,
        "sat" to Calendar.SATURDAY, "sun" to Calendar.SUNDAY,
    )
    private val day = Regex("""\b(?:(?:this|next|on)\s+)?(${dayWords.keys.joinToString("|")})\b""", RegexOption.IGNORE_CASE)
    private val time = Regex("""\b(?:(at|@)\s*)?(?:(\d{1,2})(?::(\d{2}))?\s?([ap])\.?m\.?|(\d{1,2}):(\d{2})|(noon|midday|midnight))(?![\w:])""", RegexOption.IGNORE_CASE)

    /**
     * Everything to act on in [t], in order, none overlapping. [now] decides what "tomorrow" means;
     * [dayFirst] whether "12/3" is the 12th of March (or December the 3rd).
     */
    fun find(t: String, now: Long = System.currentTimeMillis(), dayFirst: Boolean = dayFirstHere()): List<Found> {
        val out = ArrayList<Found>()
        fun free(a: Int, b: Int) = out.none { a < it.end && b > it.start }
        for (m in noteLink.findAll(t)) if (m.groupValues[1].isNotBlank()) out.add(Found(m.range.first, m.range.last + 1, NOTE, m.groupValues[1].trim()))
        addLinks(t, out)
        for (m in place.findAll(t)) if (free(m.range.first, m.range.last + 1)) out.add(Found(m.range.first, m.range.last + 1, PLACE, m.value))
        for (m in phone.findAll(t)) {
            val v = m.value.trimEnd(')', ' ', '.', '-')
            val digits = v.count { it.isDigit() }
            if (digits !in 8..15 || isoDate.matches(v.trim()) || !free(m.range.first, m.range.first + v.length)) continue
            out.add(Found(m.range.first, m.range.first + v.length, PHONE, v.filter { it.isDigit() || it == '+' }))
        }
        out.addAll(times(t, now, dayFirst).filter { w -> free(w.start, w.end) })
        out.sortBy { it.start }
        return out
    }

    /** Emails, then web addresses (an email isn't a web address), into [out]. */
    private fun addLinks(t: String, out: MutableList<Found>) {
        fun free(a: Int, b: Int) = out.none { a < it.end && b > it.start }
        for (m in mail.findAll(t)) if (free(m.range.first, m.range.last + 1)) out.add(Found(m.range.first, m.range.last + 1, MAIL, m.value))
        for (m in link.findAll(t)) {
            var e = m.range.last + 1
            while (e > m.range.first && t[e - 1] in ".,;:!?)'\"") e--
            if (e - m.range.first < 4 || !free(m.range.first, e)) continue
            val v = t.substring(m.range.first, e)
            out.add(Found(m.range.first, e, LINK, if (v.startsWith("http", ignoreCase = true)) v else "https://$v"))
        }
    }

    /**
     * Typing a link to a note: "[[" before the cursor at [at] on the same line, not closed yet. Where the
     * "[[" starts and what's been typed after it, or null.
     */
    fun typingNote(t: CharSequence, at: Int): Pair<Int, String>? {
        if (at < 2 || at > t.length) return null
        var i = at - 1
        while (i >= 1) {
            val c = t[i]
            if (c == '\n' || c == ']') return null
            if (c == '[' && t[i - 1] == '[') {
                val typed = t.subSequence(i + 1, at).toString()
                return if (typed.contains('[') || typed.length > 60) null else (i - 1) to typed
            }
            i--
        }
        return null
    }

    /** Only the web addresses in [t], in order. */
    fun links(t: String): List<Found> {
        if (t.indexOf('.') < 0) return emptyList()
        val out = ArrayList<Found>()
        addLinks(t, out)
        return out.filter { it.kind == LINK }.sortedBy { it.start }
    }

    private val monthWords = linkedMapOf(
        "january" to 0, "february" to 1, "march" to 2, "april" to 3, "may" to 4, "june" to 5, "july" to 6, "august" to 7,
        "september" to 8, "october" to 9, "november" to 10, "december" to 11,
        "jan" to 0, "feb" to 1, "mar" to 2, "apr" to 3, "jun" to 5, "jul" to 6, "aug" to 7, "sept" to 8, "sep" to 8, "oct" to 9, "nov" to 10, "dec" to 11,
    )
    private val months = monthWords.keys.joinToString("|")
    private val dayMonth = Regex("""\b(?:on\s+)?(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?($months)\b\.?""", RegexOption.IGNORE_CASE)
    private val monthDay = Regex("""\b(?:on\s+)?($months)\.?\s+(\d{1,2})(?:st|nd|rd|th)?(?![\w:])""", RegexOption.IGNORE_CASE)
    private val slashDate = Regex("""(?<![\d/.:])(\d{1,2})/(\d{1,2})(?:/(\d{4}|\d{2}))?(?![\d/])""")
    private val slashLead = Regex("""\b(?:on|by|due|until|before|from|till)\s+$""", RegexOption.IGNORE_CASE)
    private val inSome = Regex("""\bin\s+(an?|\d{1,3})\s+(minutes?|mins?|hours?|hrs?|days?|weeks?)\b""", RegexOption.IGNORE_CASE)
    private val nextWeek = Regex("""\bnext\s+week\b""", RegexOption.IGNORE_CASE)
    private val thisEvening = Regex("""\bthis\s+evening\b""", RegexOption.IGNORE_CASE)
    private val every = Regex("""\bevery\s+(day|${dayWords.keys.filter { dayWords[it]!! > 0 }.joinToString("|")})\b""", RegexOption.IGNORE_CASE)

    /** Whether the phone writes a date with the day first (12/3 is the 12th of March), as most of the world does. */
    fun dayFirstHere(): Boolean {
        val here = java.util.Locale.getDefault()
        dayFirst?.let { (l, v) -> if (l == here) return v }
        val p = (java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT, here) as? java.text.SimpleDateFormat)?.toPattern()
        val dd = p?.indexOf('d') ?: -1
        val mm = p?.indexOf('M') ?: -1
        val v = dd < 0 || mm < 0 || dd < mm
        dayFirst = here to v
        return v
    }
    private var dayFirst: Pair<java.util.Locale, Boolean>? = null

    /**
     * Something in the words that names a day (or a moment): [at] gives the moment for a time of day next to
     * it (null: none), or null if it means nothing that way. [clock]: a time next to it goes with it;
     * [after]: only one after it ("every monday 8am"); [evening]: "at 8" means 8 in the evening.
     */
    private class Anchor(val start: Int, val end: Int, val rank: Int, val clock: Boolean = true, val after: Boolean = false,
                         val evening: Boolean = false, val repeat: Int = Repeat.NONE, val at: (Int?) -> Long?)

    /**
     * The times in [t]: a day, a date or a time, or both next to each other ("tomorrow 9am", "9am tomorrow",
     * "friday at 3", "12 March", "March 12 at 5pm", "12/3", "in 2 hours", "in 3 days", "next week",
     * "this evening"), and "every monday 8am" (it comes round each week; only with a time).
     */
    fun times(t: String, now: Long = System.currentTimeMillis(), dayFirst: Boolean = dayFirstHere()): List<Found> {
        val clocks = time.findAll(t).toList()
        val found = ArrayList<Anchor>()
        for (m in every.findAll(t)) {
            val w = m.groupValues[1].lowercase()
            val kind = if (w == "day") -1 else dayWords[w] ?: continue
            found.add(Anchor(m.range.first, m.range.last + 1, 0, after = true, repeat = if (kind == -1) Repeat.DAILY else Repeat.WEEKLY) { hm ->
                hm?.let { resolve(now, kind, it, timed = true, rollOver = true) }
            })
        }
        for (m in inSome.findAll(t)) {
            val n = m.groupValues[1].lowercase().let { if (it.startsWith("a")) 1 else it.toInt() }
            val unit = m.groupValues[2].lowercase()
            if (n <= 0) continue
            if (unit.startsWith("m") || unit.startsWith("h")) {
                val ms = n * (if (unit.startsWith("m")) 60_000L else 3600_000L)
                found.add(Anchor(m.range.first, m.range.last + 1, 1, clock = false) { (now + ms) / 60_000L * 60_000L })
            } else {
                val days = n * (if (unit.startsWith("w")) 7 else 1)
                found.add(Anchor(m.range.first, m.range.last + 1, 1) { hm -> onDay(now, days, hm ?: 9 * 60) })
            }
        }
        for (m in nextWeek.findAll(t)) found.add(Anchor(m.range.first, m.range.last + 1, 1) { hm ->
            // The Monday after this week.
            val c = Calendar.getInstance().apply { timeInMillis = now }
            var ahead = (Calendar.MONDAY - c.get(Calendar.DAY_OF_WEEK) + 7) % 7
            if (ahead == 0) ahead = 7
            onDay(now, ahead, hm ?: 9 * 60)
        })
        for (m in thisEvening.findAll(t)) found.add(Anchor(m.range.first, m.range.last + 1, 1, evening = true) { hm -> onDay(now, 0, hm ?: 19 * 60) })
        for (m in dayMonth.findAll(t)) {
            val day = m.groupValues[1].toInt()
            val month = monthWords[m.groupValues[2].lowercase()] ?: continue
            found.add(Anchor(m.range.first, m.range.last + 1, 2) { hm -> date(now, -1, month, day, hm) })
        }
        for (m in monthDay.findAll(t)) {
            val month = monthWords[m.groupValues[1].lowercase()] ?: continue
            val day = m.groupValues[2].toInt()
            // "may" alone is mostly a word ("you may 2 ..."): only as a date when it's written May.
            if (m.groupValues[1] == "may") continue
            found.add(Anchor(m.range.first, m.range.last + 1, 2) { hm -> date(now, -1, month, day, hm) })
        }
        for (m in slashDate.findAll(t)) {
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toInt()
            val (day, month) = if (dayFirst) a to b else b to a
            val year = m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()?.let { if (it < 100) 2000 + it else it } ?: -1
            // "1/2 cup" is a half, not a date: without a year, a slash date needs "on", "by" or "due" before it, or a time beside it.
            val sure = year > 0 || slashLead.containsMatchIn(t.substring(maxOf(0, m.range.first - 8), m.range.first))
            found.add(Anchor(m.range.first, m.range.last + 1, 2) { hm -> if (hm == null && !sure) null else date(now, year, month - 1, day, hm) })
        }
        for (dm in day.findAll(t)) {
            val word = dm.groupValues[1].lowercase()
            val kind = dayWords[word] ?: continue
            // Short day names, and "today", mean nothing alone ("I sat down", "today was long").
            val alone = !(word.length <= 4 && word != "tmrw" || word == "today")
            found.add(Anchor(dm.range.first, dm.range.last + 1, 3, evening = kind == -2) { hm ->
                if (hm == null && !alone) null else resolve(now, kind, hm ?: if (kind == -2) 20 * 60 else 9 * 60, timed = hm != null)
            })
        }
        // The surest first; nothing overlapping one already taken.
        val taken = ArrayList<Anchor>()
        for (a in found.sortedWith(compareBy<Anchor> { it.rank }.thenBy { it.start }))
            if (taken.none { a.start < it.end && a.end > it.start }) taken.add(a)
        taken.sortBy { it.start }
        val out = ArrayList<Found>()
        val usedClocks = HashSet<MatchResult>()
        for (a in taken) {
            // A time of day with only spaces (or "at") between it and the day goes with it.
            var c: MatchResult? = null
            if (a.clock) {
                val after = clocks.firstOrNull { it !in usedClocks && it.range.first >= a.end && t.substring(a.end, it.range.first).isBlank() }
                val before = if (a.after) null else clocks.firstOrNull { it !in usedClocks && it.range.last < a.start && t.substring(it.range.last + 1, a.start).isBlank() && it.groupValues[1].isEmpty() }
                c = after ?: before
            }
            val at = a.at(c?.let { clock(it, a.evening) }) ?: continue
            if (c != null) usedClocks.add(c)
            val s = minOf(a.start, c?.range?.first ?: Int.MAX_VALUE)
            val e = maxOf(a.end, (c?.range?.last ?: -1) + 1)
            out.add(Found(s, e, WHEN, t.substring(s, e), at, a.repeat))
        }
        // A time on its own: today, or tomorrow if it's already gone (only "at 5:30" or with am or pm).
        for (c in clocks) {
            if (c in usedClocks) continue
            if (c.groupValues[1].isEmpty() && c.groupValues[4].isEmpty() && c.groupValues[7].isEmpty()) continue
            if (out.any { c.range.first < it.end && c.range.last + 1 > it.start }) continue
            val hm = clock(c, evening = false)
            out.add(Found(c.range.first, c.range.last + 1, WHEN, c.value, resolve(now, -1, hm, timed = true, rollOver = true)))
        }
        out.sortBy { it.start }
        return out
    }

    /** [days] after [now]'s day, at [hm] minutes after midnight. */
    private fun onDay(now: Long, days: Int, hm: Int): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = now
        c.add(Calendar.DAY_OF_YEAR, days)
        c.set(Calendar.HOUR_OF_DAY, hm / 60)
        c.set(Calendar.MINUTE, hm % 60)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    /**
     * [day] of [month] (0 is January) at [hm] (9:00 if none), in [year], or with none, this year, or next
     * year once the day has gone. Null if there's no such day.
     */
    private fun date(now: Long, year: Int, month: Int, day: Int, hm: Int?): Long? {
        if (month !in 0..11 || day < 1) return null
        val c = Calendar.getInstance()
        c.timeInMillis = now
        val today = Calendar.getInstance().apply { timeInMillis = now }
        if (year > 0) c.set(Calendar.YEAR, year)
        c.set(Calendar.DAY_OF_MONTH, 1)
        c.set(Calendar.MONTH, month)
        if (day > c.getActualMaximum(Calendar.DAY_OF_MONTH)) return null
        c.set(Calendar.DAY_OF_MONTH, day)
        val m = hm ?: 9 * 60
        c.set(Calendar.HOUR_OF_DAY, m / 60)
        c.set(Calendar.MINUTE, m % 60)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        val gone = c.get(Calendar.YEAR) < today.get(Calendar.YEAR) ||
            (c.get(Calendar.YEAR) == today.get(Calendar.YEAR) && c.get(Calendar.DAY_OF_YEAR) < today.get(Calendar.DAY_OF_YEAR))
        if (year <= 0 && gone) c.add(Calendar.YEAR, 1)
        return c.timeInMillis
    }

    /** Minutes after midnight for a time match. */
    private fun clock(m: MatchResult, evening: Boolean): Int {
        val g = m.groupValues
        if (g[7].isNotEmpty()) return if (g[7].lowercase() == "midnight") 0 else 12 * 60
        var h: Int
        val min: Int
        if (g[2].isNotEmpty()) {
            h = g[2].toInt() % 12
            min = g[3].toIntOrNull() ?: 0
            if (g[4].lowercase() == "p") h += 12
        } else {
            h = g[5].toInt()
            min = g[6].toInt()
            if (evening && h < 12) h += 12
        }
        return h.coerceIn(0, 23) * 60 + min.coerceIn(0, 59)
    }

    /** The moment: [kind] -1 today, -2 tonight, -3 tomorrow, or a Calendar weekday; [hm] minutes after midnight. */
    private fun resolve(now: Long, kind: Int, hm: Int, timed: Boolean, rollOver: Boolean = false): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = now
        val today = c.get(Calendar.DAY_OF_WEEK)
        c.set(Calendar.HOUR_OF_DAY, hm / 60)
        c.set(Calendar.MINUTE, hm % 60)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        when (kind) {
            -1, -2 -> if (rollOver && c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, 1)
            -3 -> c.add(Calendar.DAY_OF_YEAR, 1)
            else -> {
                var ahead = (kind - today + 7) % 7
                if (ahead == 0 && (!timed || c.timeInMillis <= now)) ahead = 7
                c.add(Calendar.DAY_OF_YEAR, ahead)
            }
        }
        return c.timeInMillis
    }
}
