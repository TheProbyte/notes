package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout

/**
 * A note's body: its words, lists and canvases one after another, each in its own view. The cursor
 * moves between them as if they were one page: Enter in an empty list item ends the list and the
 * words carry on below; backspace at the start of a list's first item turns it back into words;
 * the list button turns the lines you're on into a list (or a list back into lines); a photo or a
 * drawing goes in after the line you're on.
 */
@SuppressLint("ViewConstructor")
class BlockEditor(ctx: Context, private val host: MainActivity, private val note: Note, private val readOnly: Boolean,
                  private val events: Events) : LinearLayout(ctx), ChecklistView.Edges, CanvasView.Events {

    interface Events {
        /** Words, items or a canvas changed. */
        fun changed()
        /** The selection moved in a field of words (for the formatting row). */
        fun selection(edit: NoteEdit, a: Int, b: Int)
        /** A photo, drawing or words on a canvas were picked, or nothing is now. */
        fun picked(c: CanvasView?, thing: Any?)
        fun open(a: Attachment)
        /** A picked drawing was tapped again: draw on it. */
        fun editDrawing(c: CanvasView, k: Drawing)
        /** Words on a canvas to write ([k] null: new, at [x], [y]) or change. */
        fun editCaption(c: CanvasView, k: Caption?, x: Float, y: Float)
        /** A lasso lifted part of a drawing out (or caught nothing). */
        fun lassoed(c: CanvasView, k: Drawing?)
        /** The keyboard handed over GIFs or stickers, to go in at the cursor. */
        fun received(uris: List<Uri>)
    }

    /** Where the cursor is: a block, and an item in it for a list, and how far in. */
    class Focus(val block: String, val item: String? = null, val at: Int = 0)

    private val d = resources.displayMetrics.density
    private val views = HashMap<String, View>()
    private var setting = false
    /** Where the cursor was last, kept while the keyboard is away (a menu open, say). */
    var last: Focus? = null
        private set

    init {
        orientation = VERTICAL
        // A picked photo's frame and corners reach a little past its canvas.
        clipChildren = false
        build()
    }

    // ---- Views for the blocks ----

    /** Lays out a view per block, reusing the ones that stay (so the keyboard stays put), then puts the cursor at [focus]. */
    fun build(focus: Focus? = null) {
        val want = note.blocks.map { b -> views[b.id] ?: make(b).also { views[b.id] = it } }
        val ids = note.blocks.map { it.id }.toHashSet()
        for (id in views.keys.toList()) if (id !in ids) views.remove(id)?.let { v -> (v as? CanvasView)?.release() }
        for (i in childCount - 1 downTo 0) if (getChildAt(i) !in want) removeViewAt(i)
        for ((i, v) in want.withIndex()) {
            if (getChildAt(i) === v) continue
            Ui.detach(v)
            addView(v, i, Ui.lp())
        }
        for ((i, b) in note.blocks.withIndex()) {
            val v = views[b.id] ?: continue
            // Room between parts, but none between words and words.
            (v.layoutParams as LayoutParams).topMargin = if (i == 0) 0 else ((if (b.kind == Block.CANVAS || note.blocks[i - 1].kind == Block.CANVAS) 14 else 6) * d).toInt()
            (v as? ChecklistView)?.build()
            if (v is NoteEdit) {
                val only = note.blocks.count { it.kind != Block.CANVAS } == 1
                v.hint = if (only || (i == 0)) "Note" else ""
                v.minHeight = if (only && b === note.blocks.lastOrNull { it.kind == Block.TEXT }) (160 * d).toInt() else 0
            }
        }
        requestLayout()
        if (focus != null) post { put(focus) }
    }

    private fun make(b: Block): View = when (b.kind) {
        Block.TEXT -> words(b)
        Block.LIST -> ChecklistView(context, b, host, readOnly, { events.changed() }, this)
        else -> CanvasView(context, note, b, readOnly, this)
    }

    /** Throws away every view and makes them again (after undo). */
    fun reset(focus: Focus? = null) {
        removeAllViews()
        for (v in views.values) (v as? CanvasView)?.release()
        views.clear()
        build(focus)
    }

    private fun words(b: Block): NoteEdit {
        val e = NoteEdit(context)
        noteField(e, "", 17f, multiline = true)
        e.gravity = Gravity.TOP or Gravity.START
        setText(e, b)
        if (readOnly) {
            e.isFocusable = false
            e.setTextIsSelectable(true)
            return e
        }
        e.onSelection = { a, z ->
            if (e.hasFocus()) last = Focus(b.id, null, a)
            events.selection(e, a, z)
        }
        e.setOnFocusChangeListener { _, has -> if (has) last = Focus(b.id, null, e.selectionStart) }
        e.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, x: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, c: Int, x: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (setting) return
                b.text = s?.toString().orEmpty()
                events.changed()
            }
        })
        // Backspace at the very start, under a list: back into the list's last item.
        e.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_DEL && ev.action == KeyEvent.ACTION_DOWN && e.selectionStart == 0 && e.selectionEnd == 0) backFrom(b) else false
        }
        // GIFs and stickers from the keyboard go in at the cursor.
        e.setOnReceiveContentListener(arrayOf("image/*"), android.view.OnReceiveContentListener { _, payload: android.view.ContentInfo ->
            val clip = payload.clip
            val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
            if (uris.isEmpty()) payload
            else { last = Focus(b.id, null, e.selectionStart); events.received(uris); null }
        })
        return e
    }

    private fun setText(e: NoteEdit, b: Block) {
        setting = true
        val t = SpannableStringBuilder(b.text)
        Format.apply(t, b.spans)
        e.setText(t)
        setting = false
    }

    // ---- The cursor ----

    /** Where the cursor is now (or was last). */
    fun current(): Focus? {
        for (b in note.blocks) {
            val v = views[b.id]
            if (v is NoteEdit && v.hasFocus()) return Focus(b.id, null, v.selectionStart).also { last = it }
            if (v is ChecklistView) v.cursor()?.let { (item, at) -> return Focus(b.id, item, at).also { last = it } }
        }
        return last?.takeIf { f -> note.blocks.any { it.id == f.block } }
    }

    /** The field of words the cursor is in, if it's in one. */
    fun focusedWords(): NoteEdit? = note.blocks.firstNotNullOfOrNull { b -> (views[b.id] as? NoteEdit)?.takeIf { it.hasFocus() } }

    private fun put(f: Focus) {
        when (val v = views[f.block]) {
            is NoteEdit -> {
                v.requestFocus()
                v.setSelection(f.at.coerceIn(0, v.text.length))
                host.showKeyboard(v)
                last = f
            }
            is ChecklistView -> if (f.item != null) v.focusItem(f.item, f.at) else v.focusFirst()
        }
    }

    /** Title, then Enter: to the start of the first words or list. */
    fun focusStart() {
        val b = note.blocks.firstOrNull { it.kind != Block.CANVAS }
        if (b == null) { note.blocks.add(Block.text()); build(Focus(note.blocks.last().id)); return }
        if (b.kind == Block.LIST) (views[b.id] as? ChecklistView)?.focusFirst() else put(Focus(b.id, null, 0))
    }

    /** A tap under everything: to the end, as in a paper notebook (after a canvas, a new line of words). */
    fun focusEnd() {
        if (readOnly) return
        val b = note.blocks.lastOrNull()
        when (b?.kind) {
            Block.TEXT -> put(Focus(b.id, null, b.text.length))
            Block.LIST -> (views[b.id] as? ChecklistView)?.focusLast()
            else -> { val t = Block.text(); note.blocks.add(t); build(Focus(t.id)); events.changed() }
        }
    }

    // ---- Keeping it ----

    /** Copies what's in the fields of words (and their formatting) into the note's blocks. */
    fun flush() {
        for (b in note.blocks) {
            val e = views[b.id] as? NoteEdit ?: continue
            b.text = e.text.toString()
            b.spans = Format.read(e.text)
        }
    }

    // ---- Lists ----

    /**
     * The list button. In words: the lines you're on (or have selected) become a list there. In a list:
     * it turns back into lines of words. With the cursor nowhere: a new list at the end.
     */
    fun toggleList() {
        flush()
        val f = current()
        val b = f?.let { x -> note.blocks.firstOrNull { it.id == x.block } }
        when (b?.kind) {
            Block.LIST -> listToWords(b, f)
            Block.TEXT -> wordsToList(b, views[b.id] as? NoteEdit)
            else -> {
                val l = Block.list()
                val end = note.blocks.lastOrNull()
                if (end != null && end.kind == Block.TEXT && end.text.isBlank() && note.blocks.size > 1) note.blocks[note.blocks.size - 1] = l
                else if (end != null && end.kind == Block.TEXT && end.text.isBlank()) note.blocks[0] = l
                else note.blocks.add(l)
                settle(Focus(l.id, l.items.first().id, 0))
            }
        }
        events.changed()
    }

    private fun wordsToList(b: Block, e: NoteEdit?) {
        val t = b.text
        val s = (e?.selectionStart ?: t.length).coerceIn(0, t.length)
        val z = (e?.selectionEnd ?: s).coerceIn(s, t.length)
        // Whole lines, from the start of the first to the end of the last.
        val ls = t.lastIndexOf('\n', (s - 1).coerceAtLeast(0)).let { if (s == 0 || it < 0) 0 else it + 1 }
        val le = t.indexOf('\n', z).let { if (it < 0) t.length else it }
        val lines = t.substring(ls, le).split('\n')
        val cursorLine = t.substring(ls, s).count { it == '\n' }
        val items = ArrayList<Item>()
        var at = 0
        var focusItem: Item? = null
        for ((i, line) in lines.withIndex()) {
            val text = line.trim().removePrefix("- ").removePrefix("• ").removePrefix("* ")
            val indent = if (line.startsWith("  ") || line.startsWith("\t")) 1 else 0
            if (text.isBlank() && i != cursorLine) continue
            val it = Item(text = text, indent = if (items.isEmpty()) 0 else indent)
            items.add(it)
            if (i == cursorLine) { focusItem = it; at = (s - ls - lines.take(i).sumOf { x -> x.length + 1 } - (line.length - line.trimStart().length)).coerceIn(0, text.length) }
        }
        if (items.isEmpty()) items.add(Item().also { focusItem = it })
        val list = Block.list(items)
        val out = ArrayList<Block>()
        if (ls > 0) out.add(Block.text(t.substring(0, ls - 1), cut(b.spans, 0, ls - 1)))
        out.add(list)
        if (le < t.length) out.add(Block.text(t.substring(le + 1), cut(b.spans, le + 1, t.length)))
        val i = note.blocks.indexOf(b)
        note.blocks.removeAt(i)
        note.blocks.addAll(i, out)
        settle(Focus(list.id, (focusItem ?: items.first()).id, at))
    }

    private fun listToWords(b: Block, f: Focus) {
        val lines = b.items.map { (if (it.indent > 0) "    " else "") + it.text }
        val t = Block.text(lines.joinToString("\n"))
        val idx = b.items.indexOfFirst { it.id == f.item }.coerceAtLeast(0)
        val at = lines.take(idx).sumOf { it.length + 1 } + (if (b.items.getOrNull(idx)?.indent ?: 0 > 0) 4 else 0) + f.at
        note.blocks[note.blocks.indexOf(b)] = t
        settle(Focus(t.id, null, at))
    }

    /** Formatting from [a] to [z] of a block's words, moved to start at 0. */
    private fun cut(spans: List<Span>, a: Int, z: Int): List<Span> =
        spans.mapNotNull { s -> val st = maxOf(s.start, a); val en = minOf(s.end, z); if (en > st) Span(st - a, en - a, s.kind) else null }

    override fun leave(list: ChecklistView, item: Item) {
        flush()
        val b = list.block
        val i = b.items.indexOf(item)
        if (i < 0) return
        val before = b.items.subList(0, i).toMutableList()
        val after = b.items.subList(i + 1, b.items.size).toMutableList()
        val at = note.blocks.indexOf(b)
        val words = Block.text()
        val out = ArrayList<Block>()
        if (before.isNotEmpty()) out.add(b.also { it.items = before })
        out.add(words)
        if (after.isNotEmpty()) out.add(Block.list(after))
        note.blocks.removeAt(at)
        note.blocks.addAll(at, out)
        Buzz.buzz(this, Buzz.Kind.SOFT)
        settle(Focus(words.id, null, 0))
        events.changed()
    }

    override fun backOut(list: ChecklistView, item: Item) {
        flush()
        val b = list.block
        b.items.remove(item)
        val at = note.blocks.indexOf(b)
        val words = Block.text(item.text)
        note.blocks.add(at, words)
        Buzz.buzz(this, Buzz.Kind.SOFT)
        settle(Focus(words.id, null, 0))
        events.changed()
    }

    /** Backspace at the start of some words: into the end of the list above, if there is one. */
    private fun backFrom(b: Block): Boolean {
        val i = note.blocks.indexOf(b)
        val above = note.blocks.getOrNull(i - 1) ?: return false
        if (above.kind != Block.LIST) {
            // Empty words under a canvas go, so the canvas is the last thing again.
            if (above.kind == Block.CANVAS && b.text.isEmpty() && i == note.blocks.size - 1) { note.blocks.removeAt(i); build(); events.changed(); return true }
            return false
        }
        flush()
        if (b.text.isEmpty()) { note.blocks.removeAt(i) }
        val lastItem = above.items.lastOrNull { !it.checked } ?: above.items.lastOrNull()
        settle(if (lastItem != null) Focus(above.id, lastItem.id, lastItem.text.length) else Focus(above.id))
        events.changed()
        return true
    }

    // ---- Canvases ----

    /**
     * A canvas at the cursor: after the line you're on (the words after it move below), or after the list
     * you're in. With [reuse], a canvas right there already is used instead (more photos go on it).
     */
    fun canvasHere(reuse: Boolean): Block {
        flush()
        val f = current()
        val b = f?.let { x -> note.blocks.firstOrNull { it.id == x.block } }
        val c = Block.canvas()
        when (b?.kind) {
            Block.TEXT -> {
                val i = note.blocks.indexOf(b)
                val t = b.text
                val o = f.at.coerceIn(0, t.length)
                if (t.isBlank()) {
                    note.blocks.getOrNull(i - 1)?.takeIf { reuse && it.kind == Block.CANVAS }?.let { return it }
                    note.blocks.add(i, c)
                } else {
                    val le = t.indexOf('\n', o).let { if (it < 0) t.length else it }
                    if (le >= t.length) {
                        note.blocks.getOrNull(i + 1)?.takeIf { reuse && it.kind == Block.CANVAS }?.let { return it }
                        note.blocks.add(i + 1, c)
                        if (i + 2 >= note.blocks.size) note.blocks.add(Block.text())
                    } else {
                        val rest = Block.text(t.substring(le + 1), cut(b.spans, le + 1, t.length))
                        val head = Block.text(t.substring(0, le), cut(b.spans, 0, le))
                        note.blocks[i] = head
                        note.blocks.add(i + 1, c)
                        note.blocks.add(i + 2, rest)
                    }
                }
            }
            Block.LIST -> {
                val i = note.blocks.indexOf(b)
                note.blocks.getOrNull(i + 1)?.takeIf { reuse && it.kind == Block.CANVAS }?.let { return it }
                note.blocks.add(i + 1, c)
            }
            else -> {
                if (reuse) note.blocks.lastOrNull { it.kind == Block.CANVAS }?.let { return it }
                val end = note.blocks.lastOrNull()
                if (end != null && end.kind == Block.TEXT && end.text.isBlank()) note.blocks.add(note.blocks.size - 1, c) else note.blocks.add(c)
            }
        }
        settle(null)
        return c
    }

    fun viewOf(b: Block): View? = views[b.id]

    /** Takes [b] out (a canvas left empty after drawing). */
    fun remove(b: Block) {
        note.blocks.remove(b)
        settle(null)
    }

    /**
     * Tidies the blocks after a change (words next to words join into one, empty lists go, there's always
     * something to type in) and lays the views out again, the cursor at [focus] (moved along if its block joined another).
     */
    private fun settle(focus: Focus?) {
        var f = focus
        note.blocks.removeAll { it.kind == Block.LIST && it.items.isEmpty() }
        var i = 1
        while (i < note.blocks.size) {
            val a = note.blocks[i - 1]
            val b = note.blocks[i]
            if (a.kind == Block.TEXT && b.kind == Block.TEXT) {
                val off = a.text.length + 1
                a.text = a.text + "\n" + b.text
                a.spans.addAll(b.spans.map { Span(it.start + off, it.end + off, it.kind) })
                note.blocks.removeAt(i)
                if (f != null && f.block == b.id) f = Focus(a.id, null, off + f.at)
                // The joined field shows the joined words.
                (views[a.id] as? NoteEdit)?.let { setText(it, a) }
                continue
            }
            i++
        }
        if (note.blocks.isEmpty()) note.blocks.add(Block.text())
        build(f)
    }

    // ---- From the canvases ----

    override fun changed() = events.changed()

    override fun picked(v: CanvasView, thing: Any?) {
        if (thing != null) for (o in views.values) if (o is CanvasView && o !== v) o.select(null)
        if (thing != null) host.hideKeyboard()
        events.picked(if (thing == null) null else v, thing)
    }

    override fun open(a: Attachment) = events.open(a)
    override fun editDrawing(v: CanvasView, k: Drawing) = events.editDrawing(v, k)
    override fun editCaption(v: CanvasView, k: Caption?, x: Float, y: Float) = events.editCaption(v, k, x, y)
    override fun lassoed(v: CanvasView, k: Drawing?) = events.lassoed(v, k)

    /** Lets go of any picked photo. */
    fun unpick() { for (o in views.values) (o as? CanvasView)?.select(null) }

    fun release() { for (o in views.values) (o as? CanvasView)?.release() }
}
