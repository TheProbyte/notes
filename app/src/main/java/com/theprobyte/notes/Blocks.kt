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
import android.widget.EditText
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
        /** Words being typed into a list's item (for suggestions); [text] empty when there's nothing to suggest for. */
        fun typingItem(list: ChecklistView, item: Item, edit: android.widget.EditText, text: String) {}
    }

    /** Where the cursor is: a block, and an item in it for a list, and how far in. */
    class Focus(val block: String, val item: String? = null, val at: Int = 0)

    private val d = resources.displayMetrics.density
    private val views = HashMap<String, View>()
    /** Under words that link to YouTube videos: their cards (by the words' block). */
    private val strips = HashMap<String, VideoStrip>()
    private var setting = false
    /** Where the cursor was last, kept while the keyboard is away (a menu open, say). */
    var last: Focus? = null
        private set

    init {
        orientation = VERTICAL
        // A picked photo's frame and corners reach a little past its canvas.
        clipChildren = false
        // A note ending in a list (or a divider, or a heading) opens with a line under it to carry on writing in.
        if (!readOnly) note.blocks.lastOrNull()?.let { e ->
            if (e.kind == Block.LIST || e.kind == Block.RULE || (e.kind == Block.TEXT && e.style != Block.PLAIN)) note.blocks.add(Block.text())
        }
        build()
    }

    // ---- Views for the blocks ----

    /** Lays out a view per block, reusing the ones that stay (so the keyboard stays put), then puts the cursor at [focus]. */
    fun build(focus: Focus? = null) {
        val want = ArrayList<View>()
        for (b in note.blocks) {
            want.add(views[b.id] ?: make(b).also { views[b.id] = it })
            videos(b)?.let { want.add(it) }
        }
        val ids = note.blocks.map { it.id }.toHashSet()
        for (id in views.keys.toList()) if (id !in ids) views.remove(id)?.let { v -> (v as? CanvasView)?.release() }
        for (id in strips.keys.toList()) if (id !in ids) strips.remove(id)?.release()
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
            (v as? ChecklistView)?.let { l -> l.build(); for (e in l.edits()) marks(e) }
            if (v is NoteEdit) {
                val only = note.blocks.count { it.kind == Block.TEXT || it.kind == Block.LIST } == 1
                val afterList = i == note.blocks.size - 1 && i > 0 && note.blocks[i - 1].kind != Block.TEXT
                v.hint = when {
                    b.style == Block.H1 || b.style == Block.H2 -> "Heading"
                    b.style == Block.QUOTE -> "Quote"
                    only || i == 0 -> "Note"
                    // Under a list (or a divider), a faint line says the words carry on here.
                    afterList -> "Keep writing"
                    else -> ""
                }
                v.minHeight = if (only && b === note.blocks.lastOrNull { it.kind == Block.TEXT }) (160 * d).toInt() else if (afterList) (48 * d).toInt() else 0
            }
            strips[b.id]?.let { (it.layoutParams as LayoutParams).apply { topMargin = (10 * d).toInt(); bottomMargin = (4 * d).toInt() } }
        }
        requestLayout()
        if (focus != null) post { put(focus) }
    }

    private fun make(b: Block): View = when (b.kind) {
        Block.TEXT -> words(b)
        Block.LIST -> ChecklistView(context, b, host, readOnly, { events.changed() }, this).also { v ->
            if (!readOnly) {
                // Links, numbers, places and times in an item: marked as in words, and offered above the dock.
                v.onTyped = { e -> markSoon(e) }
                v.onSelection = { e, a, z -> if (e.hasFocus()) events.selection(e, a, z) }
            }
        }
        Block.RULE -> RuleView(context)
        else -> CanvasView(context, note, b, readOnly, this)
    }

    /** Throws away every view and makes them again (after undo). */
    fun reset(focus: Focus? = null) {
        // Videos stay where they are (one playing goes on), unless their link went with the undo.
        for (i in childCount - 1 downTo 0) if (getChildAt(i) !is VideoStrip) removeViewAt(i)
        for (v in views.values) (v as? CanvasView)?.release()
        views.clear()
        build(focus)
    }

    private fun words(b: Block): NoteEdit {
        val e = NoteEdit(context)
        noteField(e, "", 17f, multiline = true)
        e.gravity = Gravity.TOP or Gravity.START
        look(e, b)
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
        val marker = Runnable { marks(e) }
        val videoLater = Runnable { videosNow(b) }
        e.addTextChangedListener(object : TextWatcher {
            var at = 0
            var n = 0
            override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, x: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, c: Int, x: Int) { at = a; n = x }
            override fun afterTextChanged(s: Editable?) {
                if (setting) return
                b.text = s?.toString().orEmpty()
                events.changed()
                e.removeCallbacks(marker)
                e.postDelayed(marker, 350)
                // A pasted link shows its video at once; one typed, once typing pauses (not half-typed).
                e.removeCallbacks(videoLater)
                if (n > 1) videosNow(b) else if (strips.containsKey(b.id) || b.text.contains("youtu", ignoreCase = true)) e.postDelayed(videoLater, 350)
                // Typed shortcuts, and Enter out of a heading or a quote: once the field has finished changing.
                val t = b.text
                if (n == 1 && b.style == Block.PLAIN) { val end = at + 1; shortcutAt(t, at)?.let { (start, kind) -> post { shortcut(b, start, end, kind) } } }
                // A line ending in "=" works itself out: "12.50 + 8 =" gets " 20.50".
                if (n == 1 && at in t.indices && t[at] == '=' && (at == t.length - 1 || t[at + 1] == '\n')) {
                    val ls = if (at == 0) 0 else t.lastIndexOf('\n', at - 1) + 1
                    // [at] is the watcher's, and the insert below moves it: the place is kept first.
                    val eq = at
                    Calc.answer(t.substring(ls, eq))?.let { ans ->
                        post { if (e.text.toString() == t) { e.text.insert(eq + 1, " $ans"); e.setSelection((eq + 2 + ans.length).coerceAtMost(e.text.length)); Buzz.buzz(e, Buzz.Kind.SOFT) } }
                    }
                }
                if (n >= 1 && b.style != Block.PLAIN) { val nl = t.indexOf('\n', at); if (nl in at until at + n) post { enterIn(b, nl) } }
            }
        })
        // Backspace at the very start: a heading or quote turns back into words; under a list, back into its last item.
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

    /** How a block of words looks: a heading big, a quote set in with a bar beside it. */
    private fun look(e: NoteEdit, b: Block) {
        val (sp, face, spacing) = when (b.style) {
            Block.H1 -> Triple(25f, Fonts.display, 1.08f)
            Block.H2 -> Triple(20f, Fonts.bodyBold, 1.12f)
            else -> Triple(17f, Fonts.body, 1.22f)
        }
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)
        e.typeface = face
        e.setLineSpacing(0f, spacing)
        e.bar = b.style == Block.QUOTE
        e.setTextColor(if (b.style == Block.QUOTE) Retro.blend(Retro.INK, Retro.DIM, 0.35f) else Retro.INK)
        e.setPadding(if (e.bar) (16 * d).toInt() else 0, if (b.style == Block.H1) (6 * d).toInt() else 0, 0, 0)
    }

    // ---- Typed shortcuts ----

    /**
     * What the line typed so far turns into, if it's a shortcut: "- " or "[] " a list, "# " and "## " headings,
     * "> " a quote, "---" a divider. Only at the start of a line, with [at] the letter just typed.
     */
    private fun shortcutAt(t: String, at: Int): Pair<Int, Int>? {
        if (at !in t.indices) return null
        val ls = if (at == 0) 0 else t.lastIndexOf('\n', at - 1) + 1
        return when (t.substring(ls, at + 1)) {
            "- ", "* ", "[] ", "[ ] " -> ls to CUT_LIST
            "1. ", "1) " -> ls to CUT_NUMBERED
            "# " -> ls to Block.H1
            "## " -> ls to Block.H2
            "> " -> ls to Block.QUOTE
            "---" -> ls to CUT_RULE
            else -> null
        }
    }

    /** Turns the line starting at [ls] of [b] into a list, a heading, a quote or a divider (its shortcut, up to [end], taken off). */
    private fun shortcut(b: Block, ls: Int, end: Int, kind: Int) {
        if (b !in note.blocks) return
        flush()
        val t = b.text
        if (end > t.length || ls > end) return
        val le = t.indexOf('\n', end).let { if (it < 0) t.length else it }
        val line = t.substring(end, le)
        val out = ArrayList<Block>()
        if (ls > 0) out.add(Block.text(t.substring(0, ls - 1), cut(b.spans, 0, ls - 1)))
        val tail = if (le < t.length) Block.text(t.substring(le + 1), cut(b.spans, le + 1, t.length)) else null
        val focus: Focus
        when (kind) {
            CUT_LIST, CUT_NUMBERED -> {
                val item = Item(text = line)
                val l = Block.list(listOf(item)).also { it.numbered = kind == CUT_NUMBERED }
                out.add(l)
                tail?.let { out.add(it) }
                focus = Focus(l.id, item.id, 0)
            }
            CUT_RULE -> {
                out.add(Block.rule())
                // What was after the dashes carries on under the divider.
                val after = Block.text(line + (tail?.let { "\n" + it.text } ?: ""))
                out.add(after)
                focus = Focus(after.id, null, 0)
            }
            else -> {
                val h = Block.styled(kind, line).also { it.spans = cut(b.spans, end, le).toMutableList() }
                out.add(h)
                tail?.let { out.add(it) }
                focus = Focus(h.id, null, 0)
            }
        }
        val i = note.blocks.indexOf(b)
        note.blocks.removeAt(i)
        note.blocks.addAll(i, out)
        Buzz.buzz(this, Buzz.Kind.SOFT)
        settle(focus)
        events.changed()
    }

    /**
     * Enter in a heading: the words go on below it. In a quote, Enter starts a new line of the quote, and
     * Enter on an empty line ends it.
     */
    private fun enterIn(b: Block, nl: Int) {
        if (b !in note.blocks) return
        flush()
        val t = b.text
        if (nl !in t.indices || t[nl] != '\n') return
        val keep: String
        val rest: String
        if (b.style == Block.QUOTE) {
            val emptyLine = nl == 0 || t[nl - 1] == '\n'
            if (!emptyLine) return
            keep = t.substring(0, (nl - 1).coerceAtLeast(0))
            rest = t.substring(nl + 1)
        } else {
            keep = t.substring(0, nl)
            rest = t.substring(nl + 1)
        }
        val words = Block.text(rest, cut(b.spans, nl + 1, t.length))
        val i = note.blocks.indexOf(b)
        b.spans = cut(b.spans, 0, keep.length).toMutableList()
        b.text = keep
        (views[b.id] as? NoteEdit)?.let { setText(it, b) }
        // An empty quote simply goes; otherwise the words follow it.
        val gone = keep.isEmpty() && b.style == Block.QUOTE
        if (gone) note.blocks.removeAt(i)
        note.blocks.add(if (gone) i else i + 1, words)
        settle(Focus(words.id, null, 0))
        events.changed()
    }

    private fun setText(e: NoteEdit, b: Block) {
        setting = true
        val t = SpannableStringBuilder(b.text)
        Format.apply(t, b.spans)
        e.setText(t)
        marks(e)
        setting = false
    }

    // ---- Videos ----

    /**
     * [b]'s videos: a card under its words for each YouTube video they link to (3 at most), made, changed or
     * taken away to match. Null when there are none. Never for a note still sealed.
     */
    private fun videos(b: Block): VideoStrip? {
        val found = if (b.kind == Block.TEXT && note.sealed == null) YouTube.find(b.text).take(3) else emptyList()
        if (found.isEmpty()) { strips.remove(b.id)?.let { it.release(); Ui.detach(it) }; return null }
        return strips.getOrPut(b.id) { VideoStrip(context, host) }.also { it.show(found, b.text) }
    }

    /** As the words change: their videos come and go right under them, nothing else moves. */
    private fun videosNow(b: Block) {
        if (b !in note.blocks) return
        val e = views[b.id] ?: return
        val s = videos(b) ?: return
        if (s.parent === this) return
        Ui.detach(s)
        addView(s, indexOfChild(e) + 1, Ui.lp(top = (10 * d).toInt(), bottom = (4 * d).toInt()))
    }

    // ---- Things to act on: links, numbers, places, times ----

    /** A web address, a number or a place, in teal and underlined; a time, in mustard. Shown only, never kept. */
    private class LinkMark(val kind: Int) : android.text.style.CharacterStyle(), android.text.style.UpdateAppearance {
        override fun updateDrawState(tp: android.text.TextPaint) {
            tp.color = if (kind == Smart.WHEN) Retro.blend(Retro.INK, Retro.MUSTARD, 0.6f) else Retro.blend(Retro.INK, Retro.TEAL, 0.65f)
            tp.isUnderlineText = kind != Smart.WHEN
        }
    }

    private var marking: EditText? = null
    private val markLater = Runnable { marking?.let { marks(it) } }

    /** An item's marks, once typing pauses (another item's at once, if it was waiting). */
    private fun markSoon(e: EditText) {
        val was = marking
        if (was != null && was !== e) marks(was)
        marking = e
        removeCallbacks(markLater)
        postDelayed(markLater, 350)
    }

    private fun marks(e: EditText) {
        val t = e.text ?: return
        for (m in t.getSpans(0, t.length, LinkMark::class.java)) t.removeSpan(m)
        for (f in Smart.find(t.toString())) t.setSpan(LinkMark(f.kind), f.start, f.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** What's at [pos] in [e]'s words that could be opened, called or set as a reminder. */
    fun smartAt(e: EditText, pos: Int): Smart.Found? = Smart.find(e.text.toString()).firstOrNull { pos in it.start..it.end }

    // ---- Finding words ----

    /** One place the words were found: in a block (and an item of a list), from [start] to [end]. */
    class Hit(val block: String, val item: String?, val start: Int, val end: Int)

    private class FindMark(color: Int) : android.text.style.BackgroundColorSpan(color)

    /**
     * Everywhere [q] is in the note's words and lists, in order: the whole of it as typed (accents and case
     * forgiven), or where it isn't there whole, each of its words.
     */
    fun find(q: String): List<Hit> {
        if (q.isBlank()) return emptyList()
        flush()
        val out = ArrayList<Hit>()
        for (b in note.blocks) when (b.kind) {
            Block.TEXT -> for (s in Search.spots(b.text, q)) out.add(Hit(b.id, null, s[0], s[1]))
            Block.LIST -> for (item in b.items) for (s in Search.spots(item.text, q)) out.add(Hit(b.id, item.id, s[0], s[1]))
        }
        return out
    }

    private fun fieldOf(h: Hit): EditText? = when (val v = views[h.block]) {
        is NoteEdit -> v
        is ChecklistView -> h.item?.let { v.editOf(it) }
        else -> null
    }

    /** Lights every hit faintly and the [at]th one brightly, and scrolls it into sight. */
    fun showFind(hits: List<Hit>, at: Int) {
        clearFind()
        for ((i, h) in hits.withIndex()) {
            val t = fieldOf(h)?.text ?: continue
            if (h.end > t.length) continue
            t.setSpan(FindMark(Retro.withAlpha(Retro.MUSTARD, if (i == at) 0.8f else 0.28f)), h.start, h.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val h = hits.getOrNull(at) ?: return
        val e = fieldOf(h) ?: return
        e.post {
            val l = e.layout ?: return@post
            val line = l.getLineForOffset(h.start.coerceAtMost(e.text.length))
            val r = android.graphics.Rect(0, e.paddingTop + l.getLineTop(line), e.width, e.paddingTop + l.getLineBottom(line))
            e.requestRectangleOnScreen(r, false)
        }
    }

    fun clearFind() {
        fun strip(t: android.text.Editable?) { if (t != null) for (m in t.getSpans(0, t.length, FindMark::class.java)) t.removeSpan(m) }
        for (v in views.values) when (v) {
            is NoteEdit -> strip(v.text)
            is ChecklistView -> for (e in v.edits()) strip(e.text)
        }
    }

    /** Puts the cursor back where it was when you last left the note, without bringing up the keyboard. */
    fun rest(f: Focus) {
        val e = when (val v = views[f.block]) {
            is NoteEdit -> v
            is ChecklistView -> f.item?.let { v.editOf(it) }
            else -> null
        } ?: return
        e.requestFocus()
        e.setSelection(f.at.coerceIn(0, e.text.length))
        last = f
    }

    /** The cursor put at [f] without the keyboard, and scrolled into sight (words on a canvas: the canvas). */
    fun land(f: Focus) {
        val v = views[f.block] ?: return
        val e = when (v) {
            is NoteEdit -> v
            is ChecklistView -> f.item?.let { v.editOf(it) }
            else -> null
        }
        if (e == null) { v.post { v.requestRectangleOnScreen(android.graphics.Rect(0, 0, v.width, v.height), false) }; return }
        rest(f)
        e.post {
            val l = e.layout ?: return@post
            val line = l.getLineForOffset(f.at.coerceIn(0, e.text.length))
            e.requestRectangleOnScreen(android.graphics.Rect(0, e.paddingTop + l.getLineTop(line), e.width, e.paddingTop + l.getLineBottom(line)), false)
        }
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
        val b = note.blocks.firstOrNull { it.kind == Block.TEXT || it.kind == Block.LIST }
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

    override fun moveOut(list: ChecklistView, item: Item, rawY: Float): Boolean {
        val at = IntArray(2)
        for (b in note.blocks) {
            if (b.kind != Block.LIST || b === list.block) continue
            val v = views[b.id] as? ChecklistView ?: continue
            v.getLocationOnScreen(at)
            if (rawY < at[1] - 20 * d || rawY > at[1] + v.height + 20 * d) continue
            flush()
            list.block.items.remove(item)
            item.indent = 0
            b.items.add(v.indexAt(rawY).coerceIn(0, b.items.size), item)
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            list.build()
            v.build()
            settle(null)
            events.changed()
            return true
        }
        return false
    }

    /** Backspace at the start of some words: into the end of the list above, if there is one. */
    private fun backFrom(b: Block): Boolean {
        val i = note.blocks.indexOf(b)
        if (i < 0) return false
        // A heading or a quote: back to plain words (joining any words above).
        if (b.style != Block.PLAIN) {
            flush()
            b.style = Block.PLAIN
            (views[b.id] as? NoteEdit)?.let { look(it, b) }
            Buzz.buzz(this, Buzz.Kind.SOFT)
            settle(Focus(b.id, null, 0))
            events.changed()
            return true
        }
        val above = note.blocks.getOrNull(i - 1) ?: return false
        // Under a divider: the divider goes.
        if (above.kind == Block.RULE) {
            flush()
            note.blocks.removeAt(i - 1)
            Buzz.buzz(this, Buzz.Kind.SOFT)
            settle(Focus(b.id, null, 0))
            events.changed()
            return true
        }
        // Under a heading or a quote: the first line joins it.
        if (above.kind == Block.TEXT && above.style != Block.PLAIN) {
            flush()
            val t = b.text
            val nl = t.indexOf('\n').let { if (it < 0) t.length else it }
            val off = above.text.length
            above.text = above.text + t.substring(0, nl)
            above.spans.addAll(cut(b.spans, 0, nl).map { Span(it.start + off, it.end + off, it.kind) })
            (views[above.id] as? NoteEdit)?.let { setText(it, above) }
            if (nl >= t.length) note.blocks.removeAt(i)
            else { b.text = t.substring(nl + 1); b.spans = cut(b.spans, nl + 1, t.length).toMutableList(); (views[b.id] as? NoteEdit)?.let { setText(it, b) } }
            settle(Focus(above.id, null, off))
            events.changed()
            return true
        }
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
                        val rest = Block.text(t.substring(le + 1), cut(b.spans, le + 1, t.length)).also { it.style = b.style }
                        val head = Block.text(t.substring(0, le), cut(b.spans, 0, le)).also { it.style = b.style }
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

    /** The list the cursor is in, if it's in one. */
    fun listHere(): Block? = current()?.let { f -> note.blocks.firstOrNull { it.id == f.block && it.kind == Block.LIST } }

    /** Done with the list: the cursor goes to the words under it (a fresh line if there are none). */
    fun endList() {
        val l = listHere() ?: return
        flush()
        val i = note.blocks.indexOf(l)
        val next = note.blocks.getOrNull(i + 1)
        if (next != null && next.kind == Block.TEXT && next.style == Block.PLAIN && next.text.isBlank()) { put(Focus(next.id, null, 0)); return }
        val t = Block.text()
        note.blocks.add(i + 1, t)
        Buzz.buzz(this, Buzz.Kind.SOFT)
        settle(Focus(t.id, null, 0))
        events.changed()
    }

    /** Every item of the list the cursor is in (or [b]) unticked; false if none were ticked. */
    fun untickAll(b: Block? = listHere()): Boolean {
        val l = b ?: return false
        if (l.items.none { it.checked }) return false
        for (it in l.items) it.checked = false
        (views[l.id] as? ChecklistView)?.let { v -> v.syncAll(); v.build() }
        events.changed()
        return true
    }

    /** Every item of [l] ticked; what each was, for undo (null if all were ticked already). */
    fun tickAll(l: Block): List<Boolean>? {
        if (l.items.all { it.checked }) return null
        val was = l.items.map { it.checked }
        for (it in l.items) it.checked = true
        (views[l.id] as? ChecklistView)?.let { v -> v.syncAll(); v.build() }
        events.changed()
        return was
    }

    /** Takes the ticked items out of [l]; what it held before, for undo (null if none were ticked). */
    fun removeTicked(l: Block): List<Item>? {
        if (l.items.none { it.checked }) return null
        val was = l.items.toList()
        l.items.removeAll { it.checked }
        if (l.items.isEmpty()) l.items.add(Item())
        (views[l.id] as? ChecklistView)?.build()
        events.changed()
        return was
    }

    /** Puts [l]'s items back as they were (undo). */
    fun restoreItems(l: Block, items: List<Item>, checks: List<Boolean>? = null) {
        l.items = items.toMutableList()
        if (checks != null) for ((i, x) in l.items.withIndex()) x.checked = checks.getOrElse(i) { x.checked }
        (views[l.id] as? ChecklistView)?.let { v -> v.syncAll(); v.build() }
        events.changed()
    }

    /** Counts [l]'s items 1, 2, 3 (or goes back to circles). */
    fun setNumbered(l: Block, on: Boolean) {
        l.numbered = on
        (views[l.id] as? ChecklistView)?.let { v -> v.syncAll(); v.build() }
        events.changed()
    }

    override fun typing(list: ChecklistView, item: Item, edit: android.widget.EditText, text: String) = events.typingItem(list, item, edit, text)

    /** A view's block, if [v] is (or is inside) one of them. */
    fun blockOf(v: View?): Block? {
        var x: View? = v
        while (x != null && x !== this) {
            val p = x.parent as? View
            if (p === this) return note.blocks.firstOrNull { views[it.id] === x }
            x = p
        }
        return null
    }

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
            // Words join words, but a heading stays its own line (quotes join quotes).
            if (a.kind == Block.TEXT && b.kind == Block.TEXT && a.style == b.style && a.style != Block.H1 && a.style != Block.H2) {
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
        // A list or a divider at the end always has a line under it to carry on writing in.
        val end = note.blocks.last()
        if (end.kind == Block.LIST || end.kind == Block.RULE || (end.kind == Block.TEXT && end.style != Block.PLAIN)) note.blocks.add(Block.text())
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

    fun release() {
        for (o in views.values) (o as? CanvasView)?.release()
        for (s in strips.values) s.release()
    }

    private companion object {
        const val CUT_LIST = 100
        const val CUT_RULE = 101
        const val CUT_NUMBERED = 102
    }
}
