package com.theprobyte.notes

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID
import kotlin.math.roundToInt

/** One line of a checklist. [indent] 0 or 1 (a sub-item, as in Keep). */
class Item(
    var id: String = newId(),
    var text: String = "",
    var checked: Boolean = false,
    var indent: Int = 0,
) {
    fun copy() = Item(id, text, checked, indent)
}

/** A photo, a GIF or a voice note kept with a note; the file lives in Notes' own storage (media/). */
class Attachment(
    val id: String = newId(),
    /** [IMAGE] (a photo, GIF or sticker) or [AUDIO]. */
    val kind: String,
    /** The file's name inside media/. */
    val file: String,
    var w: Int = 0,
    var h: Int = 0,
    /** A voice note's length. */
    var ms: Long = 0L,
    /** A voice note's loudness, 0 to 1, for its waveform. */
    var wave: FloatArray = FloatArray(0),
    /** A voice note written out (made on the phone), or "". */
    var transcript: String = "",
    /** When each word of [transcript] (split on spaces) is said, in ms from the start; empty if not known. */
    var words: LongArray = LongArray(0),
) {
    companion object {
        const val IMAGE = "image"
        const val AUDIO = "audio"
        /** How big an older note's photo showed (before photos sat on canvases): read once, to place it. */
        const val WIDE = 1
        const val SMALL = 2
    }
}

/** Formatting over part of a text note: bold, italic, underline, struck through, highlighted, code, or a heading (over whole lines). */
class Span(var start: Int, var end: Int, val kind: Int) {
    companion object {
        const val BOLD = 1
        const val ITALIC = 2
        const val UNDERLINE = 3
        const val H1 = 4
        const val H2 = 5
        const val STRIKE = 6
        const val HIGHLIGHT = 7
        const val CODE = 8
    }
}

/**
 * How a reminder comes round again: once, daily, weekly, monthly or yearly; every [Note.repeatEvery] of
 * those (every 3 days, every 2 weeks), and a weekly one on chosen weekdays ([Note.repeatDays]).
 */
object Repeat {
    const val NONE = 0
    const val DAILY = 1
    const val WEEKLY = 2
    const val MONTHLY = 3
    const val YEARLY = 4
    val NAMES = listOf("Once", "Daily", "Weekly", "Monthly", "Yearly")

    /** Weekdays as bits, Monday first: Monday is 1, Tuesday 2, Wednesday 4 … Sunday 64. */
    val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    const val ALL_DAYS = 0x7F
    const val WORK_DAYS = 0x1F

    /** [c]'s weekday as its bit. */
    fun bit(c: Calendar): Int = 1 shl ((c.get(Calendar.DAY_OF_WEEK) + 5) % 7)

    /** The weekdays a weekly repeat is on, or 0 for "the day it was set for" (as before weekdays could be chosen). */
    fun days(repeat: Int, days: Int): Int = if (repeat == WEEKLY) days and ALL_DAYS else 0

    /**
     * The first time after [now] that a reminder set for [at], repeating [repeat] every [every], comes round;
     * [at] itself if it's still ahead or doesn't repeat. A weekly one with [days] comes on each of those weekdays
     * (every [every] weeks, counted from [at]'s week), at [at]'s time of day.
     */
    fun next(at: Long, repeat: Int, now: Long, every: Int = 1, days: Int = 0): Long {
        if (repeat == NONE || at > now) return at
        val step = every.coerceIn(1, 1000)
        if (days(repeat, days) != 0) return nextOnDays(at, now, step, days and ALL_DAYS)
        val c = Calendar.getInstance()
        c.timeInMillis = at
        val field = when (repeat) {
            DAILY -> Calendar.DAY_OF_YEAR
            WEEKLY -> Calendar.WEEK_OF_YEAR
            MONTHLY -> Calendar.MONTH
            else -> Calendar.YEAR
        }
        // Counted from the first time, so the 31st stays the 31st (or the month's last day) every month.
        var n = 1
        val first = Calendar.getInstance().apply { timeInMillis = at }
        while (c.timeInMillis <= now && n < 100_000) {
            c.timeInMillis = first.timeInMillis
            c.add(field, n * step)
            n++
        }
        return c.timeInMillis
    }

    /** A weekly reminder set on a day it doesn't fall on (Thursday, for Mon, Wed and Fri) moves on to its first chosen day. */
    fun align(at: Long, repeat: Int, days: Int): Long {
        val mask = days(repeat, days)
        if (mask == 0) return at
        val first = Calendar.getInstance().apply { timeInMillis = at }
        for (k in 0..6) {
            val c = (first.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, k) }
            if (bit(c) and mask != 0) return c.timeInMillis
        }
        return at
    }

    /** Days since 1970 on the phone's calendar (not counting in hours, so a clock change doesn't shift it). */
    fun dayNumber(c: Calendar): Long = Math.floorDiv(c.timeInMillis + c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET), 86_400_000L)

    private fun nextOnDays(at: Long, now: Long, every: Int, mask: Int): Long {
        val first = Calendar.getInstance().apply { timeInMillis = at }
        // The Monday of the first time's week: weeks are counted from there.
        val monday = dayNumber(first) - (first.get(Calendar.DAY_OF_WEEK) + 5) % 7
        // Start a little before now rather than walking every day since the first time.
        var k = maxOf(1L, (now - at) / 86_400_000L - 7L * every - 2)
        val c = Calendar.getInstance()
        val end = k + 7L * every + 400
        while (k < end) {
            c.timeInMillis = at
            c.add(Calendar.DAY_OF_YEAR, k.toInt())
            k++
            if (c.timeInMillis <= now || bit(c) and mask == 0) continue
            if (Math.floorDiv(dayNumber(c) - monday, 7L) % every != 0L) continue
            return c.timeInMillis
        }
        return c.timeInMillis
    }
}

