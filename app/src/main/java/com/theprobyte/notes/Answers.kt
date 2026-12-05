package com.theprobyte.notes

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Answers in search, as Bloom's app drawer gives them, all worked out on the phone: sums ("18% tip on 54.30",
 * "12 squared", "25 is what percent of 200"), conversions ("100 f to c", "5 mi"), timers ("timer 10 min"),
 * dates ("days until christmas", "90 days from now", "what day is 25 dec"), the time somewhere else
 * ("time in tokyo") and chance ("flip a coin", "roll a d20", "pick a number 1 to 50").
 */
object Answers {
    /** [WEB] isn't worked out here: search offers it when nothing else answers and no note matches. */
    enum class Kind { MATH, CONVERT, TIMER, DATE, CLOCK, CHANCE, WEB }

    /** [label] says what it is, [text] is the answer, [copy] what a tap copies; a timer has its [seconds]. */
    class Answer(val kind: Kind, val label: String, val text: String, val copy: String, val seconds: Int = 0)

    /** The answer for what's typed in search, or null when it's just words to find. */
    fun find(q: String, now: Long = System.currentTimeMillis(), h24: Boolean = false, random: java.util.Random = java.util.Random()): Answer? {
        val t = q.trim()
        if (t.length < 2) return null
        timerSeconds(t)?.let { return Answer(Kind.TIMER, "Timer · tap to start", describeSeconds(it), describeSeconds(it), it) }
        convert(t)?.let { return Answer(Kind.CONVERT, "Convert · tap to copy", it, it.substringAfter("= ")) }
        date(t, now)?.let { return it }
        clock(t, now, h24)?.let { return it }
        chance(t, random)?.let { return it }
        Maths.answer(t)?.let { return Answer(Kind.MATH, "Math · tap to copy", it.first, it.second) }
        return null
    }

    /**
     * The answer for what a line of a note ends with: "Oven 180c to f" → "356 °F", "25% of 80" → "20",
     * "12 squared" → "144", "days until christmas" → "22 days". [loose] is for an "=" just typed after it, where
     * a lone unit ("5 mi =") and plain sums count too; otherwise only what's plainly asked, so words stay words.
     */
    fun inLine(line: String, now: Long = System.currentTimeMillis(), loose: Boolean = false): String? {
        val t = line.trimEnd()
        if (t.isEmpty() || t.length > 160) return null
        // Already worked out ("70f to c = 21.11 °C").
        if (!loose && '=' in t) return null
        for (i in t.indices) {
            if (i > 0 && (t[i - 1].isLetterOrDigit() || t[i - 1] in ".%/,")) continue
            if (t[i].isWhitespace()) continue
            tail(t.substring(i), now, loose)?.let { return it }
        }
        return null
    }

    private fun tail(q: String, now: Long, loose: Boolean): String? {
        if (q.none { it.isDigit() } && !q.lowercase(Locale.ROOT).let { it.startsWith("days") || it.startsWith("weeks") || it.startsWith("how many") || it.startsWith("what day") }) return null
        convert(q)?.let { c ->
            if (loose || Regex("\\s(?:to|in|into|as)\\s").containsMatchIn(q.lowercase(Locale.ROOT))) return c.substringAfter("= ")
        }
        if (loose || q.any { it.isLetter() || it in "%*×÷+^√" }) Maths.answer(q)?.let { (text, copy) ->
            return when {
                text.startsWith("= ") -> text.removePrefix("= ")
                " = " in text -> text.substringAfter(" = ")
                text.startsWith("Tip ") -> text.replace(" · ", ", ").replaceFirstChar { it.lowercase(Locale.ROOT) }
                " is " in text && "% of" in text -> "$copy%"
                " is " in text -> text.substringAfter(" is ")
                else -> copy
            }
        }
        date(q, now)?.let { a ->
            return if (a.copy.all { it.isDigit() }) count(a.copy.toInt(), "day") else a.copy
        }
        return null
    }

    // ---- Timers ----

