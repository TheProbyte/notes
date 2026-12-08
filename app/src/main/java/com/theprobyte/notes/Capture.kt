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
        return all.filter { !it.inTrash && it.sealed == null && it.title == t && it.created >= start }.maxByOrNull { it.created }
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

/** A plain text or Markdown file as a note's blocks: headings, quotes, lists and checkboxes, dividers, and words. */
object Markdown {
    private val check = Regex("""^\s*(?:[-*+]\s+)?\[( |x|X)]\s+(.*)$""")
    private val bullet = Regex("""^\s*(?:[-*+]|\d{1,3}[.)])\s+(.*)$""")
    private val rule = Regex("""^\s*(?:-{3,}|\*{3,}|_{3,})\s*$""")

    /** [text]'s title (its first line, if that's a top heading) and its blocks. */
    fun read(text: String): Pair<String, MutableList<Block>> {
        val out = ArrayList<Block>()
        var title = ""
        val words = StringBuilder()
        var quote: StringBuilder? = null
        var list: Block? = null
        fun flushWords() {
            val t = words.toString().trim('\n').trimEnd()
            if (t.isNotBlank()) out.add(Block.text(t))
            words.setLength(0)
        }
        fun flushQuote() { quote?.let { q -> if (q.isNotBlank()) out.add(Block.styled(Block.QUOTE, q.toString().trim())) }; quote = null }
        fun flushList() { list?.let { if (it.items.isNotEmpty()) out.add(it) }; list = null }
        fun flush() { flushWords(); flushQuote(); flushList() }
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for (raw in lines) {
            val line = raw.trimEnd()
            val indent = if (raw.startsWith("  ") || raw.startsWith("\t")) 1 else 0
            val c = check.find(line)
            val b = if (c == null) bullet.find(line) else null
            when {
                line.startsWith("# ") && title.isEmpty() && out.isEmpty() && words.isBlank() && list == null && quote == null -> title = line.removePrefix("# ").trim()
                line.startsWith("# ") -> { flush(); out.add(Block.styled(Block.H1, line.removePrefix("# ").trim())) }
                Regex("""^#{2,6}\s+.*""").matches(line) -> { flush(); out.add(Block.styled(Block.H2, line.trimStart('#').trim())) }
                rule.matches(line) -> { flush(); out.add(Block.rule()) }
                line.startsWith(">") -> { flushWords(); flushList(); (quote ?: StringBuilder().also { quote = it }).append(line.removePrefix(">").trim()).append('\n') }
                c != null || b != null -> {
                    flushWords(); flushQuote()
                    val l = list ?: Block(kind = Block.LIST).also { list = it }
                    if (c != null) l.items.add(Item(text = c.groupValues[2].trim(), checked = c.groupValues[1] != " ", indent = indent))
                    else l.items.add(Item(text = b!!.groupValues[1].trim(), indent = indent))
                }
                line.isBlank() && list != null -> flushList()
                line.isBlank() && quote != null -> flushQuote()
                else -> { flushQuote(); flushList(); words.append(line).append('\n') }
            }
        }
        flush()
        if (out.isEmpty()) out.add(Block.text())
        return title to out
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
        val photos = add.images.filter { a -> into.canvases.none { b -> b.pics.any { it.id == a.id } } }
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
            val all = Store.all().filter { !it.inTrash && it.sealed == null && it.id != fromId && (q.isNotBlank() || !it.archived) && Search.matches(it, q) }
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
        // Something new in it: it comes up to the top of the board, sorted by hand too (Undo puts it back).
        into.order = Order.top(Store.all())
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
 * What other apps share with Notes: words and links, photos, sound (a voice note, written out on the
 * phone), plain text or Markdown files, and PDFs (each its own note, see [PdfImport]). It lands as a new note, opened, and the pill offers to put
 * it into a note you already have instead. Anything else is said, not silently dropped.
 */
object Shared {
    /** Kite's extra: the start of the shared text that was picked on a page, to keep as a quote. */
    private const val QUOTE = "com.theprobyte.notes.extra.QUOTE"

    private fun isText(type: String, name: String) =
        type == "text/plain" || type == "text/markdown" || type == "text/x-markdown" ||
            name.endsWith(".txt", true) || name.endsWith(".md", true) || name.endsWith(".markdown", true)

    private fun nameOf(host: MainActivity, u: Uri): String = try {
        host.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0).orEmpty() else ""
        } ?: ""
    } catch (e: Exception) { u.lastPathSegment.orEmpty() }