/**
 * A photo, GIF or sticker set on a canvas: where it sits and how wide it is, as parts of the canvas's
 * width (so it looks the same on any screen). Its height comes from its own shape. [id] is its attachment's.
 */
class Pic(val id: String, var x: Float, var y: Float, var w: Float, var r: Float = 0f) {
    /** [r]: how far it's turned, in degrees clockwise, about its own middle. */
    fun copy() = Pic(id, x, y, w, r)
}

/** Turns kept between 0 and 360, rounded to a tenth of a degree for saving. */
object Turn {
    fun norm(r: Float): Float { val v = r % 360f; return if (v < 0f) v + 360f else v }
    fun q(r: Float): Double = (norm(r) * 10f).roundToInt() / 10.0
}

/**
 * A line drawn with a finger. [pts] are x, y pairs and [width] its thickness, in its [Drawing]'s own
 * space (where 1 is the canvas's width while the drawing is at its first size).
 */
class Stroke(val color: Int, val width: Float, val pen: Int, val pts: FloatArray, val ws: FloatArray? = null) {
    /** [ws]: how thick it is at each point, as a part of [width] (thinner where the finger went fast); null is even. */
    companion object {
        const val PEN = 0
        const val MARKER = 1
        /** See-through, drawn under the ink. */
        const val HIGHLIGHT = 2
    }
}

/**
 * A drawing on a canvas, picked, moved and sized as one thing, like a photo. Its strokes keep their
 * own space; it sits at [x], [y] at [s] times that size (all as parts of the canvas's width).
 */
class Drawing(val id: String = newId(), var x: Float = 0f, var y: Float = 0f, var s: Float = 1f,
              val strokes: MutableList<Stroke> = ArrayList(), var r: Float = 0f) {
    /** Where it reaches on its canvas: left, top, right, bottom, as parts of the width (all 0 if it's empty). */
    fun bounds(out: FloatArray = FloatArray(4)): FloatArray {
        if (strokes.isEmpty()) { out.fill(0f); return out }
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (k in strokes) {
            val h = k.width / 2f
            var i = 0
            while (i + 1 < k.pts.size) {
                val px = k.pts[i]; val py = k.pts[i + 1]
                if (px - h < l) l = px - h
                if (px + h > r) r = px + h
                if (py - h < t) t = py - h
                if (py + h > b) b = py + h
                i += 2
            }
        }
        out[0] = x + l * s; out[1] = y + t * s; out[2] = x + r * s; out[3] = y + b * s
        return out
    }

    /** A point on the canvas, in its own space. */
    fun inX(cx: Float) = (cx - x) / s
    fun inY(cy: Float) = (cy - y) / s

    fun toJson(): JSONObject = JSONObject().put("id", id).put("x", q(x)).put("y", q(y)).put("s", q(s)).put("k", JSONArray().apply {
        for (k in strokes) put(JSONObject().put("c", k.color).put("w", q(k.width)).put("k", k.pen)
            .put("p", JSONArray().apply { for (v in k.pts) put((v * 10000).roundToInt()) })
            .also { j -> k.ws?.let { w -> j.put("v", JSONArray().apply { for (v in w) put((v * 100).roundToInt()) }) } })
    }).also { if (Turn.q(r) != 0.0) it.put("r", Turn.q(r)) }

    fun copy(): Drawing = fromJson(toJson())

    companion object {
        private fun q(v: Float) = (v * 10000).roundToInt() / 10000.0

        fun strokesOf(a: JSONArray?): MutableList<Stroke> {
            val out = ArrayList<Stroke>()
            if (a == null) return out
            for (i in 0 until a.length()) {
                val j = a.getJSONObject(i)
                val p = j.optJSONArray("p") ?: continue
                val pts = FloatArray(p.length() / 2 * 2) { k -> p.getInt(k) / 10000f }
                val ws = j.optJSONArray("v")?.let { v -> if (v.length() * 2 == pts.size) FloatArray(v.length()) { k -> v.getInt(k) / 100f } else null }
                if (pts.size >= 2) out.add(Stroke(j.optInt("c"), j.optDouble("w", 0.01).toFloat(), j.optInt("k"), pts, ws))
            }
            return out
        }

        fun fromJson(o: JSONObject) = Drawing(o.optString("id").ifEmpty { newId() }, o.optDouble("x").toFloat(), o.optDouble("y").toFloat(),
            o.optDouble("s", 1.0).toFloat().coerceIn(0.02f, 50f), strokesOf(o.optJSONArray("k")), Turn.norm(o.optDouble("r", 0.0).toFloat()))
    }
}

/** Words set anywhere on a canvas (a label on a drawing or a photo): [size] is the letters' height as a part of the width. */
class Caption(val id: String = newId(), var x: Float = 0f, var y: Float = 0f, var size: Float = 0.055f,
              var color: Int = 0, var text: String = "", var r: Float = 0f) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("x", (x * 10000).roundToInt() / 10000.0).put("y", (y * 10000).roundToInt() / 10000.0)
        .put("z", (size * 10000).roundToInt() / 10000.0).put("c", color).put("t", text)
        .also { if (Turn.q(r) != 0.0) it.put("r", Turn.q(r)) }
    fun copy() = Caption(id, x, y, size, color, text, r)
    /** About how far down it reaches (lines of text at its size). */
    val bottom: Float get() = y + size * 1.35f * (text.count { it == '\n' } + 1)

    companion object {
        fun fromJson(o: JSONObject) = Caption(o.optString("id").ifEmpty { newId() }, o.optDouble("x").toFloat(), o.optDouble("y").toFloat(),
            o.optDouble("z", 0.055).toFloat().coerceIn(0.015f, 0.4f), o.optInt("c"), o.optString("t"), Turn.norm(o.optDouble("r", 0.0).toFloat()))
    }
}

