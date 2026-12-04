package com.theprobyte.notes

import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** The day's own note: one a day, called by its date ("Thursday 4 December"), made the first time you open it. */
object Today {
    fun title(now: Long = System.currentTimeMillis()): String = SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(java.util.Date(now))

    /** Today's note, if it's been made (and isn't in the trash). */
    fun find(all: Collection<Note>, now: Long = System.currentTimeMillis()): Note? {
        val t = title(now)
        val start = Calendar.getInstance().apply {
            timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return all.filter { !it.inTrash && it.title == t && it.created >= start }.maxByOrNull { it.created }
    }
}

/**
 * Notes labelled "Template" are offered under + as "New from…": a fresh copy each time, with its lists
 * unticked, no reminder and no Template label.
 */
object Templates {
    const val LABEL = "Template"

    /** Every template, by name (a locked note isn't one: its words aren't handed out). */
    fun all(notes: Collection<Note>): List<Note> = notes
        .filter { n -> !n.inTrash && !n.locked && n.labels.any { it.equals(LABEL, true) } }
        .sortedWith(compareBy<Note> { Search.fold(Sort.name(it)) }.thenByDescending { it.edited })

    /** A fresh note made from [t]. */
    fun copy(t: Note, now: Long = System.currentTimeMillis()): Note {
        val n = t.copy(newId = true)
        n.labels.removeAll { it.equals(LABEL, true) }
        n.clearReminder()
        // Its own blocks and items, so nothing points back at the template's.
        n.blocks = n.blocks.map { Block.fromJson(it.toJson().put("id", newId())) }.toMutableList()
        for (b in n.blocks) if (b.kind == Block.LIST) for (i in b.items) { i.checked = false; i.id = newId() }
        n.pinned = false
        n.archived = false
        n.trashed = 0L
        n.order = 0L
        n.created = now
        n.edited = now
        return n
    }
}

/**
 * Something shared moved into a note you already have ("Put in…"): words at its end on a new line, its
 * lists, headings and dividers after them, its photos onto the note's canvas, its voice notes with the rest.
 */
object PutIn {
    fun into(into: Note, from: Note) {
        // A copy, so the two never share a line or a list.
        val add = Note.fromJson(from.toJson())
        fun words(s: String) {
            if (s.isBlank()) return
            val last = into.blocks.lastOrNull()
            if (last != null && last.kind == Block.TEXT && last.style == Block.PLAIN) {
                last.text = when {
                    last.text.isBlank() -> s
                    last.text.endsWith("\n") -> last.text + s
                    else -> last.text + "\n" + s
                }
            } else into.blocks.add(Block.text(s))
        }
        if (add.title.isNotBlank()) words(add.title.trim())
        for (b in add.blocks) when {
            b.kind == Block.TEXT && b.style == Block.PLAIN -> words(b.text.trim())
            b.kind == Block.CANVAS -> {}
            b.isBlank && b.kind != Block.RULE -> {}
            else -> into.blocks.add(Block.fromJson(b.toJson().put("id", newId())))
        }
        for (a in add.attachments) if (into.attachment(a.id) == null) into.attachments.add(a)
        val photos = add.images.filter { a -> into.blocks.none { b -> b.pics.any { it.id == a.id } } }
        if (photos.isNotEmpty()) {
            val canvas = into.blocks.lastOrNull { it.kind == Block.CANVAS } ?: Block.canvas(0f).also { into.blocks.add(it) }
            for (a in photos) Arrange.place(canvas, a, into)
        }
        into.tidyPics()
    }

