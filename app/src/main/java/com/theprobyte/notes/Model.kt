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
) {
    companion object {
        const val IMAGE = "image"
        const val AUDIO = "audio"
        /** How big an older note's photo showed (before photos sat on canvases): read once, to place it. */
        const val WIDE = 1
        const val SMALL = 2
    }
}

/** Formatting over part of a text note: bold, italic, underline, or a heading (over whole lines). */
class Span(var start: Int, var end: Int, val kind: Int) {
    companion object {
        const val BOLD = 1
        const val ITALIC = 2
        const val UNDERLINE = 3
        const val H1 = 4
        const val H2 = 5
    }
}

/** How a reminder comes round again. */
object Repeat {
    const val NONE = 0
    const val DAILY = 1
    const val WEEKLY = 2
    const val MONTHLY = 3
    const val YEARLY = 4
    val NAMES = listOf("Once", "Daily", "Weekly", "Monthly", "Yearly")

    /** The first time after [now] that a reminder set for [at], repeating [repeat], comes round; [at] itself if it's still ahead or doesn't repeat. */
    fun next(at: Long, repeat: Int, now: Long): Long {
        if (repeat == NONE || at > now) return at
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
            c.add(field, n)
            n++
        }
        return c.timeInMillis
    }
}

/**
 * A photo, GIF or sticker set on a canvas: where it sits and how wide it is, as parts of the canvas's
 * width (so it looks the same on any screen). Its height comes from its own shape. [id] is its attachment's.
 */
class Pic(val id: String, var x: Float, var y: Float, var w: Float) {
    fun copy() = Pic(id, x, y, w)
}

/** A line drawn with a finger on a canvas. [pts] are x, y pairs and [width] its thickness, all as parts of the canvas's width. */
class Stroke(val color: Int, val width: Float, val pen: Int, val pts: FloatArray) {
    companion object {
        const val PEN = 0
        const val MARKER = 1
        /** See-through, drawn under the ink. */
        const val HIGHLIGHT = 2
    }
}

/**
 * Part of a note, one after another down the page: words (with formatting), a checklist, or a canvas
 * (photos you move and size freely, and drawing). A note can mix them: some words, a list, more words.
 */
class Block(val id: String = newId(), val kind: Int) {
    var text = ""
    var spans: MutableList<Span> = ArrayList()
    var items: MutableList<Item> = ArrayList()
    var pics: MutableList<Pic> = ArrayList()
    var ink: MutableList<Stroke> = ArrayList()
    /** A canvas's height, as a part of its width. */
    var tall = 0.6f

    val isBlank: Boolean get() = when (kind) {
        TEXT -> text.isBlank()
        LIST -> items.all { it.text.isBlank() }
        else -> pics.isEmpty() && ink.isEmpty()
    }

    fun toJson(): JSONObject {
        val o = JSONObject().put("id", id)
        when (kind) {
            TEXT -> {
                o.put("t", "text").put("body", text)
                if (spans.isNotEmpty()) o.put("spans", JSONArray().apply { for (s in spans) put(JSONArray().put(s.start).put(s.end).put(s.kind)) })
            }
            LIST -> {
                o.put("t", "list")
                o.put("items", JSONArray().apply { for (it in items) put(JSONObject().put("id", it.id).put("t", it.text).put("c", it.checked).put("i", it.indent)) })
            }
            else -> {
                o.put("t", "canvas").put("tall", q(tall))
                if (pics.isNotEmpty()) o.put("pics", JSONArray().apply { for (p in pics) put(JSONObject().put("id", p.id).put("x", q(p.x)).put("y", q(p.y)).put("w", q(p.w))) })
                if (ink.isNotEmpty()) o.put("ink", JSONArray().apply {
                    for (k in ink) put(JSONObject().put("c", k.color).put("w", q(k.width)).put("k", k.pen)
                        .put("p", JSONArray().apply { for (v in k.pts) put((v * 10000).roundToInt()) }))
                })
            }
        }
        return o
    }

    fun copy(): Block = fromJson(toJson())