/**
 * Part of a note, one after another down the page: words (plain, a heading, a smaller heading or a
 * quote, with formatting), a checklist, a canvas (photos, drawings and words you place freely), or a
 * divider. A note can mix them: some words, a list, more words.
 */
class Block(val id: String = newId(), val kind: Int) {
    var text = ""
    /** How words look: [PLAIN], [H1], [H2] or [QUOTE]. */
    var style = PLAIN
    var spans: MutableList<Span> = ArrayList()
    var items: MutableList<Item> = ArrayList()
    var pics: MutableList<Pic> = ArrayList()
    var drawings: MutableList<Drawing> = ArrayList()
    var captions: MutableList<Caption> = ArrayList()
    /** A canvas's height, as a part of its width. */
    var tall = 0.6f
    /** A list counted 1, 2, 3 (steps, a recipe) instead of ticked circles; tucked items go a, b, c. */
    var numbered = false
    /** A video's or voice note's width, as a part of the page's, and how far in from the left it starts. */
    var w = 1f
    var x = 0f
    /** On the page: how far down a video or voice note sits (a part of the page's width, from the top of the words). */
    var y = 0f
    /** The page's videos and voice notes, floating where they were put (see [Note.page]). */
    var floats: MutableList<Block> = ArrayList()
    /** What another version of Notes wrote here that this one doesn't know: kept, and written back as it was. */
    var extra: JSONObject? = null

    /** What a numbered list shows before item [i]: "3." for the third, "b." for the second tucked under one. */
    fun numberOf(i: Int): String {
        val it = items.getOrNull(i) ?: return ""
        if (it.indent == 0) return "${items.take(i + 1).count { x -> x.indent == 0 }}."
        var k = 0
        var j = i
        while (j >= 0 && items[j].indent > 0) { k++; j-- }
        return "${'a' + ((k - 1) % 26)}."
    }

    val inked: Boolean get() = drawings.any { it.strokes.isNotEmpty() }

    val isBlank: Boolean get() = when (kind) {
        TEXT -> text.isBlank()
        LIST -> items.all { it.text.isBlank() }
        RULE -> true
        VIDEO -> text.isBlank()
        VOICE -> text.isBlank()
        else -> pics.isEmpty() && !inked && captions.all { it.text.isBlank() } && floats.isEmpty()
    }

    /** Takes [o]'s things in place of its own (the page's view keeps this block). */
    fun assign(o: Block) {
        text = o.text; style = o.style; spans = o.spans; items = o.items; numbered = o.numbered
        pics = o.pics; drawings = o.drawings; captions = o.captions; floats = o.floats
        tall = o.tall; w = o.w; x = o.x; y = o.y; extra = o.extra
    }

    /** Where each thing on a page starts going down (parts of the width): what's at or below [from] moves [by]. */
    fun shiftBelow(from: Float, by: Float) {
        if (by == 0f) return
        val r = FloatArray(4)
        for (p in pics) if (p.y >= from) p.y += by
        for (k in drawings) if (k.strokes.isNotEmpty() && k.bounds(r)[1] >= from) k.y += by
        for (c in captions) if (c.y >= from) c.y += by
        for (f in floats) if (f.y >= from) f.y += by
    }

    /** Everything on a canvas lower by [by] (parts of the width). */
    fun offset(by: Float) {
        for (p in pics) p.y += by
        for (k in drawings) k.y += by
        for (c in captions) c.y += by
        for (f in floats) f.y += by
    }

    fun toJson(): JSONObject {
        val o = JSONObject().put("id", id)
        when (kind) {
            TEXT -> {
                o.put("t", "text").put("body", text)
                if (style != PLAIN) o.put("s", style)
                if (spans.isNotEmpty()) o.put("spans", JSONArray().apply { for (s in spans) put(JSONArray().put(s.start).put(s.end).put(s.kind)) })
            }
            RULE -> o.put("t", "rule")
            // A YouTube video: its link, as it was written.
            VIDEO -> o.put("t", "video").put("url", text).also { frame(it) }
            // A voice note, where it sits in the note: [text] is its file's id among the note's attachments.
            VOICE -> o.put("t", "voice").put("a", text).also { frame(it) }
            LIST -> {
                o.put("t", "list")
                if (numbered) o.put("n", true)
                o.put("items", JSONArray().apply { for (it in items) put(JSONObject().put("id", it.id).put("t", it.text).put("c", it.checked).put("i", it.indent)) })
            }
            else -> {
                o.put("t", "canvas").put("tall", q(tall))
                if (pics.isNotEmpty()) o.put("pics", JSONArray().apply { for (p in pics) put(JSONObject().put("id", p.id).put("x", q(p.x)).put("y", q(p.y)).put("w", q(p.w)).also { if (Turn.q(p.r) != 0.0) it.put("r", Turn.q(p.r)) }) })
                val drawn = drawings.filter { it.strokes.isNotEmpty() }
                if (drawn.isNotEmpty()) o.put("drawings", JSONArray().apply { for (k in drawn) put(k.toJson()) })
                if (captions.isNotEmpty()) o.put("captions", JSONArray().apply { for (c in captions) if (c.text.isNotBlank()) put(c.toJson()) })
                if (floats.isNotEmpty()) o.put("floats", JSONArray().apply { for (f in floats) put(f.toJson()) })
            }
        }
        Kept.into(o, extra)
        return o
    }