    /** "timer 10", "10 min timer", "timer 1h30m", "timer 90s" → seconds, or null. */
    fun timerSeconds(q: String): Int? {
        val t = q.trim().lowercase(Locale.ROOT)
        val body = Regex("^(?:set\\s+)?(?:an?\\s+)?timer\\s+(?:for\\s+)?(.+)$").find(t)?.groupValues?.get(1)
            ?: Regex("^(.+?)\\s+timer$").find(t)?.groupValues?.get(1)
            ?: return null
        var secs = 0.0
        var any = false
        val rest = Regex("(\\d+(?:\\.\\d+)?)\\s*(hours|hour|hrs|hr|h|minutes|minute|mins|min|m|seconds|second|secs|sec|s)?").replace(body) { m ->
            any = true
            val v = m.groupValues[1].toDouble()
            secs += v * when (m.groupValues[2]) {
                "hours", "hour", "hrs", "hr", "h" -> 3600
                "seconds", "second", "secs", "sec", "s" -> 1
                else -> 60
            }
            ""
        }
        if (!any || rest.replace("and", "").isNotBlank()) return null
        val s = secs.toInt()
        return if (s in 1..86400) s else null
    }

    fun describeSeconds(s: Int): String {
        val parts = ArrayList<String>()
        if (s / 3600 > 0) parts.add("${s / 3600} hr")
        if (s % 3600 / 60 > 0) parts.add("${s % 3600 / 60} min")
        if (s % 60 > 0) parts.add("${s % 60} sec")
        return parts.joinToString(" ")
    }

    // ---- Conversions ----

    private class Measure(val dim: String, val factor: Double, val offset: Double = 0.0, val show: String)

    private val units: Map<String, Measure> = HashMap<String, Measure>().apply {
        fun add(names: String, u: Measure) = names.split(',').forEach { put(it.trim(), u) }
        add("m,meter,meters,metre,metres", Measure("len", 1.0, show = "m"))
        add("km,kilometer,kilometers,kilometre,kilometres", Measure("len", 1000.0, show = "km"))
        add("cm,centimeter,centimeters,centimetre,centimetres", Measure("len", 0.01, show = "cm"))
        add("mm,millimeter,millimeters,millimetre,millimetres", Measure("len", 0.001, show = "mm"))
        add("mi,mile,miles", Measure("len", 1609.344, show = "mi"))
        add("ft,foot,feet,'", Measure("len", 0.3048, show = "ft"))
        add("in,inch,inches,\"", Measure("len", 0.0254, show = "in"))
        add("yd,yard,yards", Measure("len", 0.9144, show = "yd"))
        add("g,gram,grams", Measure("mass", 1.0, show = "g"))
        add("kg,kilo,kilos,kilogram,kilograms", Measure("mass", 1000.0, show = "kg"))
        add("mg,milligram,milligrams", Measure("mass", 0.001, show = "mg"))
        add("lb,lbs,pound,pounds", Measure("mass", 453.59237, show = "lb"))
        add("oz,ounce,ounces", Measure("mass", 28.349523, show = "oz"))
        add("st,stone", Measure("mass", 6350.29318, show = "st"))
        add("ml,milliliter,milliliters,millilitre,millilitres", Measure("vol", 1.0, show = "ml"))
        add("l,liter,liters,litre,litres", Measure("vol", 1000.0, show = "L"))
        add("cup,cups", Measure("vol", 236.588, show = "cups"))
        add("tbsp,tablespoon,tablespoons", Measure("vol", 14.7868, show = "tbsp"))
        add("tsp,teaspoon,teaspoons", Measure("vol", 4.92892, show = "tsp"))
        add("floz,fl oz,fluid ounce,fluid ounces", Measure("vol", 29.5735, show = "fl oz"))
        add("gal,gallon,gallons", Measure("vol", 3785.41, show = "gal"))
        add("qt,quart,quarts", Measure("vol", 946.353, show = "qt"))
        add("pt,pint,pints", Measure("vol", 473.176, show = "pt"))
        add("c,°c,celsius,centigrade", Measure("temp", 1.0, 0.0, show = "°C"))
        add("f,°f,fahrenheit", Measure("temp", 5.0 / 9.0, -32.0, show = "°F"))
        add("k,kelvin", Measure("temp", 1.0, -273.15, show = "K"))
        add("mph", Measure("speed", 0.44704, show = "mph"))
        add("kph,km/h,kmh", Measure("speed", 0.2777778, show = "km/h"))
        add("m/s", Measure("speed", 1.0, show = "m/s"))
        add("knot,knots,kn", Measure("speed", 0.514444, show = "knots"))
        add("sec,secs,second,seconds", Measure("time", 1.0, show = "sec"))
        add("min,mins,minute,minutes", Measure("time", 60.0, show = "min"))
        add("h,hr,hrs,hour,hours", Measure("time", 3600.0, show = "hr"))
        add("day,days", Measure("time", 86400.0, show = "days"))
        add("week,weeks,wk", Measure("time", 604800.0, show = "weeks"))
        add("year,years,yr", Measure("time", 31557600.0, show = "years"))
        add("kb", Measure("data", 1e3, show = "KB"))
        add("mb", Measure("data", 1e6, show = "MB"))
        add("gb", Measure("data", 1e9, show = "GB"))
        add("tb", Measure("data", 1e12, show = "TB"))
        add("m2,sq m,sqm,square meter,square meters,square metre,square metres", Measure("area", 1.0, show = "m²"))
        add("sqft,sq ft,square foot,square feet,ft2", Measure("area", 0.09290304, show = "sq ft"))
        add("acre,acres", Measure("area", 4046.8564, show = "acres"))
        add("ha,hectare,hectares", Measure("area", 10000.0, show = "ha"))
        add("km2,sq km,square kilometer,square kilometers,square kilometre,square kilometres", Measure("area", 1e6, show = "km²"))
        add("kcal,cal,calorie,calories", Measure("energy", 4184.0, show = "kcal"))
        add("kj,kilojoule,kilojoules", Measure("energy", 1000.0, show = "kJ"))
        add("mpg", Measure("fuel", 1.0, show = "mpg"))
        add("l/100km", Measure("fuel", 1.0, show = "L/100km"))
    }