    /**
     * The "Put in…" sheet: pinned and recently edited notes (a locked one by its title only), and a field to
     * find any other. Picking one moves what was shared (the note [fromId]) into it; the pill can undo it.
     */
    fun open(host: MainActivity, fromId: String): Sheet? {
        val screen = host.top() ?: return null
        val ctx = host
        val d = ctx.resources.displayMetrics.density
        val s = Sheet(ctx)
        s.body.addView(Ui.title(ctx, "Put it in…", 24f), Ui.lp(bottom = (4 * d).toInt()))
        s.body.addView(Ui.text(ctx, "What you shared goes at the end of the note you pick", 14f, Fonts.body, Retro.DIM), Ui.lp(bottom = (12 * d).toInt()))
        val field = Ui.input(ctx, "Find a note")
        field.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN or
            android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val list = Ui.vbox(ctx)
        val scroll = Ui.scroller(ctx, list).apply { isFillViewport = false }

        fun row(n: Note): View {
            val r = Ui.hbox(ctx)
            r.setPadding((4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt())
            val g = when { n.locked -> Glyphs.G.LOCK; n.hasList -> Glyphs.G.CHECKLIST; n.images.isNotEmpty() -> Glyphs.G.IMAGE; else -> Glyphs.G.NOTE }
            r.addView(GlyphMark(ctx, g, if (n.color != 0) NoteColor.ALL[n.color] else Retro.withAlpha(Retro.INK, 0.7f)), LinearLayout.LayoutParams((36 * d).toInt(), (36 * d).toInt()))
            val col = Ui.vbox(ctx)
            val name = if (n.locked) Locks.name(n) else Sort.name(n).ifEmpty { "Untitled" }
            col.addView(Ui.text(ctx, name, 16f).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END })
            val detail = when {
                n.locked -> "Locked"
                n.pinned -> "Pinned"
                else -> "Edited " + java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.util.Date(n.edited))
            } + n.labels.take(2).joinToString("") { " · $it" }.takeIf { !n.locked }.orEmpty()
            col.addView(Ui.text(ctx, detail, 12.5f, Fonts.body, Retro.DIM).apply { isSingleLine = true })
            r.addView(col, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
            Ui.pressable(r, 0.98f)
            r.setOnClickListener {
                Buzz.buzz(it, Buzz.Kind.CONFIRM)
                s.close()
                host.hideKeyboard()
                pick(host, fromId, n.id)
            }
            return r
        }

        fun fill() {
            list.removeAllViews()
            val q = field.text.toString()
            val all = Store.all().filter { !it.inTrash && it.id != fromId && (q.isNotBlank() || !it.archived) && Search.matches(it, q) }
            val shown = if (q.isBlank()) {
                val pinned = all.filter { it.pinned }.sortedByDescending { it.edited }
                pinned + all.filter { !it.pinned }.sortedByDescending { it.edited }.take(maxOf(6, 15 - pinned.size))
            } else all.sortedWith(compareByDescending<Note> { it.pinned }.thenByDescending { it.edited }).take(30)
            if (shown.isEmpty()) list.addView(Ui.text(ctx, if (q.isBlank()) "No other notes yet" else "Nothing matches that", 14f, Fonts.body, Retro.DIM), Ui.lp(top = (8 * d).toInt(), bottom = (8 * d).toInt()))
            for (n in shown) list.addView(row(n), Ui.lp())
        }
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) = fill()
        })
        fill()
        s.body.addView(scroll, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        scroll.post {
            val most = (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt()
            if (scroll.height > most) scroll.layoutParams = scroll.layoutParams.apply { height = most }
        }
        // The field is low, under the thumb.
        val pill = Ui.pill(ctx, null, field, GlyphMark(ctx, Glyphs.G.SEARCH, Retro.DIM).apply { layoutParams = LinearLayout.LayoutParams((36 * d).toInt(), (36 * d).toInt()) })
        s.body.addView(pill, Ui.lp(top = (12 * d).toInt()))
        screen.addView(s, android.widget.FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        s.open()
        return s
    }

    /** Leaves the shared note (keeping what was typed in it), then moves it into [intoId] once it has gone. */
    private fun pick(host: MainActivity, fromId: String, intoId: String) {
        val top = host.top()
        if (top is NoteScreen && top.note.id == fromId) host.pop()
        host.window.decorView.postDelayed({ move(host, fromId, intoId) }, 420)
    }

    private fun move(host: MainActivity, fromId: String, intoId: String) {
        val from = Store.get(fromId) ?: return
        val into = Store.get(intoId) ?: return
        val keepFrom = from.toJson().toString()
        val keepInto = into.toJson().toString()
        into(into, from)
        Store.put(host, into)
        // Gone as a note of its own: its photos and voice notes live on in the other one.
        Store.deleteForever(host, from)
        val name = (if (into.locked) Locks.name(into) else Sort.name(into)).let { if (it.length > 24) it.take(23).trimEnd() + "…" else it }
        host.undo.show(if (name.isEmpty()) "Put in that note" else "Put in $name") {
            Store.put(host, Note.fromJson(org.json.JSONObject(keepInto)), touch = false)
            Store.put(host, Note.fromJson(org.json.JSONObject(keepFrom)), touch = false)
        }
    }
}

/** A line drawing on its own, not a button (a row's mark). */
@android.annotation.SuppressLint("ViewConstructor")
class GlyphMark(ctx: android.content.Context, private val glyph: Glyphs.G, private val color: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: android.graphics.Canvas) {
        ink.color = color
        ink.strokeWidth = 1.7f * d
        Glyphs.draw(c, glyph, width / 2f, height / 2f, 19 * d, ink)
    }
}

/**
 * What other apps share with Notes: words and links, and photos. It lands as a new note, opened, and
 * the pill offers to put it into a note you already have instead.
 */
object Shared {
    fun take(host: MainActivity, i: Intent) {
        val n = Note()
        val subject = i.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        val text = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        n.title = subject.takeIf { it.isNotBlank() && !text.startsWith(it) }.orEmpty()
        n.blocks = arrayListOf(Block.text(text))
        val uris = ArrayList<Uri>()
        if (i.action == Intent.ACTION_SEND_MULTIPLE) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { uris.addAll(it) }
        else i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { uris.add(it) }
        val images = uris.filter { u -> (host.contentResolver.getType(u) ?: i.type ?: "").startsWith("image/") }
        if (images.isEmpty()) {
            if (n.isEmpty) return
            keep(host, n)
            return
        }
        host.note("Adding ${images.size} photo${if (images.size == 1) "" else "s"}…")
        var left = images.size
        for (u in images) Media.importImage(host, u) { a ->
            if (a != null) n.attachments.add(a)
            if (--left == 0) {
                n.tidyPics()
                if (n.isEmpty) { host.note("Couldn't read what was shared"); return@importImage }
                keep(host, n)
            }
        }
    }

    /** Keeps [n], opens it, and offers "Put in…" in the pill. */
    private fun keep(host: MainActivity, n: Note) {
        Store.put(host, n)
        host.openNote(n.id)
        host.undo.show("Kept as a new note", "PUT IN…", forMs = 8000L) { PutIn.open(host, n.id) }
    }
}