    fun copy(): Block = fromJson(toJson())

    private fun frame(o: JSONObject) {
        if (w < 0.999f) o.put("w", q(w))
        if (x > 0.001f) o.put("x", q(x))
        if (y != 0f) o.put("y", q(y))
    }

    companion object {
        const val TEXT = 0
        const val LIST = 1
        const val CANVAS = 2
        const val RULE = 3
        const val VIDEO = 4
        const val VOICE = 5

        const val PLAIN = 0
        const val H1 = 1
        const val H2 = 2
        const val QUOTE = 3

        /** The narrowest a video or voice note can be made, as a part of the page. */
        const val LEAST = 0.15f

        fun text(s: String = "", spans: List<Span> = emptyList()) = Block(kind = TEXT).also { it.text = s; it.spans = spans.map { x -> Span(x.start, x.end, x.kind) }.toMutableList() }
        fun list(items: List<Item> = listOf(Item())) = Block(kind = LIST).also { it.items = items.toMutableList() }
        fun canvas(tall: Float = 0.6f) = Block(kind = CANVAS).also { it.tall = tall }
        fun rule() = Block(kind = RULE)
        fun video(link: String) = Block(kind = VIDEO).also { it.text = link }
        fun voice(attachment: String) = Block(kind = VOICE).also { it.text = attachment }
        private fun framed(b: Block, o: JSONObject) = b.also {
            it.w = o.optDouble("w", 1.0).toFloat().coerceIn(LEAST, 1f)
            it.x = o.optDouble("x", 0.0).toFloat().coerceIn(0f, 1f - it.w)
            it.y = o.optDouble("y", 0.0).toFloat()
        }
        fun styled(style: Int, s: String = "") = Block(kind = TEXT).also { it.style = style; it.text = s }

        private fun q(v: Float) = (v * 10000).roundToInt() / 10000.0

        private val KNOWN = setOf("id", "t", "body", "s", "spans", "url", "a", "w", "x", "y", "n", "items", "tall", "pics", "drawings", "ink", "captions", "floats")

        fun fromJson(o: JSONObject): Block = read(o).also { it.extra = Kept.rest(o, KNOWN) }

        private fun read(o: JSONObject): Block {
            val id = o.optString("id").ifEmpty { newId() }
            return when (o.optString("t")) {
                "list" -> Block(id, LIST).also { b ->
                    b.numbered = o.optBoolean("n")
                    o.optJSONArray("items")?.let { a ->
                        for (i in 0 until a.length()) {
                            val j = a.getJSONObject(i)
                            b.items.add(Item(j.optString("id").ifEmpty { newId() }, j.optString("t"), j.optBoolean("c"), j.optInt("i").coerceIn(0, 1)))
                        }
                    }
                }
                "canvas" -> Block(id, CANVAS).also { b ->
                    b.tall = o.optDouble("tall", 0.6).toFloat().coerceIn(0.1f, 20f)
                    o.optJSONArray("pics")?.let { a ->
                        for (i in 0 until a.length()) {
                            val j = a.getJSONObject(i)
                            b.pics.add(Pic(j.getString("id"), j.optDouble("x").toFloat(), j.optDouble("y").toFloat(), j.optDouble("w", 1.0).toFloat().coerceIn(0.03f, 1f),
                                Turn.norm(j.optDouble("r", 0.0).toFloat())))
                        }
                    }
                    o.optJSONArray("drawings")?.let { a -> for (i in 0 until a.length()) b.drawings.add(Drawing.fromJson(a.getJSONObject(i))) }
                    // Drawn before drawings could be picked up: all of it is one drawing, where it was.
                    Drawing.strokesOf(o.optJSONArray("ink")).takeIf { it.isNotEmpty() }?.let { b.drawings.add(0, Drawing(strokes = it)) }
                    o.optJSONArray("captions")?.let { a -> for (i in 0 until a.length()) b.captions.add(Caption.fromJson(a.getJSONObject(i))) }
                    o.optJSONArray("floats")?.let { a ->
                        for (i in 0 until a.length()) fromJson(a.getJSONObject(i)).takeIf { it.kind == VIDEO || it.kind == VOICE }?.let { b.floats.add(it) }
                    }
                }
                "rule" -> Block(id, RULE)
                "video" -> framed(Block(id, VIDEO).also { it.text = o.optString("url") }, o)
                "voice" -> framed(Block(id, VOICE).also { it.text = o.optString("a") }, o)
                else -> Block(id, TEXT).also { b ->
                    b.text = o.optString("body")
                    b.style = o.optInt("s").coerceIn(PLAIN, QUOTE)
                    b.spans = readSpans(o.optJSONArray("spans"), b.text.length)
                }
            }
        }

        fun readSpans(a: JSONArray?, len: Int): MutableList<Span> {
            val out = ArrayList<Span>()
            if (a == null) return out
            for (i in 0 until a.length()) {
                val s = a.getJSONArray(i)
                val st = s.getInt(0).coerceIn(0, len)
                val en = s.getInt(1).coerceIn(st, len)
                if (en > st) out.add(Span(st, en, s.getInt(2)))
            }
            return out
        }
    }
}