    /** What a lone unit converts to when you don't say ("5 mi" → km). */
    private val defaults = mapOf(
        "mi" to "km", "km" to "mi", "ft" to "m", "m" to "ft", "in" to "cm", "cm" to "in", "yd" to "m",
        "lb" to "kg", "kg" to "lb", "oz" to "g", "g" to "oz", "st" to "kg",
        "cups" to "ml", "ml" to "cups", "L" to "gal", "gal" to "L", "fl oz" to "ml", "tbsp" to "ml", "tsp" to "ml", "qt" to "L", "pt" to "ml",
        "°F" to "°C", "°C" to "°F", "mph" to "km/h", "km/h" to "mph", "knots" to "km/h",
        "sq ft" to "m²", "m²" to "sq ft", "acres" to "ha", "ha" to "acres", "kcal" to "kJ", "kJ" to "kcal",
        "mpg" to "L/100km", "L/100km" to "mpg",
    )

    /** "5 mi in km", "100 f to c", "3 cups" → "5 mi = 8.05 km" and so on, or null. */
    fun convert(q: String): String? {
        val t = q.trim().lowercase(Locale.ROOT).replace(Regex("(?<=\\d),(?=\\d{3}\\b)"), "")
        val two = Regex("^(-?\\d+(?:\\.\\d+)?)\\s*(.+?)\\s+(?:to|in|into|as|=)\\s+(.+)$").find(t)
        val (num, fromName, toName) = if (two != null) {
            Triple(two.groupValues[1], two.groupValues[2].trim(), two.groupValues[3].trim())
        } else {
            val one = Regex("^(-?\\d+(?:\\.\\d+)?)\\s*([a-z°/\"'0-9 ]+)$").find(t) ?: return null
            val name = one.groupValues[2].trim()
            // A lone "m", "in", "st" or "l" is too often a word or a size, not a unit to convert ("5 m" can stay 5 m).
            if (name in setOf("k", "m", "in", "st", "l", "kn", "cal")) return null
            val from = units[name] ?: return null
            val to = defaults[from.show] ?: return null
            Triple(one.groupValues[1], name, units.entries.first { it.value.show == to }.key)
        }
        val from = units[fromName] ?: return null
        val to = units[toName] ?: return null
        if (from.dim != to.dim || from === to) return null
        val v = num.toDoubleOrNull() ?: return null
        val out = if (from.dim == "fuel") {
            // Miles per gallon and litres per 100 km turn each other upside down.
            if (v == 0.0) return null
            235.214583 / v
        } else (v + from.offset) * from.factor / to.factor - to.offset
        return "${fmt(v)} ${from.show} = ${fmt(out)} ${to.show}"
    }

    private fun fmt(v: Double): String {
        val a = abs(v)
        val s = when {
            a >= 1000 -> String.format(Locale.US, "%,.0f", v)
            a >= 100 -> String.format(Locale.US, "%.1f", v)
            a >= 1 -> String.format(Locale.US, "%.2f", v)
            a == 0.0 -> "0"
            else -> String.format(Locale.US, "%.3f", v)
        }
        return if (s.contains('.')) s.trimEnd('0').trimEnd('.') else s
    }

    // ---- Dates ----

