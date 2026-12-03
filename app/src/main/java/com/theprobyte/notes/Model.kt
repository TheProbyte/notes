package com.theprobyte.notes

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

/** One line of a checklist. [indent] 0 or 1 (a sub-item, as in Keep). */
class Item(
    var id: String = newId(),
    var text: String = "",
    var checked: Boolean = false,
    var indent: Int = 0,
) {
    fun copy() = Item(id, text, checked, indent)
}

/** A photo or a voice note kept with a note; the file lives in Notes' own storage (media/). */
class Attachment(
    val id: String = newId(),
    /** [IMAGE] or [AUDIO]. */
    val kind: String,
    /** The file's name inside media/. */
    val file: String,
    var w: Int = 0,
    var h: Int = 0,
    /** A voice note's length. */
    var ms: Long = 0L,
    /** A voice note's loudness, 0 to 1, for its waveform. */
    var wave: FloatArray = FloatArray(0),
    /** How big a photo shows in its note: [AUTO] (the whole width when it's the only one), [WIDE] or [SMALL]. */
    var size: Int = AUTO,
) {
    companion object {
        const val IMAGE = "image"
        const val AUDIO = "audio"
        const val AUTO = 0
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
 * A note, in the same shape as Keep's: a title and either text (with formatting) or a checklist,
 * a colour, labels, pinned or archived or in the trash, an optional reminder, and photos and voice notes.
 */
class Note(
    val id: String = newId(),
    var title: String = "",
    var body: String = "",
    var spans: MutableList<Span> = ArrayList(),
    var isList: Boolean = false,
    var items: MutableList<Item> = ArrayList(),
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
    /** Goes up each time it's kept, so a card knows to redraw (not saved). */
    var rev = 0
    val inTrash get() = trashed > 0L
    val images get() = attachments.filter { it.kind == Attachment.IMAGE }
    val voices get() = attachments.filter { it.kind == Attachment.AUDIO }

    /** Nothing written, ticked or attached: a note opened and left alone is dropped, as in Keep. */
    val isEmpty get() = title.isBlank() && body.isBlank() && items.all { it.text.isBlank() } && attachments.isEmpty()

    /** The whole note as plain text (for sharing, copying and searching). */
    fun plain(): String {
        val sb = StringBuilder()
        if (title.isNotBlank()) sb.append(title.trim()).append("\n\n")
        if (isList) {
            for (it in items) {
                sb.append(if (it.indent > 0) "    " else "").append(if (it.checked) "☑ " else "☐ ").append(it.text).append('\n')
            }
        } else sb.append(body)
        return sb.toString().trimEnd()
    }

    /** Turns text into a checklist (a line each) or a checklist back into text, as Keep's "Show checkboxes" does. */
    fun toggleList() {
        if (isList) {
            body = items.joinToString("\n") { (if (it.indent > 0) "    " else "") + it.text }
            spans.clear()
            items.clear()
            isList = false
        } else {
            items = body.split('\n').filter { it.isNotBlank() }
                .map { Item(text = it.trim().removePrefix("- ").removePrefix("• ").removePrefix("* "), indent = if (it.startsWith("  ") || it.startsWith("\t")) 1 else 0) }
                .toMutableList()
            if (items.isEmpty()) items.add(Item())
            body = ""
            spans.clear()
            isList = true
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
        if (isList) {
            o.put("list", true)
            val a = JSONArray()
            for (it in items) a.put(JSONObject().put("id", it.id).put("t", it.text).put("c", it.checked).put("i", it.indent))
            o.put("items", a)
        } else {
            o.put("body", body)
            if (spans.isNotEmpty()) {
                val a = JSONArray()
                for (s in spans) a.put(JSONArray().put(s.start).put(s.end).put(s.kind))
                o.put("spans", a)
            }
        }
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
                if (x.size != Attachment.AUTO) j.put("size", x.size)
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
            n.isList = o.optBoolean("list")
            o.optJSONArray("items")?.let { a ->
                for (i in 0 until a.length()) {
                    val j = a.getJSONObject(i)
                    n.items.add(Item(j.optString("id").ifEmpty { newId() }, j.optString("t"), j.optBoolean("c"), j.optInt("i").coerceIn(0, 1)))
                }
            }
            n.body = o.optString("body")
            o.optJSONArray("spans")?.let { a ->
                for (i in 0 until a.length()) {
                    val s = a.getJSONArray(i)
                    val st = s.getInt(0).coerceIn(0, n.body.length)
                    val en = s.getInt(1).coerceIn(st, n.body.length)
                    if (en > st) n.spans.add(Span(st, en, s.getInt(2)))
                }
            }
            n.color = o.optInt("color").coerceIn(0, NoteColor.ALL.size - 1)
            o.optJSONArray("labels")?.let { a -> for (i in 0 until a.length()) n.labels.add(a.getString(i)) }
            n.pinned = o.optBoolean("pinned")
            n.archived = o.optBoolean("archived")
            n.trashed = o.optLong("trashed")
            n.created = o.optLong("created", System.currentTimeMillis())
            n.edited = o.optLong("edited", n.created)
            n.remindAt = o.optLong("remind")
            n.repeat = o.optInt("repeat")
            o.optJSONArray("files")?.let { a ->
                for (i in 0 until a.length()) {
                    val j = a.getJSONObject(i)
                    val wave = j.optJSONArray("wave")?.let { w -> FloatArray(w.length()) { w.getInt(it) / 100f } } ?: FloatArray(0)
                    n.attachments.add(Attachment(j.optString("id").ifEmpty { newId() }, j.getString("kind"), j.getString("file"),
                        j.optInt("w"), j.optInt("h"), j.optLong("ms"), wave, j.optInt("size").coerceIn(0, 2)))
                }
            }
            return n
        }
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