/**
 * A note, in Keep's spirit: a title and then its [blocks] (words, lists and canvases, in any order),
 * a colour, labels, pinned or archived or in the trash, an optional reminder, and its files (photos,
 * GIFs and voice notes). Every photo sits on one of the note's canvases.
 */
class Note(
    val id: String = newId(),
    var title: String = "",
    body: String = "",
    isList: Boolean = false,
    /** An index into [NoteColor.ALL]; 0 is none. */
    var color: Int = 0,
    var labels: MutableList<String> = ArrayList(),
    var pinned: Boolean = false,
    var archived: Boolean = false,
    /** When it went in the trash, or 0. */
    var trashed: Long = 0L,
    var created: Long = System.currentTimeMillis(),
    var edited: Long = created,
    /** When to remind you, or 0. */
    var remindAt: Long = 0L,
    var repeat: Int = Repeat.NONE,
    var attachments: MutableList<Attachment> = ArrayList(),
    /** Opens only with your fingerprint (or the phone's PIN); its words stay off the board, search, the widget and notifications. */
    var locked: Boolean = false,
    /** Where you put it on the board by hand (bigger is higher); 0 if you never moved it. */
    var order: Long = 0L,
) {
    var blocks: MutableList<Block> = arrayListOf(if (isList) Block.list() else Block.text(body))

    /** Every how many days, weeks, months or years the reminder comes round (1: each one). */
    var repeatEvery = 1
    /** A weekly reminder's weekdays ([Repeat.DAYS] as bits); 0 is the day it was set for. */
    var repeatDays = 0
    /** A list's ticks are taken off each time its repeating reminder goes off. */
    var untick = false

    /**
     * A time capsule: sealed (as a locked note is) until this day, and not opened before it, not even with your
     * fingerprint unless you break it open early. 0: not a capsule. [capsuleLocked]: it was locked before.
     */
    var opensAt = 0L
    var capsuleLocked = false

    /**
     * A reminder rather than a note: just what to remember (its title) and when. Made from a small sheet
     * ([QuickReminder]), kept in Reminders (not on the board), ticked off when done.
     */
    var isReminder = false

    /** The reminder, as it is now, to put back with [putReminder] (the pill's Undo). */
    fun reminder(): LongArray = longArrayOf(remindAt, repeat.toLong(), repeatEvery.toLong(), repeatDays.toLong(), if (untick) 1L else 0L)

    fun putReminder(r: LongArray) {
        remindAt = r[0]; repeat = r[1].toInt(); repeatEvery = r[2].toInt(); repeatDays = r[3].toInt(); untick = r[4] != 0L
    }

    /** No reminder at all (and nothing of how it repeated). */
    fun clearReminder() = putReminder(longArrayOf(0L, Repeat.NONE.toLong(), 1L, 0L, 0L))

    /** When it comes round next after [now] (or when it's set for, if that's ahead or it doesn't repeat). */
    fun nextReminder(now: Long): Long = Repeat.next(remindAt, repeat, now, repeatEvery, repeatDays)

    /**
     * A locked note whose words are still sealed (see [Seal]) under a key that isn't at hand (a backup
     * password not typed yet): the sealed part as JSON, kept as it is until it can be opened. Null for
     * every note that can be read.
     */
    var sealed: String? = null

    /**
     * The page under and over the words: photos, drawings, words and (in [Block.floats]) videos and voice
     * notes, each where it was put, free of the lines. Down from the top of the words, in parts of the width.
     */
    var page: Block = Block.canvas(0f)

    /** What another version of Notes wrote that this one doesn't know: kept, and written back as it was. */
    var extra: JSONObject? = null

    /** Its colour was settled when it was made (a new note's own, or None picked before it was first kept); not saved. */
    var colourSet = false

    /** Goes up each time it's kept, so a card knows to redraw (not saved). */
    var rev = 0
    val inTrash get() = trashed > 0L
    val images get() = attachments.filter { it.kind == Attachment.IMAGE }
    val voices get() = attachments.filter { it.kind == Attachment.AUDIO }
    /** Every list item, in every list. */
    val allItems: List<Item> get() = blocks.filter { it.kind == Block.LIST }.flatMap { it.items }
    /** All the words outside lists. */
    val text: String get() = blocks.filter { it.kind == Block.TEXT }.joinToString("\n") { it.text }
    val hasList get() = blocks.any { it.kind == Block.LIST }
    /** Only a checklist (with perhaps a canvas): shown as a list on the board and in the widget. */
    val isList get() = hasList && blocks.none { it.kind == Block.TEXT && it.text.isNotBlank() }
    val drawn get() = page.inked || blocks.any { it.inked }
    /** Its canvases: the page, then any still among the blocks (an older note not opened since). */
    val canvases: List<Block> get() = listOf(page) + blocks.filter { it.kind == Block.CANVAS }
    /** Its videos: on the page, and any still among the blocks. */
    val videos: List<Block> get() = page.floats.filter { it.kind == Block.VIDEO } + blocks.filter { it.kind == Block.VIDEO }

    /** Nothing written, ticked, drawn or attached: a note opened and left alone is dropped, as in Keep. */
    val isEmpty get() = sealed == null && title.isBlank() && blocks.all { it.isBlank } && page.isBlank && attachments.isEmpty()

    fun attachment(id: String) = attachments.firstOrNull { it.id == id }

    /**
     * The page as blocks of the older kind: a canvas of its photos, drawings and words (lifted to start at
     * the top), then its videos and voice notes from the top down. Where there are no lines to sit them
     * by: merging into another note, a card, a PDF, Markdown.
     */
    fun pageBlocks(): List<Block> {
        if (page.isBlank) return emptyList()
        val out = ArrayList<Block>()
        val c = Block.fromJson(page.toJson().put("id", newId()))
        c.floats.clear()
        if (!c.isBlank) {
            var top = Float.MAX_VALUE
            val r = FloatArray(4)
            for (p in c.pics) top = minOf(top, p.y)
            for (k in c.drawings) if (k.strokes.isNotEmpty()) top = minOf(top, k.bounds(r)[1])
            for (k in c.captions) if (k.text.isNotBlank()) top = minOf(top, k.y)
            if (top < Float.MAX_VALUE) c.offset(-top)
            c.tall = Arrange.bottom(c, this)
            out.add(c)
        }
        for (f in page.floats.sortedBy { it.y }) out.add(Block.fromJson(f.toJson().put("id", newId())).also { it.y = 0f })
        return out
    }

    /** The note's words and lists as plain text, without the title. */
    fun plainBody(): String {
        val parts = ArrayList<String>()
        for (b in blocks) when (b.kind) {
            Block.TEXT -> if (b.text.isNotBlank()) parts.add(when (b.style) {
                Block.H1 -> "# "
                Block.H2 -> "## "
                Block.QUOTE -> "> "
                else -> ""
            } + b.text.trimEnd())
            Block.RULE -> parts.add("———")
            Block.VIDEO -> parts.add(b.text)
            Block.LIST -> parts.add(b.items.withIndex().joinToString("\n") { (i, it) -> (if (it.indent > 0) "    " else "") + (if (b.numbered) b.numberOf(i) + " " else if (it.checked) "☑ " else "☐ ") + it.text })
        }
        return parts.joinToString("\n")
    }

    /** The whole note as plain text (for sharing, copying and searching). */
    fun plain(): String {
        val sb = StringBuilder()
        if (title.isNotBlank()) sb.append(title.trim()).append("\n\n")
        sb.append(plainBody())
        return sb.toString().trimEnd()
    }

    /**
     * Makes sure every photo sits on a canvas (a photo from an older note, or one just added, goes on the
     * first canvas, or a new one at the top) and no canvas points at a photo that's gone.
     */
    fun tidyPics() {
        val have = images.map { it.id }.toHashSet()
        for (b in canvases) b.pics.removeAll { it.id !in have }
        val placed = canvases.flatMap { it.pics }.map { it.id }.toHashSet()
        val loose = images.filter { it.id !in placed }
        if (loose.isEmpty()) return
        val c = blocks.firstOrNull { it.kind == Block.CANVAS } ?: Block.canvas().also { blocks.add(0, it) }
        for (a in loose) Arrange.place(c, a, this)
    }

    /**
     * Every voice note has its place among the blocks (older notes kept them under everything: they go at
     * the end, above an empty last line), and a place whose voice note is gone goes too.
     */
    fun tidyVoices() {
        val have = voices.map { it.id }.toHashSet()
        blocks.removeAll { it.kind == Block.VOICE && it.text !in have }
        page.floats.removeAll { it.kind == Block.VOICE && it.text !in have }
        val placed = (blocks + page.floats).filter { it.kind == Block.VOICE }.map { it.text }.toHashSet()
        for (a in voices) if (a.id !in placed) {
            val end = blocks.lastOrNull()
            val at = if (end != null && end.kind == Block.TEXT && end.text.isBlank()) blocks.size - 1 else blocks.size
            blocks.add(at, Block.voice(a.id))
        }
    }

    fun copy(newId: Boolean = false): Note = fromJson(toJson()).let { if (newId) it.withId(newId()) else it }

    private fun withId(id: String): Note = fromJson(toJson().put("id", id)).also {
        it.created = System.currentTimeMillis(); it.edited = it.created
    }

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("title", title)
        o.put("blocks", JSONArray().apply { for (b in blocks) put(b.toJson()) })
        if (!page.isBlank) o.put("page", page.toJson())
        if (color != 0) o.put("color", color)
        if (labels.isNotEmpty()) o.put("labels", JSONArray(labels))
        if (pinned) o.put("pinned", true)
        if (archived) o.put("archived", true)
        if (trashed > 0) o.put("trashed", trashed)
        o.put("created", created)
        o.put("edited", edited)
        if (remindAt > 0) {
            o.put("remind", remindAt); o.put("repeat", repeat)
            // Only when they say something, so a plain reminder is written just as before.
            if (repeatEvery > 1) o.put("every", repeatEvery)
            if (repeatDays != 0) o.put("days", repeatDays)
            if (untick) o.put("untick", true)
        }
        if (locked) o.put("locked", true)
        if (opensAt > 0) { o.put("opens", opensAt); if (capsuleLocked) o.put("opensLocked", true) }
        if (isReminder) o.put("reminder", true)
        if (order != 0L) o.put("order", order)
        sealed?.let { o.put("sealed", JSONObject(it)) }
        if (attachments.isNotEmpty()) {
            val a = JSONArray()
            for (x in attachments) {
                val j = JSONObject().put("id", x.id).put("kind", x.kind).put("file", x.file)
                if (x.w > 0) j.put("w", x.w).put("h", x.h)
                if (x.ms > 0) j.put("ms", x.ms)
                if (x.wave.isNotEmpty()) j.put("wave", JSONArray().apply { for (v in x.wave) put((v * 100).toInt()) })
                if (x.transcript.isNotEmpty()) j.put("said", x.transcript)
                if (x.words.isNotEmpty()) j.put("when", JSONArray().apply { for (v in x.words) put(v) })
                a.put(j)
            }
            o.put("files", a)
        }
        Kept.into(o, extra)
        return o
    }

    companion object {
        /** Everything this version reads (older notes' "list", "items", "body" and "spans" become blocks). */
        private val KNOWN = setOf("id", "title", "blocks", "page", "color", "labels", "pinned", "archived", "trashed", "created", "edited",
            "remind", "repeat", "every", "days", "untick", "locked", "opens", "opensLocked", "reminder", "order", "sealed", "files", "list", "items", "body", "spans")

        fun fromJson(o: JSONObject): Note {
            val n = Note(id = o.getString("id"))
            n.extra = Kept.rest(o, KNOWN)
            n.title = o.optString("title")
            n.color = o.optInt("color").coerceIn(0, NoteColor.ALL.size - 1)
            o.optJSONArray("labels")?.let { a -> for (i in 0 until a.length()) n.labels.add(a.getString(i)) }
            n.pinned = o.optBoolean("pinned")
            n.archived = o.optBoolean("archived")
            n.trashed = o.optLong("trashed")
            n.created = o.optLong("created", System.currentTimeMillis())
            n.edited = o.optLong("edited", n.created)
            n.remindAt = o.optLong("remind")
            n.repeat = o.optInt("repeat")
            n.repeatEvery = o.optInt("every", 1).coerceIn(1, 1000)
            n.repeatDays = o.optInt("days") and Repeat.ALL_DAYS
            n.untick = o.optBoolean("untick")
            n.locked = o.optBoolean("locked")
            n.opensAt = o.optLong("opens")
            n.capsuleLocked = o.optBoolean("opensLocked")
            n.isReminder = o.optBoolean("reminder")
            n.order = o.optLong("order")
            n.sealed = o.optJSONObject("sealed")?.toString()
            val sizes = HashMap<String, Int>()
            o.optJSONArray("files")?.let { a ->
                for (i in 0 until a.length()) {
                    val j = a.getJSONObject(i)
                    val wave = j.optJSONArray("wave")?.let { w -> FloatArray(w.length()) { w.getInt(it) / 100f } } ?: FloatArray(0)
                    val said = j.optJSONArray("when")?.let { w -> LongArray(w.length()) { w.getLong(it) } } ?: LongArray(0)
                    val x = Attachment(j.optString("id").ifEmpty { newId() }, j.getString("kind"), j.getString("file"),
                        j.optInt("w"), j.optInt("h"), j.optLong("ms"), wave, j.optString("said"), said)
                    if (j.has("size")) sizes[x.id] = j.optInt("size")
                    n.attachments.add(x)
                }
            }
            val blocks = o.optJSONArray("blocks")
            if (blocks != null) {
                n.blocks = ArrayList()
                for (i in 0 until blocks.length()) n.blocks.add(Block.fromJson(blocks.getJSONObject(i)))
                if (n.blocks.isEmpty()) n.blocks.add(Block.text())
            } else {
                // An older note: text or a list, its photos in a grid above.
                n.blocks = ArrayList()
                if (n.images.isNotEmpty()) n.blocks.add(Arrange.grid(n.images, sizes))
                if (o.optBoolean("list")) {
                    val b = Block(kind = Block.LIST)
                    o.optJSONArray("items")?.let { a ->
                        for (i in 0 until a.length()) {
                            val j = a.getJSONObject(i)
                            b.items.add(Item(j.optString("id").ifEmpty { newId() }, j.optString("t"), j.optBoolean("c"), j.optInt("i").coerceIn(0, 1)))
                        }
                    }
                    n.blocks.add(b)
                } else {
                    val body = o.optString("body")
                    n.blocks.add(Block.text(body, Block.readSpans(o.optJSONArray("spans"), body.length)))
                }
            }
            o.optJSONObject("page")?.let { p -> Block.fromJson(p).takeIf { it.kind == Block.CANVAS }?.let { n.page = it } }
            // Kept while room was still being made for it (Notes closed just then): at the top, not out of sight.
            for (p in n.page.pics) if (p.y < -1f) p.y = 0f
            for (f in n.page.floats) if (f.y < -1f) f.y = 0f
            n.tidyPics()
            return n
        }
    }
}

