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
    }

    /** Where the cursor is: a block, and an item in it for a list, and how far in. */
    class Focus(val block: String, val item: String? = null, val at: Int = 0)

    private val d = resources.displayMetrics.density
    private val views = HashMap<String, View>()
    private var setting = false
    // Something carried to another place in the note (see carry): what, how it looks, and where it would land.
    private var load: Load? = null
    private var ghost: android.graphics.Bitmap? = null
    private var grabX = 0f
    private var grabY = 0f
    private var fingerX = 0f
    private var fingerY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var slot: Slot? = null
    private val spot = IntArray(2)
    private val ghostPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply { alpha = 230 }
    private val slotPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Retro.MUSTARD }
    private val ringPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE; strokeWidth = 2 * resources.displayMetrics.density; color = Retro.withAlpha(Retro.MUSTARD, 0.85f)
    }
    private val slotRect = android.graphics.RectF()
    private val carryClock = Motion.Clock()
    private var scrollRest = 0f
    private var videoMenu: MenuPop? = null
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
        for (i in childCount - 1 downTo 0) if (getChildAt(i) !in want) removeViewAt(i)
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
        Block.VIDEO -> VideoHolder(context, b)
        Block.VOICE -> note.attachment(b.text)?.let { VoiceHolder(context, b, it) } ?: View(context)
        else -> CanvasView(context, note, b, readOnly, this)
    }

    /** A view going for good: a canvas forgets its photos, a video stops. */
    private fun forget(v: View) {
        (v as? CanvasView)?.release()
        (v as? VideoHolder)?.card?.release()
    }

    /** Throws away every view and makes them again (after undo). */
    fun reset(focus: Focus? = null) {
        // A video or voice note still in the note keeps its view (one playing goes on).
        val keep = views.filter { (id, v) -> v is Free && note.blocks.any { it.id == id && (it.kind == Block.VIDEO || it.kind == Block.VOICE) } }
        for (i in childCount - 1 downTo 0) if (getChildAt(i) !in keep.values) removeViewAt(i)
        for (v in views.values) if (v !in keep.values) forget(v)
        views.clear()
        views.putAll(keep)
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
                if (end < t.length && end > 0) t.delete(end, t.length)
            }
            // Leaving words with a YouTube link in them: it becomes the video.
            if (!has && b.text.contains("youtu", ignoreCase = true)) post { lift(b, all = true) }
        }
        val marker = Runnable { marks(e) }
        val liftLater = Runnable { lift(b, all = false) }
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

    /** [b]'s YouTube links become videos where they are (see [split]). */
    private fun lift(b: Block, all: Boolean) {
        if (readOnly || b !in note.blocks || load != null) return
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

    /**
     * A video or a voice note in the note, in a frame of its own: as wide as you make it, where you put it
     * across the page. Hold it for its menu; hold and move to carry it somewhere else in the note.
     * Select (in the menu) puts a frame round it: drag it across, or up and down to carry it, and drag a
     * corner to size it (it snaps to the edges and the middle, and to a third, half, two thirds or all of
     * the page). A tap anywhere else lets it go.
     */
    @SuppressLint("ViewConstructor")
    private abstract inner class Free(ctx: Context, private val first: Block) : android.widget.FrameLayout(ctx) {
        private val id = first.id
        /** Its block as the note has it now (undo puts back copies). */
        val block: Block get() = note.blocks.firstOrNull { it.id == id } ?: first
        /** What it shows (the video's card, the voice note's player). */
        abstract val content: View
        /** The narrowest it can be, as a part of the page. */
        abstract val least: Float
        /** Its own rows at the top of its menu. */
        abstract fun ownRows(b: Block): List<MenuPop.Row>
        abstract val what: String
        abstract fun takeOut(b: Block)

        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var armed = false
        private var carrying = false
        var framed = false
            set(v) { if (v != field) { field = v; invalidate() } }
        // Dragging it while framed: 1 across, 2 by its left corners, 3 by its right ones; 0 a tap.
        private var mode = 0
        private var w0 = 0f
        private var x0 = 0f
        private var changedIt = false
        private var snapped = ""
        private val frameRect = android.graphics.RectF()
        private val framePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE; strokeWidth = 2 * resources.displayMetrics.density; color = Retro.MUSTARD
        }
        private val knobPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val hold = Runnable {
            if (readOnly) return@Runnable
            armed = true
            parent?.requestDisallowInterceptTouchEvent(true)
            Buzz.buzz(this, Buzz.Kind.LONG)
            menuFor(this)
        }

        init { setWillNotDraw(false) }

        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val full = MeasureSpec.getSize(wSpec)
            val b = block
            (content.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
                width = (full * b.w).toInt().coerceAtLeast(1)
                leftMargin = (full * b.x).toInt()
            }
            super.onMeasure(wSpec, hSpec)
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (framed && !readOnly) return true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; armed = false; carrying = false; postDelayed(hold, Motion.HOLD_MS) }
                MotionEvent.ACTION_MOVE -> if (!armed && kotlin.math.hypot(e.rawX - downX, e.rawY - downY) > slop) removeCallbacks(hold)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(hold)
            }
            return armed
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (framed) return frameTouch(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (armed) {
                    // Held, then moved: the menu goes and it's carried.
                    if (!carrying && kotlin.math.hypot(e.rawX - downX, e.rawY - downY) > slop) lift(e)
                    if (carrying) moveCarry(e.rawX, e.rawY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(hold)
                    land(e)
                    armed = false
                }
            }
            return true
        }

        private fun lift(e: MotionEvent) {
            carrying = true
            videoMenu?.close()
            getLocationOnScreen(spot)
            startCarry(Load(block = block), snapshot(content), e.rawX - spot[0] - content.left, e.rawY - spot[1] - content.top, e.rawX, e.rawY)
            alpha = 0.35f
        }

        private fun land(e: MotionEvent) {
            if (!carrying) return
            carrying = false
            alpha = 1f
            val drop = e.actionMasked == MotionEvent.ACTION_UP
            this@BlockEditor.post { endCarry(drop) }
        }

        /** Framed: across, by a corner, or (far enough up or down) carried; a tap outside it lets it go. */
        private fun frameTouch(e: MotionEvent): Boolean {
            val b = block
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    w0 = b.w; x0 = b.x
                    changedIt = false
                    snapped = ""
                    val reach = 30 * d
                    val nearTop = kotlin.math.abs(e.y - content.top) < reach
                    val nearBottom = kotlin.math.abs(e.y - content.bottom) < reach
                    mode = when {
                        (nearTop || nearBottom) && kotlin.math.abs(e.x - content.left) < reach -> 2
                        (nearTop || nearBottom) && kotlin.math.abs(e.x - content.right) < reach -> 3
                        e.x >= content.left && e.x <= content.right && e.y >= content.top && e.y <= content.bottom -> 1
                        else -> 0
                    }
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (carrying) { moveCarry(e.rawX, e.rawY); return true }
                    val dx = (e.rawX - downX) / width.coerceAtLeast(1)
                    when (mode) {
                        1 -> {
                            if (kotlin.math.abs(e.rawY - downY) > 44 * d) { lift(e); return true }
                            val x = snapX(x0 + dx, b.w)
                            if (x != b.x) { b.x = x; changedIt = true; requestLayout() }
                        }
                        2 -> {
                            val w = snapW((w0 - dx).coerceIn(least, x0 + w0))
                            if (w != b.w) { b.w = w; b.x = (x0 + w0 - w).coerceAtLeast(0f); changedIt = true; requestLayout() }
                        }
                        3 -> {
                            val w = snapW((w0 + dx).coerceIn(least, 1f - x0))
                            if (w != b.w) { b.w = w; changedIt = true; requestLayout() }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (carrying) { land(e); return true }
                    val tap = kotlin.math.hypot(e.rawX - downX, e.rawY - downY) < slop
                    if (mode == 0 && tap) framed = false
                    if (changedIt) { Buzz.buzz(this, Buzz.Kind.SOFT); events.changed() }
                    mode = 0
                }
            }
            return true
        }

        /** Near the left edge, the middle or the right edge: there. */
        private fun snapX(x: Float, w: Float): Float {
            val free = (1f - w).coerceAtLeast(0f)
            val v = x.coerceIn(0f, free)
            val near = listOf("l" to 0f, "m" to free / 2f, "r" to free).firstOrNull { kotlin.math.abs(v - it.second) < 0.035f }
            snap(near?.first?.let { "x$it" } ?: "")
            return near?.second ?: v
        }

        /** Near a third, a half, two thirds or all of the page: that. */
        private fun snapW(w: Float): Float {
            val near = listOf(1f / 3f, 0.5f, 2f / 3f, 1f).firstOrNull { it >= least && kotlin.math.abs(w - it) < 0.03f }
            snap(near?.let { "w$it" } ?: "")
            return near ?: w
        }

        private fun snap(s: String) {
            if (s == snapped) return
            snapped = s
            if (s.isNotEmpty()) Buzz.buzz(this, Buzz.Kind.TICK)
        }

        override fun dispatchDraw(c: android.graphics.Canvas) {
            super.dispatchDraw(c)
            if (!framed) return
            // Its frame, and a knob at each corner to size it by.
            frameRect.set(content.left - 3 * d, content.top - 3 * d, content.right + 3 * d, content.bottom + 3 * d)
            c.drawRoundRect(frameRect, 20 * d, 20 * d, framePaint)
            for (cx in floatArrayOf(frameRect.left, frameRect.right)) for (cy in floatArrayOf(frameRect.top, frameRect.bottom)) {
                knobPaint.color = Retro.SHEET
                c.drawCircle(cx, cy, 8 * d, knobPaint)
                knobPaint.color = Retro.MUSTARD
                c.drawCircle(cx, cy, 5.5f * d, knobPaint)
            }
        }
    }

    /** A video: its card, playing in the note. */
    @SuppressLint("ViewConstructor")
    private inner class VideoHolder(ctx: Context, first: Block) : Free(ctx, first) {
        val card = VideoCard(ctx, host, YouTube.clipOf(first)).apply { upright = first.text.contains("/shorts/", ignoreCase = true) }
        override val content: View get() = card
        override val least = 0.4f
        override val what = "Video"
        init { addView(card, android.widget.FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP)) }

        override fun ownRows(b: Block): List<MenuPop.Row> {
            val clip = YouTube.clipOf(b)
            return listOf(
                MenuPop.Row("Open in YouTube", Glyphs.G.OPEN, Retro.BRICK) {
                    host.launchOutside(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(YouTube.watch(clip))))
                },
                MenuPop.Row("Copy link", Glyphs.G.COPY) {
                    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("Link", b.text.trim()))
                    host.note("Link copied")
                },
            )
        }

        override fun takeOut(b: Block) = removeVideo(b)
    }

    /** A voice note: its player and what was said, where it sits in the note. */
    @SuppressLint("ViewConstructor")
    private inner class VoiceHolder(ctx: Context, first: Block, val a: Attachment) : Free(ctx, first) {
        val player = VoiceNote(ctx, a, if (readOnly) null else { x -> events.removeVoice(x) }, if (readOnly) null else { x -> events.writeOut(x) })
        override val content: View get() = player
        override val least = 0.5f
        override val what = "Voice note"
        init { addView(player, android.widget.FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP)) }

        override fun ownRows(b: Block): List<MenuPop.Row> =
            if (a.transcript.isBlank() && !Transcribe.busy(a)) listOf(MenuPop.Row("Write it out", Glyphs.G.TEXT, Retro.AVOCADO) { events.writeOut(a) }) else emptyList()

        override fun takeOut(b: Block) = events.removeVoice(a)
    }

    /** How [v] looks now, to carry. */
    private fun snapshot(v: View): android.graphics.Bitmap {
        val out = android.graphics.Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
        // If it can't be drawn off the screen, a plain dark card is carried instead.
        try { v.draw(android.graphics.Canvas(out)) } catch (e: RuntimeException) { out.eraseColor(Retro.withAlpha(android.graphics.Color.BLACK, 0.6f)) }
        return out
    }

    /** The one framed now (Select in its menu), if any. */
    val framedView: View? get() = views.values.firstOrNull { it is Free && it.framed }

    /** Lets go of a framed video or voice note. */
    fun unframe() { for (o in views.values) (o as? Free)?.framed = false }

    /** A held video's or voice note's menu, beside it: its own things, Select, move it up or down, or (held) take it out. */
    private fun menuFor(v: Free) {
        val screen = screenOf() ?: return
        videoMenu?.close()
        val b = v.block
        val i = note.blocks.indexOf(b)
        val rows = ArrayList<MenuPop.Row>(v.ownRows(b))
        rows.add(MenuPop.Row("Select", Glyphs.G.CHECK, Retro.MUSTARD) { unframe(); unpick(); host.hideKeyboard(); v.framed = true })
        if (i > 0) rows.add(MenuPop.Row("Move up", Glyphs.G.UNDO) { shift(b, -1) })
        if (i < note.blocks.size - 1 && !(i == note.blocks.size - 2 && note.blocks.last().let { it.kind == Block.TEXT && it.text.isBlank() }))
            rows.add(MenuPop.Row("Move down", Glyphs.G.REDO) { shift(b, 1) })
        rows.add(MenuPop.Row("Take it out", Glyphs.G.TRASH, Retro.BRICK, holdMs = 500L) { v.takeOut(b) })
        lateinit var m: MenuPop
        m = MenuPop(context, v, rows, { host.note(it) }, { if (videoMenu === m) videoMenu = null }, beside = true)
        videoMenu = m
        m.open(screen)
    }

    /** A new voice note, put in after the part the cursor was in (or at the end). */
    fun addVoice(a: Attachment) {
        flush()
        val at = last?.let { f -> note.blocks.indexOfFirst { it.id == f.block } } ?: -1
        if (at >= 0) note.blocks.add(at + 1, Block.voice(a.id)) else note.tidyVoices()
        settle(null)
    }

    /** Voice notes added or taken out elsewhere (undo, the notification): each in its place. */
    fun syncVoices() {
        note.tidyVoices()
        build()
    }

    /** The screen this note is on (menus open over it). */
    private fun screenOf(): Screen? {
        var p = parent
        while (p != null && p !is Screen) p = p.parent
        return p as? Screen
    }

    /** [b] swaps places with what's above ([by] -1) or below (1). */
    private fun shift(b: Block, by: Int) {
        flush()
        val i = note.blocks.indexOf(b)
        val j = i + by
        if (i < 0 || j !in note.blocks.indices) return
        java.util.Collections.swap(note.blocks, i, j)
        Buzz.buzz(this, Buzz.Kind.SOFT)
        settle(null)
        events.changed()
    }

    /** A video taken out; the pill brings it back where it was. */
    private fun removeVideo(b: Block) {
        flush()
        val before = note.blocks.map { it.copy() }
        note.blocks.remove(b)
        settle(null)
        events.changed()
        host.undo.show("Video taken out") {
            note.blocks.clear()
            note.blocks.addAll(before)
            reset(null)
            events.changed()
        }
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

    /**
     * A tap [below] px under everything: a new line there, as in a paper notebook (one line for each
     * line's height down, up to 8; they go again if nothing is written on them).
     */
    fun tapBelow(below: Float) {
        if (readOnly) return
        flush()
        val b = note.blocks.lastOrNull()
        val e = b?.let { views[it.id] } as? NoteEdit
        if (b == null || b.kind != Block.TEXT || e == null) { focusEnd(); return }
        val lineH = e.lineHeight.coerceAtLeast(1)
        val want = (below / lineH).toInt().coerceIn(1, 8)
        val t = e.text
        var have = 0
        while (have < t.length && t[t.length - 1 - have] == '\n') have++
        if (t.isEmpty()) { put(Focus(b.id, null, 0)); return }
        if (have < want) t.append("\n".repeat(want - have))
        padded = b.id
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

    // ---- Carrying a video, or a photo, drawing or words out of a canvas, anywhere in the note ----

    /** What's carried: a video ([block]), or [thing] lifted out of the canvas [from] ([pad] around it in its picture). */
    private class Load(val block: Block? = null, val from: CanvasView? = null, val thing: Any? = null, val pad: Float = 0f)

    /**
     * Where it would land: before (or after) [anchor], or in [anchor]'s words cut at [at] (a paragraph's
     * start); at the end with no anchor. In [canvas], at [ux], [uy] (parts of its width). [y]: the line shown.
     */
    private class Slot(val anchor: Block?, val after: Boolean, val at: Int, val y: Float,
                       val canvas: CanvasView? = null, val ux: Float = 0f, val uy: Float = 0f) {
        fun same(o: Slot?) = o != null && o.anchor === anchor && o.after == after && o.at == at && o.canvas === canvas
    }

    private fun startCarry(l: Load, pic: android.graphics.Bitmap, gx: Float, gy: Float, rawX: Float, rawY: Float) {
        load = l
        ghost = pic
        grabX = gx; grabY = gy
        slot = null
        host.hideKeyboard()
        carryClock.rest()
        scrollRest = 0f
        moveCarry(rawX, rawY)
        postOnAnimation(edgeScroll)
    }

    private fun moveCarry(rawX: Float, rawY: Float) {
        if (load == null) return
        lastRawX = rawX; lastRawY = rawY
        getLocationOnScreen(spot)
        fingerX = rawX - spot[0]
        fingerY = rawY - spot[1]
        val s = slotAt()
        if (!s.same(slot)) Buzz.buzz(this, Buzz.Kind.TICK)
        slot = s
        invalidate()
    }

    /** Near the top or bottom of the page while carrying: it scrolls, faster nearer the edge. */
    private val edgeScroll = object : Runnable {
        override fun run() {
            if (load == null) return
            val dt = carryClock.dt().coerceAtMost(0.05f)
            var p = parent
            while (p != null && p !is android.widget.ScrollView) p = p.parent
            val sv = p as? android.widget.ScrollView
            if (sv != null) {
                sv.getLocationOnScreen(spot)
                val top = spot[1].toFloat()
                val bottom = top + sv.height
                val edge = 110 * d
                // The dock floats over the bottom of the page: the edge is above it.
                val low = bottom - 130 * d
                val speed = when {
                    lastRawY < top + edge -> -((top + edge - lastRawY) / edge).coerceIn(0f, 1f)
                    lastRawY > low - edge -> ((lastRawY - low + edge) / edge).coerceIn(0f, 1f)
                    else -> 0f
                }
                if (speed != 0f) {
                    scrollRest += speed * speed * Math.signum(speed) * 1300 * d * dt
                    val px = scrollRest.toInt()
                    if (px != 0) { sv.scrollBy(0, px); scrollRest -= px; moveCarry(lastRawX, lastRawY) }
                } else scrollRest = 0f
            }
            postOnAnimation(this)
        }
    }

    /** Where what's carried would land, from where it's held now. */
    private fun slotAt(): Slot {
        val l = load!!
        val gl = fingerX - grabX + l.pad
        val gt = fingerY - grabY + l.pad
        val fy = fingerY
        for ((i, b) in note.blocks.withIndex()) {
            val v = views[b.id] ?: continue
            if (v.parent !== this) continue
            val top = v.top.toFloat()
            val bot = v.bottom.toFloat()
            // A photo, drawing or words over a canvas: into it, where they're held.
            if (l.thing != null && v is CanvasView && fy in top..bot)
                return Slot(b, false, -1, 0f, v, (gl - v.left) / v.width, ((gt - top) / v.width).coerceAtLeast(0f))
            if (fy > bot) continue
            val gapTop = note.blocks.getOrNull(i - 1)?.let { views[it.id] }?.bottom?.toFloat() ?: top
            if (fy < top) return Slot(b, false, -1, (gapTop + top) / 2f)
            // In some words: between their paragraphs.
            if (b.kind == Block.TEXT && v is NoteEdit && b !== l.block) v.layout?.let { lay ->
                val t = v.text.toString()
                val inY = v.totalPaddingTop + top
                val off = lay.getOffsetForHorizontal(lay.getLineForVertical((fy - inY).toInt()), 0f)
                val ps = if (off <= 0) 0 else t.lastIndexOf('\n', off - 1) + 1
                val pe = t.indexOf('\n', off).let { if (it < 0) t.length else it }
                val pTop = inY + lay.getLineTop(lay.getLineForOffset(ps))
                val pBot = inY + lay.getLineBottom(lay.getLineForOffset(pe))
                val after = fy > (pTop + pBot) / 2f
                val at = if (after) (if (pe >= t.length) t.length else pe + 1) else ps
                return when {
                    at <= 0 -> Slot(b, false, -1, top - 3 * d)
                    at >= t.length -> Slot(b, true, -1, bot + 3 * d)
                    else -> Slot(b, false, at, if (after) pBot else pTop)
                }
            }
            val after = fy > (top + bot) / 2f
            return Slot(b, after, -1, if (after) bot + 4 * d else top - 4 * d)
        }
        val endY = note.blocks.lastOrNull()?.let { views[it.id] }?.bottom?.toFloat() ?: 0f
        return Slot(null, true, -1, endY + 6 * d)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val animate = laidOnce && Motion.on && load == null && isAttachedToWindow
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val was = tops[v]
            tops[v] = v.top
            if (!animate) continue
            if (was == null) {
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
    }

    override fun dispatchDraw(c: android.graphics.Canvas) {
        super.dispatchDraw(c)
        if (load == null) return
        slot?.let { s ->
            val cv = s.canvas
            if (cv != null) {
                slotRect.set(cv.left.toFloat() - 3 * d, cv.top.toFloat() - 3 * d, cv.right.toFloat() + 3 * d, cv.bottom.toFloat() + 3 * d)
                c.drawRoundRect(slotRect, 14 * d, 14 * d, ringPaint)
            } else {
                // Where it will go: a short bright line across the page.
                slotRect.set(6 * d, s.y - 1.5f * d, width - 6 * d, s.y + 1.5f * d)
                c.drawRoundRect(slotRect, 1.5f * d, 1.5f * d, slotPaint)
            }
        }
        ghost?.let { g ->
            c.save()
            c.translate(fingerX - grabX, fingerY - grabY)
            c.scale(1.03f, 1.03f, grabX, grabY)
            c.drawBitmap(g, 0f, 0f, ghostPaint)
            c.restore()
        }
    }

    private fun endCarry(drop: Boolean) {
        val l = load ?: return
        val s = slot
        load = null
        slot = null
        removeCallbacks(edgeScroll)
        val g = ghost
        ghost = null
        g?.recycle()
        invalidate()
        if (!drop || s == null) { l.from?.landed(); return }
        flush()
        val b = l.block
        if (b != null) {
            // A video: out of where it was, into its new place.
            if (s.anchor === b) return
            note.blocks.remove(b)
            insertAt(s, b)
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            settle(null)
            events.changed()
            return
        }
        val from = l.from ?: return
        val t = l.thing ?: return
        val wide = CanvasView.widthOf(note, t)
        var into: Block? = s.canvas?.block
        var ux = s.ux
        var uy = s.uy
        // Just under the canvas it came from: still in it, lower down (the canvas grows to fit).
        if (into == null && s.at < 0) {
            val a = s.anchor
            val end = note.blocks.lastOrNull()
            val idx = when {
                a == null -> if (end != null && end.kind == Block.TEXT && end.text.isBlank()) note.blocks.size - 1 else note.blocks.size
                s.after -> note.blocks.indexOf(a) + 1
                else -> note.blocks.indexOf(a)
            }
            if (note.blocks.getOrNull(idx - 1) === from.block) {
                into = from.block
                uy = (fingerY - grabY + l.pad - from.top) / from.width
            }
        }
        CanvasView.take(from.block, t)
        if (into == null) {
            // Anywhere else: a new canvas there, just big enough.
            val c = Block.canvas(0f)
            insertAt(s, c)
            into = c
            ux = (fingerX - grabX + l.pad) / width
            uy = 0.01f
        }
        CanvasView.give(into, t)
        CanvasView.moveTo(t, ux.coerceIn(0f, (1f - wide).coerceAtLeast(0f)), uy.coerceAtLeast(0f))
        if (from.block.isBlank && from.block !== into) note.blocks.remove(from.block)
        from.landed()
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        settle(null)
        (views[into.id] as? CanvasView)?.let { it.requestLayout(); it.invalidate() }
        events.changed()
    }

    /** [nb] put where [s] says: before or after its anchor, or between the paragraphs it's cut at. */
    private fun insertAt(s: Slot, nb: Block) {
        val a = s.anchor
        if (a == null || a !in note.blocks) {
            // At the end, but above an empty last line (it stays the line to write on).
            val end = note.blocks.lastOrNull()
            if (end != null && end.kind == Block.TEXT && end.text.isBlank()) note.blocks.add(note.blocks.size - 1, nb) else note.blocks.add(nb)
            return
        }
        val i = note.blocks.indexOf(a)
        if (s.at > 0 && a.kind == Block.TEXT && s.at < a.text.length) {
            val t = a.text
            val tail = Block.text(t.substring(s.at), cut(a.spans, s.at, t.length)).also { it.style = a.style }
            val headEnd = s.at - 1
            a.spans = cut(a.spans, 0, headEnd).toMutableList()
            a.text = t.substring(0, headEnd)
            (views[a.id] as? NoteEdit)?.let { setText(it, a) }
            note.blocks.add(i + 1, nb)
            note.blocks.add(i + 2, tail)
        } else note.blocks.add(if (s.after) i + 1 else i, nb)
    }

    // ---- From the canvases ----

    override fun carry(v: CanvasView, t: Any, pic: android.graphics.Bitmap, gx: Float, gy: Float, pad: Float, rawX: Float, rawY: Float) {
        startCarry(Load(from = v, thing = t, pad = pad), pic, gx, gy, rawX, rawY)
    }
    override fun carryTo(rawX: Float, rawY: Float) = moveCarry(rawX, rawY)
    // Landing moves views about: not while the carried thing's own touch is still being handled.
    override fun carryEnd(drop: Boolean) { post { endCarry(drop) } }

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
    fun unpick() { for (o in views.values) (o as? CanvasView)?.select(null); unframe() }

    fun release() {
        for (o in views.values) (o as? CanvasView)?.release()
        for (o in views.values) (o as? VideoHolder)?.card?.release()
    }

    private companion object {
        const val CUT_LIST = 100
        const val CUT_RULE = 101
        const val CUT_NUMBERED = 102
    }
}