    private val months = linkedMapOf(
        "january" to 0, "february" to 1, "march" to 2, "april" to 3, "may" to 4, "june" to 5, "july" to 6,
        "august" to 7, "september" to 8, "october" to 9, "november" to 10, "december" to 11,
        "jan" to 0, "feb" to 1, "mar" to 2, "apr" to 3, "jun" to 5, "jul" to 6, "aug" to 7, "sep" to 8, "sept" to 8,
        "oct" to 9, "nov" to 10, "dec" to 11,
    )
    private val monthsAlt = months.keys.joinToString("|")
    private val holidays = mapOf(
        "christmas" to (11 to 25), "xmas" to (11 to 25), "christmas day" to (11 to 25), "christmas eve" to (11 to 24),
        "boxing day" to (11 to 26), "new year" to (0 to 1), "new years" to (0 to 1), "new year's" to (0 to 1),
        "new years day" to (0 to 1), "new year's day" to (0 to 1), "new years eve" to (11 to 31), "new year's eve" to (11 to 31),
        "halloween" to (9 to 31), "valentines" to (1 to 14), "valentine's" to (1 to 14), "valentines day" to (1 to 14),
        "valentine's day" to (1 to 14),
    )
    private val weekdays = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")

    /** [ms]'s day, at noon (so a clock change never moves a count of days). */
    private fun dayOf(ms: Long): Calendar = Calendar.getInstance().apply {
        timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }

    private fun daysBetween(a: Calendar, b: Calendar): Int = Math.round((b.timeInMillis - a.timeInMillis) / 86_400_000.0).toInt()

    /**
     * A day written as words: "christmas", "25 dec", "dec 25 2027", "2027-03-01", "25/12", "friday", "tomorrow".
     * Without a year it's the next one coming ([past]: the last one gone).
     */
    fun parseDay(s: String, now: Long, past: Boolean = false): Calendar? {
        val t = s.trim().lowercase(Locale.ROOT).removePrefix("the ").trimEnd('?', '.').trim()
        val today = dayOf(now)
        fun on(year: Int?, month: Int, day: Int): Calendar? {
            val c = dayOf(now)
            c.set(Calendar.DAY_OF_MONTH, 1)
            if (year != null) c.set(Calendar.YEAR, year)
            c.set(Calendar.MONTH, month)
            if (day < 1 || day > c.getActualMaximum(Calendar.DAY_OF_MONTH)) return null
            c.set(Calendar.DAY_OF_MONTH, day)
            if (year == null) {
                if (!past && c.before(today)) c.add(Calendar.YEAR, 1)
                if (past && c.after(today)) c.add(Calendar.YEAR, -1)
            }
            return c
        }
        when (t) {
            "today" -> return today
            "tomorrow" -> return today.apply { add(Calendar.DAY_OF_YEAR, 1) }
            "yesterday" -> return today.apply { add(Calendar.DAY_OF_YEAR, -1) }
        }
        holidays[t]?.let { (m, d) -> return on(null, m, d) }
        val wd = weekdays.indexOfFirst { it == t || it.take(3) == t || t == "next $it" || t == "this $it" || t == "last $it" }
        if (wd >= 0) {
            val c = dayOf(now)
            val back = past || t.startsWith("last ")
            do c.add(Calendar.DAY_OF_YEAR, if (back) -1 else 1) while (c.get(Calendar.DAY_OF_WEEK) != wd + 1)
            return c
        }
        Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").find(t)?.let { m -> return on(m.groupValues[1].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[3].toInt()) }
        Regex("^(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?($monthsAlt)\\.?(?:,?\\s+(\\d{4}))?$").find(t)?.let { m ->
            return on(m.groupValues[3].toIntOrNull(), months.getValue(m.groupValues[2]), m.groupValues[1].toInt())
        }
        Regex("^($monthsAlt)\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:,?\\s+(\\d{4}))?$").find(t)?.let { m ->
            return on(m.groupValues[3].toIntOrNull(), months.getValue(m.groupValues[1]), m.groupValues[2].toInt())
        }
        Regex("^(\\d{1,2})/(\\d{1,2})(?:/(\\d{2,4}))?$").find(t)?.let { m ->
            val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
            val (day, month) = if (Smart.dayFirstHere()) a to b else b to a
            val y = m.groupValues[3].toIntOrNull()?.let { if (it < 100) 2000 + it else it }
            return on(y, month - 1, day)
        }
        return null
    }

    private fun dayName(c: Calendar, now: Long): String {
        val year = c.get(Calendar.YEAR) != dayOf(now).get(Calendar.YEAR)
        val f = java.text.SimpleDateFormat(if (year) "EEE d MMM yyyy" else "EEE d MMM", Locale.getDefault())
        return f.format(c.time)
    }