/**
 * What a newer (or older) Notes wrote that this one doesn't read: kept beside the note and written back
 * untouched, so moving between versions never drops a part of a note.
 */
object Kept {
    /** [o]'s keys outside [known], or null if there are none. */
    fun rest(o: JSONObject, known: Set<String>): JSONObject? {
        var out: JSONObject? = null
        for (k in o.keys()) if (k !in known) (out ?: JSONObject().also { out = it }).put(k, o.get(k))
        return out
    }

    /** [extra]'s keys put back into [o] (never over what this version wrote). */
    fun into(o: JSONObject, extra: JSONObject?) {
        if (extra == null) return
        for (k in extra.keys()) if (!o.has(k)) o.put(k, extra.get(k))
    }
}

/** Where photos go on a canvas when they're added (you can move them anywhere after). */
object Arrange {
    const val GAP = 0.025f

    fun aspect(a: Attachment?): Float = if (a != null && a.w > 0 && a.h > 0) (a.h.toFloat() / a.w).coerceIn(0.2f, 5f) else 0.75f

    /** How far down [b]'s photos and drawing reach, as a part of its width. */
    fun bottom(b: Block, n: Note): Float {
        var y = 0f
        for (p in b.pics) y = maxOf(y, turnedBottom(p.x, p.y, p.x + p.w, p.y + p.w * aspect(n.attachment(p.id)), p.r))
        val r = FloatArray(4)
        for (k in b.drawings) if (k.strokes.isNotEmpty()) { k.bounds(r); y = maxOf(y, turnedBottom(r[0], r[1], r[2], r[3], k.r)) }
        for (c in b.captions) if (c.text.isNotBlank()) {
            // About as wide as its longest line (a turned caption reaches lower by its width).
            val wide = c.size * 0.55f * (c.text.split('\n').maxOf { it.length }).coerceAtLeast(1)
            y = maxOf(y, turnedBottom(c.x, c.y, c.x + wide, c.bottom, c.r))
        }
        return y
    }