    fun take(host: MainActivity, i: Intent) {
        val n = Note()
        val subject = i.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        val text = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        n.title = subject.takeIf { it.isNotBlank() && !text.startsWith(it) }.orEmpty()
        // Words picked on a page in Kite: a quote, and under it the page's link (the rest of the text).
        val quote = i.getStringExtra(QUOTE)?.trim().orEmpty()
        n.blocks = if (quote.isNotEmpty() && text.startsWith(quote)) arrayListOf(Block.styled(Block.QUOTE, quote), Block.text(text.removePrefix(quote).trim()))
            else arrayListOf(Block.text(text))
        val uris = ArrayList<Uri>()
        if (i.action == Intent.ACTION_SEND_MULTIPLE) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { uris.addAll(it) }
        else i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { uris.add(it) }
        val types = uris.associateWith { u -> (host.contentResolver.getType(u) ?: i.type ?: "").lowercase() }
        val names = uris.associateWith { u -> nameOf(host, u) }
        // A PDF becomes a note of its own (its words, photos and lists read on the phone).
        val pdfs = uris.filter { PdfImport.isPdf(types[it]!!, names[it]!!) }
        if (pdfs.isNotEmpty()) {
            PdfImport.share(host, pdfs)
            uris.removeAll(pdfs.toSet())
            if (uris.isEmpty() && text.isBlank()) return
        }
        val images = uris.filter { types[it]!!.startsWith("image/") }
        val sounds = uris.filter { types[it]!!.startsWith("audio/") }
        val texts = uris.filter { it !in images && it !in sounds && isText(types[it]!!, names[it]!!) }
        val others = uris.size - images.size - sounds.size - texts.size
        var left = images.size + sounds.size + texts.size
        if (left == 0) {
            if (n.isEmpty) { if (others > 0) host.note("Notes can't keep that kind of file"); return }
            keep(host, n, emptyList(), false)
            return
        }
        host.note(when {
            sounds.isNotEmpty() && images.isEmpty() && texts.isEmpty() -> "Adding the recording…"
            texts.isNotEmpty() && images.isEmpty() && sounds.isEmpty() -> "Reading the file…"
            images.isNotEmpty() && sounds.isEmpty() && texts.isEmpty() -> "Adding ${images.size} photo${if (images.size == 1) "" else "s"}…"
            else -> "Adding what you shared…"
        })
        val heard = ArrayList<Attachment>()
        val read = ArrayList<Pair<String, MutableList<Block>>>()
        var lost = others
        fun one() {
            if (--left > 0) return
            for ((title, blocks) in read) {
                if (n.title.isBlank()) n.title = title
                if (n.blocks.all { it.kind == Block.TEXT && it.text.isBlank() }) n.blocks.clear()
                n.blocks.addAll(blocks)
            }
            if (n.blocks.isEmpty()) n.blocks.add(Block.text())
            n.tidyPics()
            if (n.isEmpty) { host.note("Couldn't read what was shared"); return }
            keep(host, n, heard, lost > 0)
        }
        for (u in images) Media.importImage(host, u) { a -> if (a != null) n.attachments.add(a) else lost++; one() }
        for (u in sounds) Voice.importAudio(host, u, types[u]!!, names[u]!!) { a ->
            if (a != null) { n.attachments.add(a); heard.add(a); if (n.title.isBlank() && uris.size == 1) n.title = names[u]!!.substringBeforeLast('.').take(80) } else lost++
            one()
        }
        for (u in texts) {
            val name = names[u]!!
            val md = types[u] != "text/plain" || name.endsWith(".md", true) || name.endsWith(".markdown", true)
            Thread {
                val got = try {
                    val bytes = host.contentResolver.openInputStream(u)!!.use { inp -> inp.readNBytes(2 * 1024 * 1024) }
                    val s = String(bytes, Charsets.UTF_8).removePrefix("﻿")
                    if (md) Markdown.read(s) else (name.substringBeforeLast('.').take(80) to mutableListOf(Block.text(s.trimEnd())))
                } catch (e: Exception) { null }
                host.runOnUiThread { if (got != null) read.add(got) else lost++; one() }
            }.start()
        }
    }

    /** Keeps [n], opens it, writes its sound out, and offers "Put in…" in the pill. */
    private fun keep(host: MainActivity, n: Note, heard: List<Attachment>, lost: Boolean) {
        // On top of the board, sorted by hand too.
        n.order = Order.top(Store.all())
        Store.put(host, n)
        host.openNote(n.id)
        host.undo.show(if (lost) "Some of it couldn't be kept" else "Kept as a new note", "PUT IN…", forMs = 8000L) { PutIn.open(host, n.id) }
        if (heard.isEmpty()) return
        val app = host.applicationContext
        host.ask(android.Manifest.permission.RECORD_AUDIO) { ok ->
            if (!ok) return@ask
            for (a in heard) Transcribe.start(app, a, false, { msg -> host.note(msg) }) {
                if (n.attachments.any { it === a }) Store.put(app, n, touch = false)
            }
        }
    }
}

/**
 * "Add to Notes" in other apps' menu for selected words: they become a new note, quietly, and Notes
 * says so in a short note at the bottom of the screen. Nothing is handed back to the other app.
 */
class AddTextActivity : android.app.Activity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val text = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty().trim()
        if (text.isEmpty()) { finish(); return }
        val app = applicationContext
        Store.whenLoaded {
            Store.put(app, Note(body = text).also { it.order = Order.top(Store.all()) })
            android.widget.Toast.makeText(app, "Added to Notes", android.widget.Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