    companion object {
        const val TEXT = 0
        const val LIST = 1
        const val CANVAS = 2

        fun text(s: String = "", spans: List<Span> = emptyList()) = Block(kind = TEXT).also { it.text = s; it.spans = spans.map { x -> Span(x.start, x.end, x.kind) }.toMutableList() }
        fun list(items: List<Item> = listOf(Item())) = Block(kind = LIST).also { it.items = items.toMutableList() }
        fun canvas(tall: Float = 0.6f) = Block(kind = CANVAS).also { it.tall = tall }

        private fun q(v: Float) = (v * 10000).roundToInt() / 10000.0

        fun fromJson(o: JSONObject): Block {
            val id = o.optString("id").ifEmpty { newId() }
            return when (o.optString("t")) {
                "list" -> Block(id, LIST).also { b ->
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
                            b.pics.add(Pic(j.getString("id"), j.optDouble("x").toFloat(), j.optDouble("y").toFloat(), j.optDouble("w", 1.0).toFloat().coerceIn(0.05f, 1f)))
                        }
                    }
                    o.optJSONArray("ink")?.let { a ->
                        for (i in 0 until a.length()) {
                            val j = a.getJSONObject(i)
                            val p = j.optJSONArray("p") ?: continue
                            val pts = FloatArray(p.length() / 2 * 2) { k -> p.getInt(k) / 10000f }
                            if (pts.size >= 2) b.ink.add(Stroke(j.optInt("c"), j.optDouble("w", 0.01).toFloat(), j.optInt("k"), pts))
                        }
                    }
                }
                else -> Block(id, TEXT).also { b -> b.text = o.optString("body"); b.spans = readSpans(o.optJSONArray("spans"), b.text.length) }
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
) {
    var blocks: MutableList<Block> = arrayListOf(if (isList) Block.list() else Block.text(body))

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
    val drawn get() = blocks.any { it.ink.isNotEmpty() }

    /** Nothing written, ticked, drawn or attached: a note opened and left alone is dropped, as in Keep. */
    val isEmpty get() = title.isBlank() && blocks.all { it.isBlank } && attachments.isEmpty()

    fun attachment(id: String) = attachments.firstOrNull { it.id == id }

    /** The note's words and lists as plain text, without the title. */
    fun plainBody(): String {
        val parts = ArrayList<String>()
        for (b in blocks) when (b.kind) {
            Block.TEXT -> if (b.text.isNotBlank()) parts.add(b.text.trimEnd())
            Block.LIST -> parts.add(b.items.joinToString("\n") { (if (it.indent > 0) "    " else "") + (if (it.checked) "☑ " else "☐ ") + it.text })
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
        for (b in blocks) if (b.kind == Block.CANVAS) b.pics.removeAll { it.id !in have }
        val placed = blocks.flatMap { it.pics }.map { it.id }.toHashSet()
        val loose = images.filter { it.id !in placed }
        if (loose.isEmpty()) return
        val c = blocks.firstOrNull { it.kind == Block.CANVAS } ?: Block.canvas().also { blocks.add(0, it) }
        for (a in loose) Arrange.place(c, a, this)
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
        if (color != 0) o.put("color", color)
        if (labels.isNotEmpty()) o.put("labels", JSONArray(labels))
        if (pinned) o.put("pinned", true)
        if (archived) o.put("archived", true)
        if (trashed > 0) o.put("trashed", trashed)
        o.put("created", created)
        o.put("edited", edited)
        if (remindAt > 0) { o.put("remind", remindAt); o.put("repeat", repeat) }
        if (attachments.isNotEmpty()) {
            val a = JSONArray()
            for (x in attachments) {
                val j = JSONObject().put("id", x.id).put("kind", x.kind).put("file", x.file)
                if (x.w > 0) j.put("w", x.w).put("h", x.h)
                if (x.ms > 0) j.put("ms", x.ms)
                if (x.wave.isNotEmpty()) j.put("wave", JSONArray().apply { for (v in x.wave) put((v * 100).toInt()) })
                a.put(j)
            }
            o.put("files", a)
        }
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): Note {
            val n = Note(id = o.getString("id"))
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
            val sizes = HashMap<String, Int>()
            o.optJSONArray("files")?.let { a ->
                for (i in 0 until a.length()) {
                    val j = a.getJSONObject(i)
                    val wave = j.optJSONArray("wave")?.let { w -> FloatArray(w.length()) { w.getInt(it) / 100f } } ?: FloatArray(0)
                    val x = Attachment(j.optString("id").ifEmpty { newId() }, j.getString("kind"), j.getString("file"),
                        j.optInt("w"), j.optInt("h"), j.optLong("ms"), wave)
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
            n.tidyPics()
            return n
        }
    }
}

/** Where photos go on a canvas when they're added (you can move them anywhere after). */
object Arrange {
    const val GAP = 0.025f

    fun aspect(a: Attachment?): Float = if (a != null && a.w > 0 && a.h > 0) (a.h.toFloat() / a.w).coerceIn(0.2f, 5f) else 0.75f

    /** How far down [b]'s photos and drawing reach, as a part of its width. */
    fun bottom(b: Block, n: Note): Float {
        var y = 0f
        for (p in b.pics) y = maxOf(y, p.y + p.w * aspect(n.attachment(p.id)))
        for (k in b.ink) { var i = 1; while (i < k.pts.size) { y = maxOf(y, k.pts[i] + k.width / 2f); i += 2 } }
        return y
    }

    /** Adds [a] to [b]: the first fills the width; later ones go two to a row, below what's there. */
    fun place(b: Block, a: Attachment, n: Note) {
        val bottom = bottom(b, n)
        if (b.pics.isEmpty() && b.ink.isEmpty()) {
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