    /** How low the box [l], [t], [r], [b] reaches when turned [deg] degrees about its middle. */
    fun turnedBottom(l: Float, t: Float, r: Float, b: Float, deg: Float): Float {
        if (deg == 0f) return b
        val a = Math.toRadians(deg.toDouble())
        val hw = (r - l) / 2f
        val hh = (b - t) / 2f
        return (t + b) / 2f + (kotlin.math.abs(hw * kotlin.math.sin(a)) + kotlin.math.abs(hh * kotlin.math.cos(a))).toFloat()
    }

    /** Adds [a] to [b]: the first fills the width; later ones go two to a row, below what's there. */
    fun place(b: Block, a: Attachment, n: Note) {
        val bottom = bottom(b, n)
        if (b.pics.isEmpty() && !b.inked) {
            b.pics.add(Pic(a.id, 0f, 0f, 1f))
        } else {
            // Beside the last photo, if it's a half one with room to its right; otherwise on a new row.
            val last = b.pics.lastOrNull()
            val w = (1f - GAP) / 2f
            if (last != null && last.x < 0.01f && last.w <= w + 0.01f && b.pics.none { it !== last && it.x > 0.4f && it.y >= last.y - 0.01f }) {
                b.pics.add(Pic(a.id, w + GAP, last.y, w))
            } else b.pics.add(Pic(a.id, 0f, bottom + GAP, w))
        }
        b.tall = maxOf(b.tall, bottom(b, n))
    }