    private fun count(n: Int, one: String) = "$n ${if (n == 1) one else one + "s"}"

    /** "days until christmas", "how long until 25 dec", "days since 1 jan", "90 days from now", "in 3 weeks", "what day is 25 dec". */
    fun date(q: String, now: Long): Answer? {
        val t = q.trim().lowercase(Locale.ROOT).trimEnd('?').trim()
        val today = dayOf(now)
        // Counting to or from a day.
        Regex("^(?:how many\\s+)?(days|weeks|sleeps|how long)\\s+(until|till|til|to|before|since|from)\\s+(.+)$").find(t)
            ?.takeIf { !(it.groupValues[2] == "from" && it.groupValues[3].startsWith("now")) }?.let { m ->
                val since = m.groupValues[2] == "since"
                val day = parseDay(m.groupValues[3], now, past = since) ?: return null
                val n = abs(daysBetween(today, day))
                val what = m.groupValues[3].trim().replaceFirstChar { it.titlecase(Locale.getDefault()) }
                val weeks = if (m.groupValues[1] == "weeks" || n >= 28) " (${count(n / 7, "week")}${if (n % 7 > 0) " ${count(n % 7, "day")}" else ""})" else ""
                val text = when {
                    n == 0 -> "$what is today"
                    since -> "${count(n, "day")} since $what$weeks"
                    else -> "${count(n, "day")} until $what$weeks · ${dayName(day, now)}"
                }
                return Answer(Kind.DATE, "Date · tap to copy", text, n.toString())
            }
        // A day some way off: "90 days from now", "3 weeks ago", "in 10 days".
        (Regex("^(\\d{1,5})\\s+(days?|weeks?|months?|years?)\\s+(from now|from today|later|ago|before today|after today)$").find(t)
            ?: Regex("^in\\s+(\\d{1,5})\\s+(days?|weeks?|months?|years?)$").find(t))?.let { m ->
            val n = m.groupValues[1].toInt()
            val back = m.groupValues.getOrNull(3)?.let { it == "ago" || it == "before today" } ?: false
            val c = dayOf(now)
            val unit = m.groupValues[2].trimEnd('s')
            val field = when (unit) { "week" -> Calendar.WEEK_OF_YEAR; "month" -> Calendar.MONTH; "year" -> Calendar.YEAR; else -> Calendar.DAY_OF_YEAR }
            c.add(field, if (back) -n else n)
            val text = "${count(n, unit)} ${if (back) "ago" else "from now"}: ${dayName(c, now)}"
            return Answer(Kind.DATE, "Date · tap to copy", text, dayName(c, now))
        }
        // "what day is 25 dec", "25 dec 2027 is what day".
        (Regex("^what day (?:is|was|will be|will)\\s+(.+?)(?:\\s+be)?$").find(t) ?: Regex("^(.+?)\\s+is what day$").find(t))?.let { m ->
            val day = parseDay(m.groupValues[1], now) ?: return null
            val text = "${m.groupValues[1].trim().replaceFirstChar { it.titlecase(Locale.getDefault()) }} is a ${
                java.text.SimpleDateFormat("EEEE", Locale.getDefault()).format(day.time)} · ${dayName(day, now)}"
            return Answer(Kind.DATE, "Date · tap to copy", text, dayName(day, now))
        }
        return null
    }

    // ---- The time somewhere else ----

    private val places = mapOf(
        "nyc" to "America/New_York", "new york" to "America/New_York", "la" to "America/Los_Angeles",
        "san francisco" to "America/Los_Angeles", "sf" to "America/Los_Angeles", "seattle" to "America/Los_Angeles",
        "california" to "America/Los_Angeles", "texas" to "America/Chicago", "dallas" to "America/Chicago", "houston" to "America/Chicago",
        "miami" to "America/New_York", "boston" to "America/New_York", "washington" to "America/New_York", "toronto" to "America/Toronto",
        "vancouver" to "America/Vancouver", "uk" to "Europe/London", "england" to "Europe/London", "scotland" to "Europe/London",
        "ireland" to "Europe/Dublin", "france" to "Europe/Paris", "germany" to "Europe/Berlin", "spain" to "Europe/Madrid",
        "italy" to "Europe/Rome", "netherlands" to "Europe/Amsterdam", "greece" to "Europe/Athens", "india" to "Asia/Kolkata",
        "delhi" to "Asia/Kolkata", "new delhi" to "Asia/Kolkata", "mumbai" to "Asia/Kolkata", "bangalore" to "Asia/Kolkata",
        "china" to "Asia/Shanghai", "beijing" to "Asia/Shanghai", "japan" to "Asia/Tokyo", "korea" to "Asia/Seoul",
        "thailand" to "Asia/Bangkok", "bali" to "Asia/Makassar", "vietnam" to "Asia/Ho_Chi_Minh", "uae" to "Asia/Dubai",
        "nz" to "Pacific/Auckland", "new zealand" to "Pacific/Auckland", "wellington" to "Pacific/Auckland",
        "canberra" to "Australia/Sydney", "queensland" to "Australia/Brisbane", "gold coast" to "Australia/Brisbane",
        "hawaii" to "Pacific/Honolulu", "mexico" to "America/Mexico_City", "brazil" to "America/Sao_Paulo",
        "utc" to "UTC", "gmt" to "GMT",
    )

    /** The time zone a place's name means ("tokyo", "new york", "uk"), or null. */
    fun zoneFor(name: String): TimeZone? {
        val n = name.trim().lowercase(Locale.ROOT).removePrefix("the ")
        if (n.length < 2) return null
        places[n]?.let { return TimeZone.getTimeZone(it) }
        val id = TimeZone.getAvailableIDs().firstOrNull { id ->
            id.contains('/') && !id.startsWith("Etc/") && !id.startsWith("SystemV/") &&
                id.substringAfterLast('/').replace('_', ' ').lowercase(Locale.ROOT) == n
        } ?: return null
        return TimeZone.getTimeZone(id)
    }

    /** "time in tokyo", "what time is it in london", "tokyo time". */
    fun clock(q: String, now: Long, h24: Boolean): Answer? {
        val t = q.trim().lowercase(Locale.ROOT).trimEnd('?').trim()
        val m = Regex("^(?:what(?:'s| is)?\\s+)?(?:the\\s+)?time\\s+(?:is it\\s+)?in\\s+(.+)$").find(t)
            ?: Regex("^(.+?)\\s+time$").find(t) ?: return null
        val place = m.groupValues[1]
        val zone = zoneFor(place) ?: return null
        val f = java.text.SimpleDateFormat(if (h24) "HH:mm" else "h:mm a", Locale.getDefault()).apply { timeZone = zone }
        val day = java.text.SimpleDateFormat("EEE", Locale.getDefault()).apply { timeZone = zone }
        val here = TimeZone.getDefault()
        val diffMin = (zone.getOffset(now) - here.getOffset(now)) / 60_000
        val diff = when {
            diffMin == 0 -> "same as here"
            else -> {
                val h = abs(diffMin) / 60
                val mm = abs(diffMin) % 60
                (if (diffMin > 0) "+" else "−") + h + (if (mm > 0) ":" + mm.toString().padStart(2, '0') else "") + " hr"
            }
        }
        val name = place.trim().split(' ').joinToString(" ") { w -> if (w.length <= 3 && w in places) w.uppercase(Locale.ROOT) else w.replaceFirstChar { it.titlecase(Locale.getDefault()) } }
        val time = f.format(java.util.Date(now)).lowercase(Locale.getDefault())
        return Answer(Kind.CLOCK, "Time · tap to copy", "$time in $name · ${day.format(java.util.Date(now))} ($diff)", time)
    }

    // ---- Chance ----

    /** "flip a coin", "heads or tails", "roll a dice", "roll d20", "pick a number 1 to 50". Tapping does it again. */
    fun chance(q: String, random: java.util.Random): Answer? {
        val t = q.trim().lowercase(Locale.ROOT).trimEnd('?').trim()
        if (t in setOf("flip a coin", "coin flip", "flip coin", "toss a coin", "coin toss", "heads or tails")) {
            val side = if (random.nextBoolean()) "Heads" else "Tails"
            return Answer(Kind.CHANCE, "Coin · tap to flip again", side, side)
        }
        Regex("^roll (?:a |an |the )?(?:(\\d{1,2}) )?(?:dice|die|d(\\d{1,3}))$").find(t)?.let { m ->
            val n = m.groupValues[1].toIntOrNull()?.coerceIn(1, 10) ?: 1
            val sides = m.groupValues[2].toIntOrNull()?.coerceIn(2, 1000) ?: 6
            val rolls = List(n) { 1 + random.nextInt(sides) }
            val text = if (n == 1) "${rolls[0]}" else "${rolls.joinToString(" + ")} = ${rolls.sum()}"
            return Answer(Kind.CHANCE, "${if (sides == 6) "Dice" else "d$sides"} · tap to roll again", text, rolls.sum().toString())
        }
        Regex("^(?:pick|choose|random)(?: a)?(?: random)? number (?:from |between )?(-?\\d{1,9})\\s*(?:to|-|and)\\s*(-?\\d{1,9})$").find(t)?.let { m ->
            val a = m.groupValues[1].toLong(); val b = m.groupValues[2].toLong()
            val lo = minOf(a, b); val hi = maxOf(a, b)
            val v = lo + (random.nextDouble() * (hi - lo + 1)).toLong().coerceAtMost(hi - lo)
            return Answer(Kind.CHANCE, "Between $lo and $hi · tap for another", v.toString(), v.toString())
        }
        return null
    }

    // ---- Sums (Bloom's calculator) ----

    /**
     * Plain math (+ − × ÷ ^ √, brackets, 17,000, 17k) and everyday phrasing: "25 percent of 17000",
     * "17000 + 15%", "20% off 80", "18% tip on 54.30", "25 is what percent of 200",
     * "percent change from 50 to 75", "12 squared", "square root of 81", "what's 40 divided by 3".
     */
    object Maths {
        private const val N = "(-?(?:\\d+(?:\\.\\d+)?|\\.\\d+))"
        private const val PCT = "(?:%|percent|percentage)"

        /** What search shows, and the bare number a tap copies; null when it isn't math. */
        fun answer(input: String): Pair<String, String>? {
            val q = tidy(input) ?: return null
            fun m(p: String) = Regex(p).find(q)
            fun d(r: MatchResult, k: Int) = r.groupValues[k].toDouble()

            (m("^$N is what ?$PCT of $N$") ?: m("^what ?$PCT (?:is )?$N (?:of|out of) $N$")
                ?: m("^$N ?(?:of|out of|/) ?$N (?:as an?|as|in) $PCT$"))?.let { r ->
                val a = d(r, 1); val b = d(r, 2)
                if (b == 0.0) return null
                val p = a / b * 100
                return "${pretty(a)} is ${pretty(p)}% of ${pretty(b)}" to format(p)
            }
            m("^what ?$PCT of $N is $N$")?.let { r ->
                val b = d(r, 1); val a = d(r, 2)
                if (b == 0.0) return null
                val p = a / b * 100
                return "${pretty(a)} is ${pretty(p)}% of ${pretty(b)}" to format(p)
            }
            (m("^$PCT (?:change|increase|decrease|difference) (?:from )?$N to $N$") ?: m("^(?:from )?$N to $N (?:in )?$PCT(?: change)?$"))?.let { r ->
                val a = d(r, 1); val b = d(r, 2)
                if (a == 0.0) return null
                val p = (b - a) / a * 100
                val sign = if (p > 0) "+" else if (p < 0) "−" else ""
                return "${pretty(a)} → ${pretty(b)} is $sign${pretty(abs(p))}%" to format(p)
            }
            (m("^$N ?$PCT tip (?:on |for |of )?$N$") ?: m("^tip (?:of )?$N ?$PCT (?:on |for |of )?$N$"))?.let { r ->
                val rate = d(r, 1); val bill = d(r, 2)
                val tip = bill * rate / 100
                return "Tip ${money(tip)} · total ${money(bill + tip)}" to String.format(Locale.US, "%.2f", tip)
            }
            m("^$N ?$PCT off (?:of )?$N$")?.let { r ->
                val rate = d(r, 1); val price = d(r, 2)
                val left = price * (1 - rate / 100)
                return "${pretty(rate)}% off ${pretty(price)} = ${pretty(left)} (saves ${pretty(price - left)})" to format(left)
            }
            m("^$N ?$PCT of $N$")?.let { r ->
                val a = d(r, 1); val b = d(r, 2)
                val v = a / 100 * b
                return "${pretty(a)}% of ${pretty(b)} = ${pretty(v)}" to format(v)
            }
            val v = eval(q) ?: return null
            return "= ${pretty(v)}" to format(v)
        }

        /** Lower case, no "what is …?", no thousands commas or currency signs, 17k → 17000. */
        private fun tidy(input: String): String? {
            var s = input.lowercase(Locale.US).trim()
            for (p in listOf("what is ", "what's ", "whats ", "how much is ", "calculate ", "calc ", "solve ", "=")) {
                if (s.startsWith(p)) s = s.removePrefix(p).trim()
            }
            s = s.trimEnd('?', '=', ' ')
            s = s.replace(Regex("[$€£¥]"), "")
            s = s.replace(Regex("(?<=\\d),(?=\\d{3}\\b)"), "")
            s = s.replace(Regex("(\\d+(?:\\.\\d+)?)k\\b")) { format(it.groupValues[1].toDouble() * 1000) }
            s = s.replace("per cent", "percent").replace(Regex("\\bpct\\b"), "percent")
            s = s.replace(Regex("\\s+"), " ").trim()
            return s.ifEmpty { null }
        }

        /** Plain math, after turning words into symbols. */
        fun eval(input: String): Double? {
            var s = tidy(input) ?: return null
            for ((w, sym) in listOf(
                "to the power of" to "^", "raised to" to "^", "multiplied by" to "*", "divided by" to "/",
                "square root of" to "√", "sqrt" to "√", "squared" to "^2", "cubed" to "^3",
                "times" to "*", "plus" to "+", "minus" to "-", "over" to "/", "mod" to "%", "percent" to "%",
            )) s = s.replace(w, sym)
            s = s.replace(Regex("%\\s*of\\s*"), "%*")
            s = s.replace('×', '*').replace('x', '*').replace('÷', '/').replace('−', '-').replace(" ", "")
            if (s.isEmpty() || s.none { it in "+-*/%^√" } || s.any { it !in "0123456789.+-*/%^()√" }) return null
            // A lone negative number ("-5") or a date ("12/3") is not a sum to show.
            if (Regex("^-?\\d+(\\.\\d+)?$").matches(s)) return null
            if (Regex("^\\d{1,2}/\\d{1,2}(/\\d{2,4})?$").matches(s)) return null
            return try {
                val p = Parser(s)
                val v = p.expr().x
                if (p.i != s.length || v.isNaN() || v.isInfinite()) null else v
            } catch (e: Exception) {
                null
            }
        }

        fun format(v: Double): String =
            if (v == Math.floor(v) && abs(v) < 1e15) v.toLong().toString()
            else String.format(Locale.US, "%.6f", v).trimEnd('0').trimEnd('.')

        /** 4250 → "4,250", 1234.5678 → "1,234.57", 0.1 + 0.2 → "0.3". */
        fun pretty(v: Double): String = java.text.NumberFormat.getNumberInstance(Locale.US).apply {
            maximumFractionDigits = if (abs(v) >= 1000) 2 else 6
        }.format(v)

        private fun money(v: Double): String = java.text.NumberFormat.getNumberInstance(Locale.US).apply {
            minimumFractionDigits = 2; maximumFractionDigits = 2
        }.format(v)

        /** A value, and whether it was written as a percent ("15%"), which changes what + and − do with it. */
        private class V(val x: Double, val pct: Boolean = false)

        private class Parser(val s: String) {
            var i = 0
            fun expr(): V {
                var v = term()
                while (i < s.length && (s[i] == '+' || s[i] == '-')) {
                    val op = s[i++]
                    val r = term()
                    // Like a calculator: "17000 + 15%" adds 15% of 17000.
                    val rx = if (r.pct && !v.pct) v.x * r.x else r.x
                    v = V(if (op == '+') v.x + rx else v.x - rx)
                }
                return v
            }
            fun term(): V {
                var v = power()
                while (i < s.length && (s[i] == '*' || s[i] == '/' || s[i] == '%')) {
                    val op = s[i++]
                    val r = power()
                    v = V(when (op) { '*' -> v.x * r.x; '/' -> v.x / r.x; else -> v.x % r.x })
                }
                return v
            }
            fun power(): V {
                val b = unary()
                if (i < s.length && s[i] == '^') { i++; return V(Math.pow(b.x, power().x)) }
                return b
            }
            fun unary(): V {
                if (i < s.length && s[i] == '-') { i++; val u = unary(); return V(-u.x, u.pct) }
                if (i < s.length && s[i] == '+') { i++; return unary() }
                if (i < s.length && s[i] == '√') { i++; return V(Math.sqrt(unary().x)) }
                return postfix()
            }
            /** "15%" is 0.15 (a "%" followed by a number is still modulo: "17%5"). */
            fun postfix(): V {
                val a = atom()
                if (i < s.length && s[i] == '%' && (i + 1 >= s.length || s[i + 1] !in "0123456789.(√")) {
                    i++
                    return V(a.x / 100, true)
                }
                return a
            }
            fun atom(): V {
                if (i < s.length && s[i] == '(') {
                    i++
                    val v = expr()
                    if (i < s.length && s[i] == ')') i++ else throw IllegalStateException()
                    return v
                }
                val start = i
                while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                if (start == i) throw IllegalStateException()
                return V(s.substring(start, i).toDouble())
            }
        }
    }
}
