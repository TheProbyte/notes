package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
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
        /** A voice note taken out (the pill can bring it back). */
        fun removeVoice(a: Attachment) {}
        /** A voice note to be written out. */
        fun writeOut(a: Attachment) {}
        /** Photos, drawings, videos or voice notes that were among the blocks went onto the page (see absorb). */
        fun absorbed() {}
        /** Rows of [list] were picked, or let go. */
        fun rows(list: ChecklistView) {}
    }

    /** Where the cursor is: a block, and an item in it for a list, and how far in. */
    class Focus(val block: String, val item: String? = null, val at: Int = 0)

    private val d = resources.displayMetrics.density
    private val views = HashMap<String, View>()
    private var setting = false
    /**
     * The page over the words (see [PageLayer]): photos, drawings, videos and voice notes, each where it was
     * put, free of the lines. NoteScreen lays it over this editor.
     */
    val page: PageLayer = PageLayer(ctx, host, note, readOnly, this, object : PageLayer.Hooks {
        override fun changed() = events.changed()
        override fun removeVoice(a: Attachment) = events.removeVoice(a)
        override fun writeOut(a: Attachment) = events.writeOut(a)
        override fun picking() { this@BlockEditor.page.canvas.select(null); host.hideKeyboard() }
        override fun wordsEnd(): Int = contentEnd()
    })
    // The words' flow (see onLayout): where they ended at the last layout, where a change since began
    // (pixels down), and from where things moved by it glide; where the cursor was at the last layout.
    private var flowEnd = -1
    private var flowWidth = 0
    private var editAt = -1f
    private var editTime = 0L
    private var editGlide = Float.MAX_VALUE
    private var caretMid = -1f
    private var caretGlide = Float.MAX_VALUE
    /** The page was put back with the words (undo) or already moved for them: the next layout leaves it. */
    private var quiet = false
    /** Run once the room made by [room] is laid out. */
    private val afterRoom = ArrayList<Runnable>()
    /** Parts just made from a line of words, and where that line was (pixels down): they glide from there (see onLayout). */
    private val born = HashMap<String, Float>()
    /** The words given empty lines by a tap below them (see tapBelow). */
    private var padded: String? = null
    // Where each part sat at the last layout: when one grows (a new line), comes or goes, the ones under it
    // glide to their new places, and a new one rises in (declared above init: build lays out there).
    private val tops = HashMap<View, Int>()
    private val glides = HashMap<View, Motion.Runner>()
    private var laidOnce = false
    /** Where the cursor was last, kept while the keyboard is away (a menu open, say). */
    var last: Focus? = null
        private set
    /** For screenshots: as if the words were never tapped. */
    fun demoForget() { last = null }

    init {
        orientation = VERTICAL
        // A picked photo's frame and corners reach a little past its canvas.
        clipChildren = false
        // YouTube links written before (or shared in) are videos where they were.
        if (!readOnly && note.sealed == null) for (b in note.blocks.toList()) if (b.kind == Block.TEXT) split(b, -1, true)?.let { (out, _) ->
            val i = note.blocks.indexOf(b)
            note.blocks.removeAt(i)
            note.blocks.addAll(i, out)
        }
        // Each voice note in its place (older notes kept them all under everything).
        if (note.sealed == null) note.tidyVoices()
        // A note ending in a list (or a divider, a heading or a video) opens with a line under it to carry on writing in.
        if (!readOnly) note.blocks.lastOrNull()?.let { e ->
            if (e.kind == Block.LIST || e.kind == Block.RULE || e.kind == Block.VIDEO || e.kind == Block.VOICE || (e.kind == Block.TEXT && e.style != Block.PLAIN)) note.blocks.add(Block.text())
        }
        build()
    }

    // ---- Views for the blocks ----

    /** Lays out a view per block, reusing the ones that stay (so the keyboard stays put), then puts the cursor at [focus]. */
    fun build(focus: Focus? = null) {
        val want = ArrayList<View>()
        for (b in note.blocks) want.add(views[b.id] ?: make(b).also { views[b.id] = it })
        val ids = note.blocks.map { it.id }.toHashSet()
        for (id in views.keys.toList()) if (id !in ids) views.remove(id)?.let { v -> forget(v) }
        // The part the cursor is in stays until the cursor has its new place (gone first, the cursor would
        // jump up to the title for a moment).
        var holding: View? = null
        for (i in childCount - 1 downTo 0) {
            val v = getChildAt(i)
            if (v in want) continue
            if (focus != null && holding == null && v.hasFocus()) { holding = v; continue }
            gone(v)
        }
        for ((i, v) in want.withIndex()) {
            if (getChildAt(i) === v) continue
            Ui.detach(v)
            addView(v, i, Ui.lp())
        }
        for ((i, b) in note.blocks.withIndex()) {
            val v = views[b.id] ?: continue
            // Room between parts, but none between words and words.
            val roomy = b.kind == Block.CANVAS || b.kind == Block.VIDEO || b.kind == Block.VOICE || i > 0 && note.blocks[i - 1].kind.let { it == Block.CANVAS || it == Block.VIDEO || it == Block.VOICE }
            (v.layoutParams as LayoutParams).topMargin = if (i == 0) 0 else ((if (roomy) 14 else 6) * d).toInt()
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
        }
        // Straight to its new place when it can, so it never passes anywhere else on the way.
        val placed = focus != null && isAttachedToWindow && laidOnce && run { put(focus); views[focus.block]?.hasFocus() == true }
        holding?.let { gone(it) }
        requestLayout()
        if (focus != null && !placed) post { put(focus) }
    }

    /** A part that's gone fades where it was, as the rest glides up. */
    private fun gone(v: View) {
        if (v.parent !== this) return
        if (laidOnce && v !is Spot) Motion.fadeAway(this, v) else removeView(v)
    }

    private fun make(b: Block): View = when (b.kind) {
        Block.TEXT -> words(b)
        Block.LIST -> ChecklistView(context, b, host, readOnly, { events.changed() }, this).also { v ->
            if (!readOnly) {
                // Links, numbers, places and times in an item: marked as in words, and offered above the dock.
                v.onTyped = { e -> markSoon(e) }
                v.onSelection = { e, a, z -> if (e.hasFocus()) events.selection(e, a, z) }
                v.onRows = { l -> events.rows(l) }
            }
        }
        Block.RULE -> RuleView(context)
        // Photos, drawings, videos and voice notes go onto the page (see absorb): only their room shows, for a moment.
        else -> Spot(context, b)
    }

    /** A view going for good: a canvas forgets its photos, a video stops. */
    private fun forget(v: View) {
        (v as? CanvasView)?.release()
    }

    /** Throws away every view and makes them again (after undo). */
    fun reset(focus: Focus? = null) {
        removeAllViews()
        for (v in views.values) forget(v)
        views.clear()
        // The page comes back with the words: nothing on it is moved for them.
        quiet = true
        page.sync()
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
        e.setOnFocusChangeListener { _, has ->
            if (has) last = Focus(b.id, null, e.selectionStart)
            // Lines opened by a tap under everything and left empty go again.
            else if (padded == b.id) {
                padded = null
                val t = e.text
                var end = t.length
                while (end > 0 && t[end - 1] == '\n') end--
                // Only empty lines at the end go: nothing on the page moves for them.
                if (end < t.length && end > 0) { t.delete(end, t.length); quiet = true }
            }
            // Leaving words with a YouTube link in them: it becomes the video.
            if (!has && b.text.contains("youtu", ignoreCase = true)) post { lift(b, all = true) }
        }
        val marker = Runnable { marks(e) }
        val liftLater = Runnable { lift(b, all = false) }
        e.addTextChangedListener(object : TextWatcher {
            var at = 0
            var n = 0
            override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, x: Int) { if (!setting) editing(e, a) }
            override fun onTextChanged(s: CharSequence?, a: Int, c: Int, x: Int) { at = a; n = x }
            override fun afterTextChanged(s: Editable?) {
                if (setting) return
                b.text = s?.toString().orEmpty()
                events.changed()
                e.removeCallbacks(marker)
                e.postDelayed(marker, 350)
                // A pasted YouTube link becomes the video at once; one typed, once typing moves on from it.
                e.removeCallbacks(liftLater)
                if (b.text.contains("youtu", ignoreCase = true)) { if (n > 1) post { lift(b, all = true) } else e.postDelayed(liftLater, 600) }
                // Typed shortcuts, and Enter out of a heading or a quote: once the field has finished changing.
                val t = b.text
                if (n == 1 && b.style == Block.PLAIN) { val end = at + 1; shortcutAt(t, at)?.let { (start, kind) -> post { shortcut(b, start, end, kind) } } }
                // A line ending in "=" works itself out: "12.50 + 8 =" gets " 20.50".
                if (n == 1 && at in t.indices && t[at] == '=' && (at == t.length - 1 || t[at + 1] == '\n')) {
                    val ls = if (at == 0) 0 else t.lastIndexOf('\n', at - 1) + 1
                    // [at] is the watcher's, and the insert below moves it: the place is kept first.
                    val eq = at
                    t.substring(ls, eq).let { Calc.answer(it) ?: Answers.inLine(it, loose = true) }?.let { ans ->
                        post { if (e.text.toString() == t) { e.text.insert(eq + 1, " $ans"); e.setSelection((eq + 2 + ans.length).coerceAtMost(e.text.length)); Buzz.buzz(e, Buzz.Kind.SOFT) } }
                    }
                }
                if (n >= 1 && b.style != Block.PLAIN) { val nl = t.indexOf('\n', at); if (nl in at until at + n) post { enterIn(b, nl) } }
            }
        })
        // A tap in the empty room under the last words: lines down to where it was, as in a paper notebook.
        var tapX = 0f
        var tapY = 0f
        val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        e.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { tapX = ev.x; tapY = ev.y }
                MotionEvent.ACTION_UP -> {
                    val l = e.layout
                    if (l != null && b === note.blocks.lastOrNull() && kotlin.math.hypot(ev.x - tapX, ev.y - tapY) < slop &&
                        ev.y > e.compoundPaddingTop + l.height + e.lineHeight * 0.6f) {
                        val at = e.top + ev.y
                        post { tapBelow(at) }
                    }
                }
            }
            false
        }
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
        val lineY = lineTop(b, ls)
        val tailY = lineTop(b, le + 1)
        // The words above stay in their own field (it only gets shorter), so nothing above blinks.
        if (ls > 0) out.add(keepHead(b, ls - 1))
        val tail = if (le < t.length) Block.text(t.substring(le + 1), cut(b.spans, le + 1, t.length)).also { bear(it, tailY) } else null
        val focus: Focus
        when (kind) {
            CUT_LIST, CUT_NUMBERED -> {
                val item = Item(text = line)
                val l = Block.list(listOf(item)).also { it.numbered = kind == CUT_NUMBERED }
                bear(l, lineY)
                out.add(l)
                tail?.let { out.add(it) }
                focus = Focus(l.id, item.id, 0)
            }
            CUT_RULE -> {
                out.add(Block.rule().also { bear(it, lineY) })
                // What was after the dashes carries on under the divider.
                val after = Block.text(line + (tail?.let { "\n" + it.text } ?: "")).also { bear(it, lineY) }
                out.add(after)
                focus = Focus(after.id, null, 0)
            }
            else -> {
                val h = Block.styled(kind, line).also { it.spans = cut(b.spans, end, le).toMutableList(); bear(it, lineY) }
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
     * [b]'s words cut where they link to YouTube: the words, and a video for each link, in order. [cur]
     * is the cursor in them (-1: not there); a link it's right at the end of is still being typed and
     * waits, unless [all]. The first words keep [b] (and its field). Null if there's nothing to cut.
     */
    private fun split(b: Block, cur: Int, all: Boolean): Pair<List<Block>, Focus?>? {
        if (b.kind != Block.TEXT || note.sealed != null) return null
        val t = b.text
        val ps = YouTube.pieces(t) { c -> all || cur != c.range.last + 1 }
        if (ps.isEmpty()) return null
        val spans = ArrayList(b.spans)
        val out = ArrayList<Block>()
        var focus: Focus? = null
        var kept = false
        for (p in ps) when (p) {
            is YouTube.Piece.Words -> {
                val words = t.substring(p.start, p.end)
                val part = cut(spans, p.start, p.end)
                val nb = if (!kept) b.also { it.text = words; it.spans = part.toMutableList(); kept = true }
                    else Block.text(words, part).also { it.style = b.style }
                if (cur in p.start..p.end) focus = Focus(nb.id, null, cur - p.start)
                out.add(nb)
            }
            is YouTube.Piece.Link -> out.add(Block.video(t.substring(p.clip.range.first, p.clip.range.last + 1)))
        }
        // The cursor was on a link (or after the last): it carries on in a line under the video.
        if (cur >= 0 && focus == null) {
            val end = out.last()
            focus = if (end.kind == Block.TEXT) Focus(end.id, null, end.text.length) else Block.text().also { out.add(it) }.let { Focus(it.id) }
        }
        return out to focus
    }

    /** Where the line at [at] in [b]'s field starts (pixels down this view), or NaN. */
    private fun lineTop(b: Block, at: Int): Float {
        val e = views[b.id] as? NoteEdit ?: return Float.NaN
        val l = e.layout ?: return Float.NaN
        return (e.top + e.compoundPaddingTop + l.getLineTop(l.getLineForOffset(at.coerceIn(0, e.text.length)))).toFloat()
    }

    /** [nb] is made from a line that showed at [y]: it glides from there. */
    private fun bear(nb: Block, y: Float) { if (!y.isNaN()) born[nb.id] = y }

    /** [b] keeps only its words before [end], in the same field. */
    private fun keepHead(b: Block, end: Int): Block {
        b.spans = cut(b.spans, 0, end).toMutableList()
        b.text = b.text.substring(0, end)
        (views[b.id] as? NoteEdit)?.let { setText(it, b) }
        return b
    }

    /** [b]'s YouTube links become videos where they are (see [split]). */
    private fun lift(b: Block, all: Boolean) {
        if (readOnly || b !in note.blocks) return
        val e = views[b.id] as? NoteEdit
        val cur = if (e != null && e.hasFocus()) e.selectionStart else -1
        val (out, focus) = split(b, cur, all) ?: return
        val i = note.blocks.indexOf(b)
        note.blocks.removeAt(i)
        note.blocks.addAll(i, out)
        if (b in out) e?.let { setText(it, b) }
        Buzz.buzz(this, Buzz.Kind.SOFT)
        settle(focus)
        events.changed()
    }

    // ---- The page ----

    /**
     * Where a photo, drawing, video or voice note among the blocks shows, until it goes onto the page
     * (see [absorb], before it's ever drawn): just its height, so it lands where it was.
     */
    @SuppressLint("ViewConstructor")
    private inner class Spot(ctx: Context, val b: Block) : View(ctx) {
        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val w = MeasureSpec.getSize(wSpec)
            val h = when (b.kind) {
                Block.CANVAS -> if (b.isBlank) 0 else ((Arrange.bottom(b, note) + 0.01f) * w).toInt()
                Block.VIDEO -> (w * b.w * 9f / 16f).toInt()
                Block.VOICE -> page.heightOf(b, w)
                else -> 0
            }
            setMeasuredDimension(w, h)
        }
    }

    private fun floaty(b: Block) = b.kind == Block.CANVAS || b.kind == Block.VIDEO || b.kind == Block.VOICE

    private val absorbing = android.view.ViewTreeObserver.OnPreDrawListener { !absorb() }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(absorbing)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(absorbing)
        super.onDetachedFromWindow()
    }

    /**
     * Photos, drawings, videos and voice notes still among the blocks (an older note, a link just made a
     * video, a voice note just put in) go onto the page where they showed, empty lines taking their place,
     * and what was on the page under them moves to stay by its words. Before anything is drawn, so it never
     * shows the old way. True if it changed anything (that frame is skipped).
     */
    private fun absorb(): Boolean {
        if (note.sealed != null || width <= 0 || note.blocks.none { floaty(it) }) return false
        // Not laid out yet: next time.
        if (note.blocks.any { b -> floaty(b) && views[b.id].let { it == null || it.parent !== this || it.isLayoutRequested } } || isLayoutRequested) return false
        val w = width.toFloat()
        val lineH = (children().firstOrNull { it is NoteEdit } as? NoteEdit)?.lineHeight?.toFloat()?.takeIf { it > 0f } ?: (26 * d)
        class Run(val start: Int, val end: Int, val to: Float, val delta: Float, val lines: Int)
        val runs = ArrayList<Run>()
        var i = 0
        while (i < note.blocks.size) {
            if (!floaty(note.blocks[i])) { i++; continue }
            var j = i
            while (j + 1 < note.blocks.size && floaty(note.blocks[j + 1])) j++
            val prev = note.blocks.getOrNull(i - 1)?.let { views[it.id] }
            val next = note.blocks.getOrNull(j + 1)?.let { views[it.id] }
            val first = views.getValue(note.blocks[i].id)
            val last = views.getValue(note.blocks[j].id)
            val from = prev?.let { contentBottom(it).toFloat() } ?: first.top.toFloat()
            val to = next?.top?.toFloat() ?: last.bottom.toFloat()
            val lines = maxOf(1, Math.round((to - from) / lineH))
            runs.add(Run(i, j, to, lines * lineH - (to - from), lines))
            i = j + 1
        }
        // What's on the page already, under each run, moves by what the run's lines take more (or less).
        for (r in runs.asReversed()) note.page.shiftBelow(r.to / w, r.delta / w)
        var before = 0f
        for (r in runs) {
            for (k in r.start..r.end) {
                val b = note.blocks[k]
                val y = (views.getValue(b.id).top + before) / w
                if (b.kind == Block.CANVAS) {
                    b.offset(y)
                    note.page.pics.addAll(b.pics)
                    note.page.drawings.addAll(b.drawings.filter { it.strokes.isNotEmpty() })
                    note.page.captions.addAll(b.captions.filter { it.text.isNotBlank() })
                } else if (note.page.floats.none { it.kind == b.kind && it.text == b.text }) {
                    b.y = y
                    note.page.floats.add(b)
                }
            }
            before += r.delta
        }
        for (r in runs.asReversed()) {
            for (k in r.end downTo r.start) note.blocks.removeAt(k)
            note.blocks.add(r.start, Block.text("\n".repeat(r.lines - 1)))
        }
        val f = current()
        quiet = true
        settle(f)
        page.sync()
        if (!readOnly) events.absorbed()
        return true
    }

    private fun children(): Sequence<View> = (0 until childCount).asSequence().map { getChildAt(it) }

    /** Where [v]'s words end (pixels down), not the empty room a field keeps under them. */
    private fun contentBottom(v: View): Int {
        val l = (v as? NoteEdit)?.layout ?: return v.bottom
        return v.top + v.compoundPaddingTop + l.height + v.compoundPaddingBottom
    }

    /** How far down the words reach (pixels). */
    fun contentEnd(): Int = children().lastOrNull()?.let { contentBottom(it) } ?: 0

    /** Words are about to change at [at] in [e]: what's on the page from the middle of that line down moves with them. */
    private fun editing(e: NoteEdit, at: Int) {
        val l = e.layout ?: return
        val line = l.getLineForOffset(at.coerceIn(0, e.text.length))
        val top = e.top + e.compoundPaddingTop
        editAt = top + (l.getLineTop(line) + l.getLineBottom(line)) / 2f
        editGlide = contentBottom(e).toFloat()
        editTime = android.os.SystemClock.uptimeMillis()
    }

    /** The middle of the cursor's line, and the bottom of the part it's in (pixels down), or -1. */
    private fun caretSpot() {
        caretMid = -1f
        caretGlide = Float.MAX_VALUE
        val f = findFocus() ?: return
        if (f === this) return
        var child: View = f
        while (child.parent !== this) child = (child.parent as? View) ?: return
        val r = android.graphics.Rect()
        if (f is EditText && f.layout != null) {
            val line = f.layout.getLineForOffset(f.selectionStart.coerceAtLeast(0))
            r.set(0, f.layout.getLineTop(line) + f.compoundPaddingTop, 1, f.layout.getLineBottom(line) + f.compoundPaddingTop)
        } else r.set(0, 0, f.width, f.height)
        offsetDescendantRectToMyCoords(f, r)
        caretMid = r.exactCenterY()
        caretGlide = contentBottom(child).toFloat()
    }

    /**
     * Room for something [h] pixels tall at the cursor: empty lines after the line it's on (on that line, if
     * it's empty), or after the list it's in, or at the end. What comes after (words, and what's on the page)
     * moves down, and the cursor goes under the room. Once laid out, [then] gets where the room starts.
     */
    fun room(want: Float, then: (Float) -> Unit) {
        flush()
        // Never more than a few screens of lines, whatever was asked.
        val h = want.coerceIn(0f, 3f * resources.displayMetrics.heightPixels)
        // Nowhere to make room (not laid out yet): under everything.
        val under = Runnable { then(contentEnd().toFloat() + 8 * d) }
        val f = current() ?: last
        // Never in the words yet: at the top.
        val atTop = f == null
        val b = f?.let { x -> note.blocks.firstOrNull { it.id == x.block } } ?: note.blocks.firstOrNull() ?: run { post(under); return }
        val v = views[b.id] ?: run { post(under); return }
        if (b.kind == Block.TEXT && v is NoteEdit && v.layout != null) {
            val l = v.layout
            val t = v.text
            val at = (if (f?.block == b.id) f.at else if (atTop) 0 else t.length).coerceIn(0, t.length)
            val ps = if (at == 0) 0 else t.lastIndexOf('\n', at - 1) + 1
            val pe = t.indexOf('\n', at).let { if (it < 0) t.length else it }
            val n = maxOf(1, Math.ceil((h / v.lineHeight.coerceAtLeast(1)).toDouble()).toInt())
            val top = v.top + v.compoundPaddingTop
            val y: Float
            val cursor: Int
            if (atTop && t.substring(ps, pe).isNotBlank()) {
                // Above the first line, which moves down under it.
                y = (top + l.getLineTop(0)).toFloat()
                t.insert(0, "\n".repeat(n))
                cursor = n
            } else if (t.substring(ps, pe).isBlank()) {
                // On the empty line, which moves down under it.
                y = (top + l.getLineTop(l.getLineForOffset(ps))).toFloat()
                t.insert(ps, "\n".repeat(n))
                cursor = ps + n
            } else {
                y = (top + l.getLineBottom(l.getLineForOffset(pe))).toFloat()
                val end = pe >= t.length
                t.insert(pe, "\n".repeat(if (end) n + 1 else n))
                cursor = if (end) t.length else pe + n + 1
            }
            // At the very top, everything on the page moves down with the words.
            editAt = if (atTop) 0f else maxOf(0f, y - 0.5f)
            editTime = android.os.SystemClock.uptimeMillis()
            editGlide = contentBottom(v).toFloat()
            afterRoom.add(Runnable { then(y) })
            put(Focus(b.id, null, cursor.coerceIn(0, t.length)))
            return
        }
        // After a list (or anything else; before it, if it's first and nothing was typed yet): a new run of empty lines.
        val n = maxOf(1, Math.ceil((h / (26 * d)).toDouble()).toInt())
        val y = if (atTop) v.top.toFloat() else v.bottom + 6 * d
        val sp = Block.text("\n".repeat(n))
        note.blocks.add(note.blocks.indexOf(b) + if (atTop) 0 else 1, sp)
        editAt = if (atTop) 0f else maxOf(0f, y - 0.5f)
        editTime = android.os.SystemClock.uptimeMillis()
        editGlide = y - 0.5f
        afterRoom.add(Runnable { then(y) })
        settle(Focus(sp.id, null, n))
        events.changed()
    }

    /** The one framed now (Select in its menu), if any. */
    val framedView: View? get() = page.framed

    /** Lets go of a framed video or voice note. */
    fun unframe() = page.unframe()

    /** A new voice note, on the page under the line you're on (or at the end). */
    fun addVoice(a: Attachment) {
        if (note.page.floats.any { it.kind == Block.VOICE && it.text == a.id }) return
        val b = Block.voice(a.id)
        // Placed (so nothing else puts it in) but out of sight until there's room for it.
        b.y = HIDDEN
        note.page.floats.add(b)
        page.sync()
        room(page.heightOf(b, width).toFloat() + 10 * d) { y ->
            b.y = y / width.coerceAtLeast(1)
            page.sync()
            events.changed()
        }
    }

    /** Voice notes added or taken out elsewhere (undo, the notification): each in its place. */
    fun syncVoices() {
        note.tidyVoices()
        page.sync()
        build()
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
    fun smartAt(e: EditText, pos: Int): Smart.Found? {
        val t = e.text.toString()
        Smart.find(t).firstOrNull { pos in it.start..it.end }?.let { return it }
        // At the end of a line that asks something ("70f to c", "25% of 80"): its answer, to put after it.
        if (pos !in 1..t.length || (pos < t.length && t[pos] != '\n')) return null
        val start = t.lastIndexOf('\n', pos - 1) + 1
        val ans = Answers.inLine(t.substring(start, pos)) ?: return null
        return Smart.Found(start, pos, Smart.ANSWER, ans)
    }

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

    /**
     * A tap at [y] (pixels down this view) under the words: lines down to it, as in a paper notebook,
     * however far; they go again if nothing is written on them.
     */
    fun tapBelow(y: Float) {
        if (readOnly) return
        flush()
        val b = note.blocks.lastOrNull()
        val e = b?.let { views[it.id] } as? NoteEdit
        if (b == null || b.kind != Block.TEXT || e == null || e.layout == null) { focusEnd(); return }
        val lineH = e.lineHeight.coerceAtLeast(1)
        val t = e.text
        val want = Math.ceil(((y - contentBottom(e)) / lineH).toDouble()).toInt().coerceIn(0, 400)
        if (want > 0) {
            t.append("\n".repeat(want))
            // Lines at the very end: nothing on the page moves for them.
            quiet = true
            padded = b.id
        }
        put(Focus(b.id, null, t.length))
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
        bear(list, lineTop(b, ls))
        val tailY = lineTop(b, le + 1)
        if (ls > 0) out.add(keepHead(b, ls - 1))
        out.add(list)
        if (le < t.length) out.add(Block.text(t.substring(le + 1), cut(b.spans, le + 1, t.length)).also { bear(it, tailY) })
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
        // A list, a divider or a video at the end always has a line under it to carry on writing in.
        val end = note.blocks.last()
        if (end.kind == Block.LIST || end.kind == Block.RULE || end.kind == Block.VIDEO || (end.kind == Block.TEXT && end.style != Block.PLAIN)) note.blocks.add(Block.text())
        build(f)
    }

    // ---- A tap on the page ----

    /**
     * A tap on the page, not on anything ([y] in this view): somewhere to write there. Under everything,
     * the end; just above some words, their start (or the end of the words above); between two things
     * that aren't words (a photo and a video, say), a new line between them.
     */
    fun tapAt(y: Float) {
        if (readOnly) return
        flush()
        for ((i, b) in note.blocks.withIndex()) {
            val v = views[b.id] ?: continue
            if (y > v.bottom) continue
            val prev = note.blocks.getOrNull(i - 1)
            when {
                b.kind == Block.TEXT && y >= v.top -> put(Focus(b.id, null, b.text.length))
                prev?.kind == Block.TEXT -> put(Focus(prev.id, null, prev.text.length))
                b.kind == Block.TEXT -> put(Focus(b.id, null, 0))
                else -> {
                    val t = Block.text()
                    note.blocks.add(if (y < (v.top + v.bottom) / 2f) i else i + 1, t)
                    build(Focus(t.id))
                    events.changed()
                }
            }
            return
        }
        focusEnd()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val animate = laidOnce && Motion.on && isAttachedToWindow
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val was = tops[v]
            tops[v] = v.top
            if (!animate) continue
            val from = if (was == null) note.blocks.firstOrNull { views[it.id] === v }?.let { born.remove(it.id) } else null
            if (was == null && from != null) {
                // Made from a line that was there (a list, a heading, the words after it): it glides from that line.
                glides.remove(v)?.cancel()
                val dy = from - v.top
                val fade = v !is NoteEdit
                if (fade) v.alpha = 0.35f
                v.translationY = dy
                val s = Motion.settle(0f)
                s.to(1f)
                glides[v] = Motion.run(v, s, { k -> v.translationY = dy * (1f - k); if (fade) v.alpha = 0.35f + 0.65f * k.coerceIn(0f, 1f) }, { glides.remove(v) })
            } else if (was == null) {
                // New: it rises in.
                glides.remove(v)?.cancel()
                v.alpha = 0f
                v.translationY = 10 * d
                val s = Motion.sheet(0f)
                s.to(1f)
                glides[v] = Motion.run(v, s, { k -> v.alpha = k.coerceIn(0f, 1f); v.translationY = 10 * d * (1f - k) }, { glides.remove(v) })
            } else if (was != v.top) {
                // Moved: from where it showed to its new place.
                val dy = was - v.top + v.translationY
                if (kotlin.math.abs(dy) < 1f) continue
                glides.remove(v)?.cancel()
                v.translationY = dy
                val s = Motion.settle(0f)
                s.to(1f)
                glides[v] = Motion.run(v, s, { k -> v.translationY = dy * (1f - k) }, { glides.remove(v) })
            }
        }
        tops.keys.retainAll { it.parent === this }
        laidOnce = true
        // Lines added or taken away: what's on the page by the words after them moves with them.
        val end = contentEnd()
        if (flowEnd >= 0 && end != flowEnd && !quiet && width == flowWidth) {
            // Where the words changed (typed just now), or else where the cursor was.
            val typed = editAt >= 0f && android.os.SystemClock.uptimeMillis() - editTime < 1500
            val at = if (typed) editAt else caretMid
            if (at >= 0f) page.shift(at, (end - flowEnd).toFloat(), if (typed) editGlide else caretGlide)
        }
        flowEnd = end
        flowWidth = width
        editAt = -1f
        quiet = false
        caretSpot()
        if (afterRoom.isNotEmpty()) { val rs = afterRoom.toList(); afterRoom.clear(); for (r in rs) post(r) }
    }

    // ---- From the page's canvas ----

    // Only a canvas among the blocks carried things out; the page has no edges to carry past.
    override fun carry(v: CanvasView, t: Any, pic: android.graphics.Bitmap, gx: Float, gy: Float, pad: Float, rawX: Float, rawY: Float) {}
    override fun carryTo(rawX: Float, rawY: Float) {}
    override fun carryEnd(drop: Boolean) {}

    override fun changed() = events.changed()

    override fun picked(v: CanvasView, thing: Any?) {
        if (thing != null) { page.unframe(); page.closeMenu(); host.hideKeyboard() }
        events.picked(if (thing == null) null else v, thing)
    }

    override fun open(a: Attachment) = events.open(a)
    override fun editDrawing(v: CanvasView, k: Drawing) = events.editDrawing(v, k)
    override fun editCaption(v: CanvasView, k: Caption?, x: Float, y: Float) = events.editCaption(v, k, x, y)
    override fun lassoed(v: CanvasView, k: Drawing?) = events.lassoed(v, k)

    /** Lets go of any picked photo. */
    fun unpick() { page.canvas.select(null); page.unframe() }

    fun release() {
        for (o in views.values) (o as? CanvasView)?.release()
        page.release()
    }

    companion object {
        private const val CUT_LIST = 100
        private const val CUT_RULE = 101
        private const val CUT_NUMBERED = 102
        /** A place on the page while room is made for what's put there (out of sight till then). */
        const val HIDDEN = -1e4f
    }
}