    /** An older note's photos as they were: wide ones across, small ones two (or three) to a row. */
    fun grid(images: List<Attachment>, sizes: Map<String, Int>): Block {
        val b = Block.canvas(0f)
        var y = 0f
        var i = 0
        while (i < images.size) {
            val a = images[i]
            val wide = sizes[a.id] == Attachment.WIDE || (sizes[a.id] != Attachment.SMALL && images.size == 1)
            if (wide) {
                if (b.pics.isNotEmpty()) y += GAP
                b.pics.add(Pic(a.id, 0f, y, 1f))
                y += aspect(a)
                i++
                continue
            }
            var j = i
            while (j < images.size && !(sizes[images[j].id] == Attachment.WIDE)) j++
            val run = j - i
            val per = if (run >= 5) 3 else 2
            val w = (1f - GAP * (per - 1)) / per
            var rowH = 0f
            for (k in 0 until run) {
                if (k % per == 0) { if (b.pics.isNotEmpty()) y += GAP; rowH = 0f }
                val x = (k % per) * (w + GAP)
                b.pics.add(Pic(images[i + k].id, x, y, w))
                rowH = maxOf(rowH, w * aspect(images[i + k]))
                if (k % per == per - 1 || k == run - 1) y += rowH
            }
            i = j
        }
        b.tall = y
        return b
    }
}

/** The colours a note can take: none, then Bloom's five and its swatches (all warm-leaning, made for dark glass). */
object NoteColor {
    val ALL = intArrayOf(
        0,
        0xFFE2702F.toInt(), // burnt orange
        0xFFE8B53A.toInt(), // mustard
        0xFF9AA04A.toInt(), // avocado
        0xFF3E9E94.toInt(), // teal
        0xFF5FA8D3.toInt(), // sky
        0xFF7F86C9.toInt(), // periwinkle
        0xFFC98BB0.toInt(), // mauve
        0xFFD9826A.toInt(), // rose
        0xFFC9553F.toInt(), // brick
        0xFFB07B4F.toInt(), // tan
        0xFFE0C9A6.toInt(), // sand
        0xFF8A8F98.toInt(), // slate
    )
    val NAMES = listOf("None", "Orange", "Mustard", "Avocado", "Teal", "Sky", "Periwinkle", "Mauve", "Rose", "Brick", "Tan", "Sand", "Slate")

    /** A colour at random, not one of [avoid] (the notes made just before), so neighbours differ. */
    fun pick(avoid: Collection<Int> = emptyList(), random: java.util.Random = java.util.Random()): Int {
        val choice = (1 until ALL.size).filter { it !in avoid }.ifEmpty { (1 until ALL.size).toList() }
        return choice[random.nextInt(choice.size)]
    }

    /** A colour for a new note when Colourful notes is on: unlike the 2 made just before it. */
    fun forNew(ctx: android.content.Context): Int =
        if (!Prefs(ctx).colourful) 0 else pick(Store.all().sortedByDescending { it.created }.take(2).map { it.color })

    /** Keep's colour names, matched to the nearest of ours. */
    fun fromKeep(name: String?): Int = when (name?.uppercase()) {
        "RED" -> 9
        "ORANGE" -> 1
        "YELLOW" -> 2
        "GREEN" -> 3
        "TEAL" -> 4
        "BLUE" -> 5
        "CERULEAN", "DARK_BLUE" -> 6
        "PURPLE" -> 7
        "PINK" -> 8
        "BROWN" -> 10
        "GRAY", "GREY" -> 12
        else -> 0
    }
}

fun newId(): String = UUID.randomUUID().toString()
