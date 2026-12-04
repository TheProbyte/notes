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

    /** [start] to [end] of the words is a [kind]; [value] is what to open (or, for [WHEN], [at] is the time). */
    class Found(val start: Int, val end: Int, val kind: Int, val value: String, val at: Long = 0L)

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

    /** Everything to act on in [t], in order, none overlapping. [now] decides what "tomorrow" means. */
    fun find(t: String, now: Long = System.currentTimeMillis()): List<Found> {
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
        out.addAll(times(t, now).filter { w -> free(w.start, w.end) })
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

    /** The times in [t]: a day, a time, or both next to each other ("tomorrow 9am", "9am tomorrow", "friday at 3"). */
    fun times(t: String, now: Long = System.currentTimeMillis()): List<Found> {
        val days = day.findAll(t).toList()
        val clocks = time.findAll(t).toList()
        val out = ArrayList<Found>()
        val usedClocks = HashSet<MatchResult>()
        for (dm in days) {
            val word = dm.groupValues[1].lowercase()
            val kind = dayWords[word] ?: continue
            // A day and a time with only spaces (or "at") between them go together.
            val after = clocks.firstOrNull { it.range.first >= dm.range.last + 1 && t.substring(dm.range.last + 1, it.range.first).isBlank() }
            val before = clocks.firstOrNull { it.range.last < dm.range.first && t.substring(it.range.last + 1, dm.range.first).isBlank() && it.groupValues[1].isEmpty() }
            val c = after ?: before
            // Short day names, and "today", mean nothing alone ("I sat down", "today was long").
            if (c == null && (word.length <= 4 && word != "tmrw" || word == "today")) continue
            if (c != null) usedClocks.add(c)
            val hm = c?.let { clock(it, evening = kind == -2) } ?: if (kind == -2) 20 * 60 else 9 * 60
            val a = minOf(dm.range.first, c?.range?.first ?: Int.MAX_VALUE)
            val b = maxOf(dm.range.last + 1, (c?.range?.last ?: -1) + 1)
            out.add(Found(a, b, WHEN, t.substring(a, b), resolve(now, kind, hm, timed = c != null)))
        }
        // A time on its own: today, or tomorrow if it's already gone (only "at 5:30" or with am or pm).
        for (c in clocks) {
            if (c in usedClocks) continue
            if (c.groupValues[1].isEmpty() && c.groupValues[4].isEmpty() && c.groupValues[7].isEmpty()) continue
            if (out.any { c.range.first < it.end && c.range.last + 1 > it.start }) continue
            val hm = clock(c, evening = false)
            out.add(Found(c.range.first, c.range.last + 1, WHEN, c.value, resolve(now, -1, hm, timed = true, rollOver = true)))
        }
        return out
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
