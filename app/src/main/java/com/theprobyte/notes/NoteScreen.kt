package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Outline
import android.graphics.RectF
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The body of a text note: tells the page when the selection moves, so the formatting row can show. */
@SuppressLint("ViewConstructor")
class NoteEdit(ctx: Context) : EditText(ctx) {
    /** Set after it's made: EditText reports a selection while it's still being built. */
    var onSelection: ((Int, Int) -> Unit)? = null
    /** A quote: a soft bar down its left side. */
    var bar = false
        set(v) { field = v; invalidate() }
    private val barPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val barRect = android.graphics.RectF()
    private fun drawBar(canvas: android.graphics.Canvas) {
        if (bar) {
            val d = resources.displayMetrics.density
            barPaint.color = Retro.withAlpha(Retro.MUSTARD, 0.75f)
            barRect.set(scrollX + 2 * d, scrollY + 3 * d, scrollX + 5 * d, scrollY + height - 3 * d)
            canvas.drawRoundRect(barRect, 2 * d, 2 * d, barPaint)
        }
    }
    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onSelection?.invoke(selStart, selEnd)
        lastMove = android.os.SystemClock.uptimeMillis()
        invalidate()
    }

    // The cursor glides where it goes (down to the next line, along as you type, to where you tap)
    // instead of jumping there, and blinks once it's still. Drawn here in place of Android's own.
    private val caretPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val caretRect = android.graphics.RectF()
    private val caretK = Motion.follow(1f)
    private var caretRun: Motion.Runner? = null
    private var fromX = Float.NaN
    private var fromTop = 0f
    private var fromBottom = 0f
    private var toX = Float.NaN
    private var toTop = 0f
    private var toBottom = 0f
    private var lastMove = 0L
    private val blink = Runnable { invalidate() }

    init { isCursorVisible = false }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        // Arriving in a field, the cursor starts where it lands (it glides only within the field).
        toX = Float.NaN
        lastMove = android.os.SystemClock.uptimeMillis()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(blink)
        caretRun?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        drawBar(canvas)
        super.onDraw(canvas)
        caret(canvas)
    }

    private fun caret(c: android.graphics.Canvas) {
        val at = selectionStart
        val l = layout
        if (!hasFocus() || at < 0 || at != selectionEnd || l == null) { removeCallbacks(blink); return }
        val line = l.getLineForOffset(at)
        val base = l.getLineBaseline(line) + totalPaddingTop.toFloat()
        val x = l.getPrimaryHorizontal(at) + totalPaddingLeft
        val top = base + paint.ascent()
        val bottom = base + paint.descent()
        if (toX.isNaN() || !Motion.on) {
            fromX = x; fromTop = top; fromBottom = bottom
            toX = x; toTop = top; toBottom = bottom
            caretK.snap(1f)
        } else if (x != toX || top != toTop) {
            // From where it shows now to the new place.
            val k = caretK.value
            fromX += (toX - fromX) * k; fromTop += (toTop - fromTop) * k; fromBottom += (toBottom - fromBottom) * k
            toX = x; toTop = top; toBottom = bottom
            caretK.snap(0f)
            caretK.to(1f)
            caretRun?.cancel()
            caretRun = Motion.run(this, caretK, { invalidate() }, { caretRun = null })
        }
        val k = caretK.value
        val cx = fromX + (toX - fromX) * k
        val ct = fromTop + (toTop - fromTop) * k
        val cb = fromBottom + (toBottom - fromBottom) * k
        // Still: on for half a second, off for half, starting from the last move.
        val since = android.os.SystemClock.uptimeMillis() - lastMove
        val moving = caretRun != null
        val shown = moving || (since % 1000L) < 500L
        if (shown) {
            val d = resources.displayMetrics.density
            caretPaint.color = Retro.MUSTARD
            caretRect.set(cx - 1f * d, ct, cx + 1f * d, cb)
            c.drawRoundRect(caretRect, 1f * d, 1f * d, caretPaint)
        }
        removeCallbacks(blink)
        if (!moving) postDelayed(blink, 500L - since % 500L)
    }
}

/** A text field for a note: Outfit, warm ink, no box; the keyboard learns your words as it does anywhere else. */
fun noteField(e: EditText, hint: String, sp: Float, multiline: Boolean) {
    e.background = null
    e.hint = hint
    e.setHintTextColor(Retro.FAINT)
    e.setTextColor(Retro.INK)
    e.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    e.setPadding(0, 0, 0, 0)
    e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or
        (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
    e.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or (if (multiline) 0 else EditorInfo.IME_ACTION_NEXT)
    if (!multiline) { e.setHorizontallyScrolling(false); e.maxLines = Int.MAX_VALUE }
    e.typeface = Fonts.body
    e.highlightColor = Retro.withAlpha(Retro.MUSTARD, 0.4f)
    e.setLineSpacing(0f, 1.22f)
}

/**
 * A note, open. Opened from its card it grows out of it as a pane of glass over the board (which
 * frosts behind it) and shrinks back into it when you leave; a new note grows out of the + button.
 *
 * The title, then its words, lists and canvases ([BlockEditor]) fill the page. The dock at the bottom
 * holds undo and redo, what you can add (a list, photos, the camera, a drawing, a voice note: always there),
 * and the panel button (tap it or pull it up for everything about the note: [NotePanel]). Select some words and the formatting row slides in;
 * pick a photo and the dock holds what you can do to it; draw, and it holds the pens.
 * Changes keep themselves as you type. Swipe back (or the faint arrow at the top) to leave.
 */
@SuppressLint("ViewConstructor")
class NoteScreen(host: MainActivity, val note: Note, private val from: RectF? = null, private val card: NoteCard? = null,
                 private val start: String = "", private val isNew: Boolean = false) : Screen(host), BlockEditor.Events {

    companion object {
        /** A new note on its own (from the lock screen, a shortcut, or with no board to grow from). */
        fun fresh(host: MainActivity, kind: String): NoteScreen =
            NoteScreen(host, Note(isList = kind == "list").also { it.color = NoteColor.forNew(host); it.colourSet = true; it.order = Order.top(Store.all()) }, start = kind, isNew = true)
    }

    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = false)
    private val glow = NoteGlow(d)
    private val col = page.content
    private val trash = note.inTrash
    private val head = Ui.hbox(context)
    private val chips = Flow(context, (8 * d).toInt(), (8 * d).toInt())
    private val titleField = EditText(context)
    private val editor = BlockEditor(context, host, note, trash, this)
    private val body = android.widget.FrameLayout(context)

    // Dock rows: formatting (while words are selected), and one of: the usual row, recording, a picked photo's tools, the pens.
    private val formatRow = Ui.hbox(context)
    private val formatButtons = LinkedHashMap<Int, TextView>()
    private val styleCells = Ui.hbox(context)
    private val sizeCells = Ui.hbox(context)
    private var bodyCell: TextView? = null
    // While you're in a list: end it (the words carry on below), or untick everything.
    private val listRow = Ui.hbox(context)
    private var listBar: View? = null
    private var untickPill: TextView? = null
    private var tickPill: TextView? = null
    private var numberPill: TextView? = null
    private var clearPill: HoldPill? = null
    // While typing an item: things this list has held before ("mi" offers "Milk"), as pills.
    private val suggestRow = Ui.hbox(context)
    private var suggestShown = false
    private var pastItems: List<String> = emptyList()
    private var listShown = false
    // Rows picked in a list (hold an item's words and drag past its row), and the dock's row for them.
    private var rowsList: ChecklistView? = null
    private var rowsBar: View? = null
    private var rowsCount: TextView? = null
    private var rowsTick: TextView? = null
    private val focusWatch = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, now ->
        // Tapping into words lets go of a picked photo, drawing or words on a canvas.
        if (now is android.widget.EditText && picked != null) editor.unpick()
        listFocus(now); if (now !is NoteEdit) { showSmart(null); offerTitles(null, 0) }
    }
    // With the cursor on a link, a number, a place or a time: open it, call it, or set a reminder for it.
    private val smartRow = Ui.hbox(context)
    private var smartPill: TextView? = null
    // Beside a time's reminder: the same time as a new event in the calendar app (if there is one).
    private var calendarPill: TextView? = null
    private var smartFound: Smart.Found? = null
    private var smartEdit: NoteEdit? = null
    private var smartShown = false
    // Typing "[[": the notes' titles to link to.
    private val titlePills = TitlePills(context) { t -> writeLink(t) }
    private var linking: NoteEdit? = null
    private var titlesShown = false
    // An overdue reminder: Done or Tomorrow, right above the dock.
    private val dueRow = Ui.hbox(context)
    // Finding words in the note.
    private val findRow = Ui.hbox(context)
    private val findField = Ui.input(context, "Find in this note")
    private val findCount = Ui.text(context, "", 13f, Fonts.mono, Retro.DIM)
    private var hits: List<BlockEditor.Hit> = emptyList()
    private var hitAt = 0
    private var finding = false
    /** Opened from search: what was searched for, to find in the note once it's open. */
    private var pendingFind: String? = null
    /** Opened from Links: where the address is, for the cursor to land on. */
    private var pendingLand: BlockEditor.Focus? = null
    /** Opened at a place (from search or Links): where you were last time isn't gone back to. */
    private var aimed = false
    private val recRow = Ui.hbox(context)
    private val recWave = Wave(context).apply { color = Retro.BRICK }
    private val recTime = Ui.text(context, "0:00", 14f, Fonts.mono, Retro.INK)
    private val recLevels = ArrayList<Float>()
    private val recStop = RoundButton(context, Glyphs.G.STOP, filled = true, accent = Retro.BRICK) { stopRecording(keep = true) }.apply { size = 48 }
    /** The room listening: rings behind the page while this note records or one of its voice notes plays. */
    private val rings = VoiceScene(context, this) { soundFrom() }
    private var soundFile: String? = null
    private var soundRow: View? = null
    private val recPause = RoundButton(context, Glyphs.G.PAUSE) { if (Voice.paused) Voice.resume() else Voice.pause() }.apply { size = 48 }
    // Paused, carried on or stopped from the notification: the row follows; a voice note kept there shows here.
    private val recWatch: () -> Unit = { recState() }
    private val recKept: (Note, Attachment) -> Unit = { n, _ -> if (n === note) { refreshVoices(); Buzz.buzz(this, Buzz.Kind.CONFIRM) } }
    private val toolsRow = FrameLayout(context)
    private val photoRow = Ui.hbox(context)
    private val drawRow = Ui.vbox(context)
    private val undoPill = Ui.hbox(context)
    private val undoTool = GlyphTap(context, Glyphs.G.UNDO) { undo() }
    private val redoTool = GlyphTap(context, Glyphs.G.REDO) { redo() }
    private val edited = Ui.text(context, "", 12.5f, Fonts.body, Retro.FAINT)
    // The dock's right end: everything about the note (tap it, or pull it up).
    private val panelButton = RoundButton(context, Glyphs.G.PANEL) { openPanel() }.apply { size = 48; contentDescription = "Everything about this note" }
    // What you can add, always there in one glass capsule: a list, photos, the camera, a drawing, a voice note.
    private val listTool = GlyphTap(context, Glyphs.G.CHECKLIST, Retro.TEAL) { editor.toggleList() }.apply { contentDescription = "List" }
    private val pens = ArrayList<PenChip>()
    private val dots = ArrayList<PenChip>()
    private val drawUndo = GlyphTap(context, Glyphs.G.UNDO) { undo() }
    private val drawRedo = GlyphTap(context, Glyphs.G.REDO) { redo() }

    // The steps behind and ahead (declared above init: it sets the first one).
    private val undos = ArrayList<Snap>()
    private val redos = ArrayList<Snap>()
    private var base: Snap? = null
    private var pending = false
    private var restoring = false
    private val commitLater = Runnable { commit() }
    /** Files undo took out of the note, kept in case redo brings them back. */
    private val gone = ArrayList<Attachment>()

    private var dirty = false
    private var kept = !isNew
    private var loading = true
    private var sheet: Sheet? = null
    private var menu: MenuPop? = null
    private val saver = Runnable { saveNow() }
    private var picked: CanvasView? = null
    private var drawingOn: CanvasView? = null
    private var penAt = 1
    private var inkAt = 0
    private var tool = CanvasView.Tool.PEN
    private val inks = Ink.colors(host)
    private var photoOpen = false

    override val way: Way get() = Way.RISE
    override val glass: Boolean get() = from != null

    init {
        addView(rings, LayoutParams(Ui.MATCH, Ui.MATCH))
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
        page.wash = glow
        glow.color = NoteColor.ALL.getOrElse(note.color) { 0 }
        page.ground = NoteGlow.ground(glow.color)
        col.setPadding((22 * d).toInt(), (22 * d).toInt(), (22 * d).toInt(), (24 * d).toInt())

        // A faint way back at the top (swiping back works too), and the note's pins, reminder and labels.
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(GlyphTap(context, Glyphs.G.BACK, Retro.withAlpha(Retro.INK, 0.4f)) { host.pop() },
            LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { leftMargin = (-10 * d).toInt() })
        head.addView(chips, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (4 * d).toInt() })
        col.addView(head, Ui.lp(bottom = (10 * d).toInt()))

        noteField(titleField, "Title", 27f, multiline = false)
        titleField.typeface = Fonts.display
        titleField.setLineSpacing(0f, 1.05f)
        titleField.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NEXT
        titleField.setOnEditorActionListener { _, _, _ -> editor.focusStart(); true }
        col.addView(titleField, Ui.lp(bottom = (12 * d).toInt()))
        // The words, and the page over them: photos, drawings, videos and voice notes, free of the lines.
        body.clipChildren = false
        body.addView(editor, android.widget.FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        body.addView(editor.page, android.widget.FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        col.addView(body, Ui.lp())
        col.clipChildren = false
        col.clipToPadding = false

        // Tapping the page where there's nothing: somewhere to write right there (under it all, the end,
        // as in a paper notebook; between a photo and a video, a new line between them).
        var tapY = 0f
        @Suppress("ClickableViewAccessibility")
        col.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) tapY = e.y; false }
        col.setOnClickListener {
            if (trash) return@setOnClickListener
            editor.unpick()
            // Anywhere under the words, however far down (past a photo too): lines down to there.
            val y = tapY - body.top
            if (y < 0) editor.focusStart() else if (y >= editor.contentEnd()) editor.tapBelow(y) else editor.tapAt(y)
        }

        buildDock()
        titleField.setText(note.title)
        refreshChips()
        refreshVoices()
        refreshEdited()
        watch()
        loading = false
        if (trash) { titleField.isFocusable = false; titleField.isLongClickable = false }
        base = snap()
        syncUndo()
        restoreSpot()
        loadPastItems()
    }

    // ---- From the editor ----

    override fun changed() {
        if (loading || restoring) return
        dirty = true
        removeCallbacks(saver)
        postDelayed(saver, 700)
        typed()
        // A stroke drawn is a step of its own.
        if (drawingOn != null) commit()
    }

    override fun selection(edit: NoteEdit, a: Int, b: Int) = selectionMoved(edit, a, b)

    override fun picked(c: CanvasView?, thing: Any?) {
        picked = if (thing != null) c else null
        if (drawingOn != null) return
        if (thing != null) fillPickRow(thing)
        showRow(if (thing != null) photoRow else toolsRow)
    }

    override fun open(a: Attachment) = openPhoto(a)

    override fun editDrawing(c: CanvasView, k: Drawing) = draw(c, k)

    override fun editCaption(c: CanvasView, k: Caption?, x: Float, y: Float) {
        if (sheet != null) return
        sheet = CaptionSheet.open(host, this, k?.text ?: "", k?.color ?: if (inkAt == 0) 0 else inks[inkAt]) { words, colour ->
            sheet = null
            val was = k?.text ?: ""
            when {
                k == null && words.isBlank() -> return@open
                k == null -> c.block.captions.add(Caption(x = x.coerceIn(0f, 0.9f), y = y.coerceAtLeast(0f), color = colour, text = words))
                words.isBlank() -> { c.block.captions.remove(k); c.select(null) }
                else -> { k.text = words; k.color = colour }
            }
            if (words != was || k?.color != colour) {
                c.requestLayout(); c.invalidate()
                canvasChanged()
                if (k != null && words.isBlank()) host.undo.show("Words taken off") {
                    c.block.captions.add(k.also { it.text = was }); c.requestLayout(); c.invalidate(); canvasChanged()
                }
            }
        }
    }

    override fun lassoed(c: CanvasView, k: Drawing?) {
        if (k == null) { host.note("Draw a loop round what you want to lift out"); return }
        endDraw()
        c.select(k)
        host.note("Lifted out. Move it, size it, or hold the trash to take it away")
    }

    // ---- History and saving out ----

    /** The last 7 days of this note, on a slider; one can be brought back (and undone). */
    private fun history() {
        commit()
        saveNow()
        HistorySheet(host, note) { old -> bringBack(old) }.show(this)
    }

    private fun bringBack(old: Note) {
        commit()
        // Its photos and voice notes, if they've gone since, come back with it.
        for (a in old.attachments) if (note.attachments.none { it.id == a.id } && gone.none { it.id == a.id }) gone.add(a)
        val o = org.json.JSONObject()
        o.put("title", old.title)
        o.put("blocks", org.json.JSONArray().apply { for (b in old.blocks) put(b.toJson()) })
        o.put("page", old.page.toJson())
        o.put("files", org.json.JSONArray().apply { for (a in old.attachments) put(a.id) })
        base?.let { undos.add(it) }
        redos.clear()
        put(Snap(o.toString(), null, false, 0))
        syncUndo()
        host.undo.show("Brought back") { undo() }
    }

    /** The note as a PDF or Markdown file, to a place you pick. */
    private fun saveOut(pdf: Boolean) {
        commit()
        saveNow()
        Export.toFile(host, note, pdf)
    }

    /** A change on a canvas: kept, and a step for undo. */
    private fun canvasChanged() { dirty = true; saveNow(); commit() }

    override fun received(uris: List<Uri>) = importPhotos(uris)

    // ---- Undo and redo: the note as it was at each pause ----

    /** The title, the blocks and the files as JSON, and where the cursor was. */
    private class Snap(val json: String, val focus: BlockEditor.Focus?, val inTitle: Boolean, val titleAt: Int)

    private fun snap(): Snap {
        editor.flush()
        val o = org.json.JSONObject()
        o.put("title", titleField.text.toString())
        o.put("blocks", org.json.JSONArray().apply { for (b in note.blocks) put(b.toJson()) })
        o.put("page", note.page.toJson())
        o.put("files", org.json.JSONArray().apply { for (a in note.attachments) put(a.id) })
        return Snap(o.toString(), editor.current(), titleField.hasFocus(), titleField.selectionStart)
    }

    private fun typed() {
        if (restoring || loading || base == null) return
        pending = true
        redos.clear()
        removeCallbacks(commitLater)
        postDelayed(commitLater, 650)
        syncUndo()
    }

    /** A pause (or undo): what's there now becomes a step you can go back to. */
    private fun commit() {
        removeCallbacks(commitLater)
        pending = false
        val now = snap()
        val b = base ?: run { base = now; return }
        if (b.json == now.json) { syncUndo(); return }
        undos.add(b)
        if (undos.size > 200) undos.removeAt(0)
        base = now
        syncUndo()
    }

    private fun undo() {
        commit()
        val prev = undos.removeLastOrNull() ?: return
        base?.let { redos.add(it) }
        put(prev)
    }

    private fun redo() {
        commit()
        val next = redos.removeLastOrNull() ?: return
        base?.let { undos.add(it) }
        put(next)
    }

    /** Puts the note back as [s] was: its title, blocks and files (a photo added after it goes again). */
    private fun put(s: Snap) {
        // The lists are made again: rows picked in the old ones are let go (else the row bar acts on a list no longer there).
        dropRows()
        restoring = true
        val o = org.json.JSONObject(s.json)
        titleField.setText(o.optString("title"))
        val blocks = o.getJSONArray("blocks")
        note.blocks = (0 until blocks.length()).map { Block.fromJson(blocks.getJSONObject(it)) }.toMutableList()
        // The page keeps being the same one (its view holds it): what's on it is put back.
        note.page.assign(o.optJSONObject("page")?.let { Block.fromJson(it) } ?: Block.canvas(0f))
        val files = o.getJSONArray("files")
        val ids = (0 until files.length()).map { files.getString(it) }
        val known = HashMap<String, Attachment>()
        for (a in note.attachments) known[a.id] = a
        for (a in gone) known.putIfAbsent(a.id, a)
        // Files taken out since are kept aside, so redo can bring them back.
        for (a in note.attachments) if (a.id !in ids) gone.add(a)
        note.attachments = ids.mapNotNull { known[it] }.toMutableList()
        note.tidyPics()
        val drawing = drawingOn != null
        editor.reset(if (s.inTitle) null else s.focus)
        if (s.inTitle) { titleField.requestFocus(); titleField.setSelection(s.titleAt.coerceIn(0, titleField.text.length)) }
        refreshVoices()
        restoring = false
        base = s
        dirty = true
        saveNow()
        Buzz.buzz(this, Buzz.Kind.SOFT)
        // Still drawing: the page's strokes are back as they were.
        if (drawing) editor.page.canvas.let { c -> c.target = null; c.requestLayout(); c.invalidate() }
        syncUndo()
    }

    private fun syncUndo() {
        val canUndo = undos.isNotEmpty() || pending
        val canRedo = redos.isNotEmpty()
        for (t in listOf(undoTool, drawUndo)) { t.alpha = if (canUndo) 1f else 0.28f; t.isEnabled = canUndo }
        for (t in listOf(redoTool, drawRedo)) { t.alpha = if (canRedo) 1f else 0.28f; t.isEnabled = canRedo }
    }

    // ---- Filling the page from the note ----

    private fun watch() {
        titleField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { if (!loading && !restoring) changed() }
        })
    }

    private fun refreshChips() {
        chips.removeAllViews()
        if (note.pinned) chips.addView(Chip(context, "Pinned", Glyphs.G.PIN_FILLED) { pin(false) })
        if (note.remindAt > 0) {
            val c = Chip(context, Reminders.describe(note), Glyphs.G.BELL) { reminder() }
            c.past = Reminders.overdue(note)
            chips.addView(c)
        }
        for (l in note.labels) chips.addView(Chip(context, l, Glyphs.G.LABEL, Store.labelTint(l)) { labels() })
        if (note.archived) chips.addView(Chip(context, "Archived", Glyphs.G.ARCHIVE) { archive(false) })
        if (trash) {
            val left = ((Store.goesOn(note) - System.currentTimeMillis()) / (24 * 3600 * 1000L)).coerceAtLeast(0)
            chips.addView(Chip(context, if (left < 1) "Deleted for good today" else "Deleted for good in ${left + 1} days", Glyphs.G.TRASH))
        }
    }

    /** Voice notes sit among the note's parts (see BlockEditor's VoiceHolder): each in its place. */
    private fun refreshVoices() = editor.syncVoices()

    private fun refreshEdited() {
        edited.text = if (!kept) "" else "Edited " + when {
            System.currentTimeMillis() - note.edited < 60_000 -> "just now"
            sameDay(note.edited) -> SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(note.edited)).lowercase()
            else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(note.edited))
        }
    }

    private fun sameDay(t: Long): Boolean {
        val f = SimpleDateFormat("yyyyMMdd", Locale.US)
        return f.format(Date(t)) == f.format(Date())
    }

    /** The note changed somewhere else (a photo cropped or taken out on its own page): show it again. */
    fun reload() {
        dropRows()
        loading = true
        editor.reset()
        refreshVoices()
        loading = false
        commit()
    }

    // ---- Keeping it ----

    /** Keeps what's on the page now (leaving, going to the background). */
    fun saveNow() {
        removeCallbacks(saver)
        if (!dirty || trash) return
        dirty = false
        editor.flush()
        note.title = titleField.text.toString()
        // A new note isn't kept until something is in it.
        if (!kept && note.isEmpty) return
        kept = true
        Store.put(context, note)
        refreshEdited()
    }

    private fun keepMeta() {
        // Pins, colours, labels and reminders aren't edits: they don't move the note's "Edited" time.
        if (!kept && note.isEmpty) { refreshChips(); return }
        kept = true
        saveNow()
        Store.put(context, note, touch = false)
        refreshChips()
    }

    // ---- The dock ----

    private fun buildDock() {
        val dock = page.dock
        // Formatting: one glass capsule. Bold, italic, underline, struck through, highlighted, code, and Aa,
        // which turns the capsule to the sizes (body, heading, title) and Clear.
        formatRow.background = Glass(24 * d, d, null, Glass.Depth.WELL)
        formatRow.setPadding((4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
        val swap = FrameLayout(context)
        val cellLp = { LinearLayout.LayoutParams(0, (40 * d).toInt(), 1f) }
        for ((kind, s) in listOf(Span.BOLD to "B", Span.ITALIC to "I", Span.UNDERLINE to "U", Span.STRIKE to "S", Span.HIGHLIGHT to "ab", Span.CODE to "<>")) {
            val t = formatCell(s) { format(kind) }
            t.contentDescription = when (kind) { Span.BOLD -> "Bold"; Span.ITALIC -> "Italic"; Span.UNDERLINE -> "Underline"; Span.STRIKE -> "Struck through"; Span.HIGHLIGHT -> "Highlight"; else -> "Code" }
            when (kind) {
                Span.BOLD -> t.typeface = Fonts.bodyBold
                Span.ITALIC -> t.setTypeface(Fonts.body, android.graphics.Typeface.ITALIC)
                Span.UNDERLINE -> t.paintFlags = t.paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                Span.STRIKE -> t.paintFlags = t.paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                Span.HIGHLIGHT -> t.text = android.text.SpannableString(s).apply { setSpan(HighStyle(), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                Span.CODE -> t.typeface = Fonts.mono
            }
            // Its face, put back each time it's lit.
            t.tag = t.typeface to (if (kind == Span.ITALIC) android.graphics.Typeface.ITALIC else android.graphics.Typeface.NORMAL)
            formatButtons[kind] = t
            styleCells.addView(t, cellLp())
        }
        val aa = formatCell("Aa") { showSizes(true) }.apply { typeface = Fonts.display }
        styleCells.addView(aa, cellLp())
        // Clean up the selected words: capitals, a lone "i", spaces, and spelling the phone is sure of.
        styleCells.addView(GlyphTap(context, Glyphs.G.SPARKLE, Retro.MUSTARD) { cleanSelection() }.apply { contentDescription = "Clean up" },
            LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()))
        sizeCells.addView(formatCell("‹") { showSizes(false) }.apply { setTextColor(Retro.DIM) }, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()))
        bodyCell = formatCell("Body") { size(0) }
        sizeCells.addView(bodyCell, cellLp())
        for ((kind, s) in listOf(Span.H2 to "Heading", Span.H1 to "Title")) {
            val t = formatCell(s) { size(kind) }.apply { typeface = Fonts.display }
            t.tag = t.typeface to android.graphics.Typeface.NORMAL
            formatButtons[kind] = t
            sizeCells.addView(t, cellLp())
        }
        sizeCells.addView(formatCell("Clear") { clearFormat() }.apply { setTextColor(Retro.DIM) }, cellLp())
        sizeCells.visibility = View.GONE
        swap.addView(styleCells, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        swap.addView(sizeCells, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        formatRow.addView(swap, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        formatRow.visibility = View.GONE
        dock.addView(formatRow, Ui.lp(bottom = (10 * d).toInt()))
        val pillLp = { LinearLayout.LayoutParams(Ui.WRAP, (40 * d).toInt()).apply { rightMargin = (6 * d).toInt() } }
        listRow.addView(formatPill("End list") { editor.endList() }, pillLp())
        numberPill = formatPill("Numbered") { editor.listHere()?.let { l -> editor.setNumbered(l, !l.numbered); syncListRow() } }
        listRow.addView(numberPill, pillLp())
        tickPill = formatPill("Tick all") { tickAll() }
        listRow.addView(tickPill, pillLp())
        untickPill = formatPill("Untick all") { untickAll() }
        listRow.addView(untickPill, pillLp())
        clearPill = HoldPill(context, "Remove ticked", Retro.BRICK, 600L, { host.note(it) }) { removeTicked() }
        // The row is 40dp tall: the pill's own 14dp above and below would cut its words in half.
        clearPill?.let { it.setPadding(it.paddingLeft, 0, it.paddingRight, 0) }
        listRow.addView(clearPill, pillLp())
        // More than fits: it slides sideways.
        val listScroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            // More off to the side: the edge fades rather than cutting a pill in half.
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength((28 * d).toInt())
            addView(listRow)
            visibility = View.GONE
        }
        listBar = listScroll
        dock.addView(listScroll, Ui.lp(bottom = (10 * d).toInt()))
        // Rows picked in a list: how many, and what to do with them all.
        val rowsRow = Ui.hbox(context)
        rowsRow.gravity = Gravity.CENTER_VERTICAL
        // Letting go of the picked rows: a small cross first, so "Done" isn't read as ticking them.
        rowsRow.addView(GlyphTap(context, Glyphs.G.CLOSE, Retro.DIM) { rowsList?.clearPicked() }.apply { contentDescription = "Stop picking" },
            LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()))
        rowsCount = Ui.text(context, "", 14f, Fonts.bodyMedium, Retro.DIM).also {
            it.fontFeatureSettings = "tnum"
            it.setPadding((2 * d).toInt(), 0, (10 * d).toInt(), 0)
            rowsRow.addView(it, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        }
        rowsRow.addView(formatPill("Copy") { copyRows(cut = false) }, pillLp())
        rowsRow.addView(formatPill("Cut") { copyRows(cut = true) }, pillLp())
        rowsTick = formatPill("Tick") { rowsDo { l -> val on = !l.pickedItems().all { it.checked }; l.tickPicked(); val n = l.pickedItems().size; (if (n == 1) "1 item " else "$n items ") + (if (on) "ticked" else "unticked") } }
        rowsRow.addView(rowsTick, pillLp())
        rowsRow.addView(formatPill("Clean up") { cleanRows() }, pillLp())
        rowsRow.addView(HoldPill(context, "Remove", Retro.BRICK, 600L, { host.note(it) }) {
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            rowsDo { l -> val n = l.pickedItems().size; l.removePicked(); if (n == 1) "1 item taken out" else "$n items taken out" }
        }.also { it.setPadding(it.paddingLeft, 0, it.paddingRight, 0) }, pillLp())
        val rowsScroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength((28 * d).toInt())
            addView(rowsRow)
            visibility = View.GONE
        }
        rowsBar = rowsScroll
        dock.addView(rowsScroll, Ui.lp(bottom = (10 * d).toInt()))
        suggestRow.visibility = View.GONE
        dock.addView(suggestRow, Ui.lp(bottom = (10 * d).toInt()))
        smartPill = formatPill("") { smartFound?.let { act(it) } }
        smartRow.addView(smartPill, LinearLayout.LayoutParams(Ui.WRAP, (40 * d).toInt()))
        calendarPill = formatPill("Calendar") { smartFound?.let { Calendars.add(host, it.at, smartLine(it)) } }
        smartRow.addView(calendarPill, LinearLayout.LayoutParams(Ui.WRAP, (40 * d).toInt()).apply { leftMargin = (6 * d).toInt() })
        smartRow.visibility = View.GONE
        dock.addView(smartRow, Ui.lp(bottom = (10 * d).toInt()))
        titlePills.visibility = View.GONE
        dock.addView(titlePills, Ui.lp(bottom = (10 * d).toInt()))
        dueRow.addView(formatPill("Done") { dueDone(false) }, LinearLayout.LayoutParams(Ui.WRAP, (40 * d).toInt()).apply { rightMargin = (6 * d).toInt() })
        dueRow.addView(formatPill("Tomorrow") { dueDone(true) }, LinearLayout.LayoutParams(Ui.WRAP, (40 * d).toInt()))
        dueRow.visibility = if (!trash && Reminders.overdue(note)) View.VISIBLE else View.GONE
        dock.addView(dueRow, Ui.lp(bottom = (10 * d).toInt()))
        buildFind(dock)

        // Recording.
        val dot = View(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Retro.BRICK) }
        }
        recRow.addView(RoundButton(context, Glyphs.G.CLOSE) { stopRecording(keep = false) }.apply { size = 48 })
        val well = Ui.hbox(context)
        well.background = Glass(24 * d, d, null, Glass.Depth.WELL)
        well.setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0)
        well.addView(dot, LinearLayout.LayoutParams((10 * d).toInt(), (10 * d).toInt()))
        well.addView(recWave, LinearLayout.LayoutParams(0, (28 * d).toInt(), 1f).apply { leftMargin = (10 * d).toInt(); rightMargin = (10 * d).toInt() })
        well.addView(recTime)
        recRow.addView(well, LinearLayout.LayoutParams(0, (48 * d).toInt(), 1f).apply { leftMargin = (8 * d).toInt(); rightMargin = (8 * d).toInt() })
        recRow.addView(recPause, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { rightMargin = (8 * d).toInt() })
        recRow.addView(recStop)
        recRow.visibility = View.GONE
        dock.addView(recRow, Ui.lp())
        recRow.tag = dot

        if (trash) {
            val row = Ui.hbox(context)
            row.addView(HoldPill(context, "Hold to delete for good", Retro.BRICK, 900L, { host.note(it) }) { deleteForever() }
                .apply { glyph = Glyphs.G.TRASH }, LinearLayout.LayoutParams(0, (52 * d).toInt(), 1f).apply { rightMargin = (10 * d).toInt() })
            row.addView(Ui.button(context, "Restore", filled = true, glyph = Glyphs.G.RESTORE) { restore() }, LinearLayout.LayoutParams(Ui.WRAP, (52 * d).toInt()))
            dock.addView(row, Ui.lp())
            return
        }

        // The usual row: undo and redo on the left, what you can add in the middle (always there), and on
        // the right the button for everything about the note (tap it or pull it up).
        undoPill.background = Glass(22 * d, d, null, Glass.Depth.WELL)
        undoPill.setPadding((4 * d).toInt(), (2 * d).toInt(), (4 * d).toInt(), (2 * d).toInt())
        undoPill.addView(undoTool, LinearLayout.LayoutParams((42 * d).toInt(), (40 * d).toInt()))
        undoPill.addView(redoTool, LinearLayout.LayoutParams((42 * d).toInt(), (40 * d).toInt()))
        val kit = Ui.hbox(context)
        kit.background = Glass(22 * d, d, null, Glass.Depth.WELL)
        kit.setPadding((4 * d).toInt(), (2 * d).toInt(), (4 * d).toInt(), (2 * d).toInt())
        val cell = { LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()) }
        kit.addView(listTool, cell())
        kit.addView(GlyphTap(context, Glyphs.G.IMAGE, Retro.ORANGE) { choosePhotos() }.apply { contentDescription = "Photos" }, cell())
        kit.addView(GlyphTap(context, Glyphs.G.CAMERA, Retro.MUSTARD) { takePhoto() }.apply { contentDescription = "Camera" }, cell())
        kit.addView(GlyphTap(context, Glyphs.G.BRUSH, 0xFFC98BB0.toInt()) { draw() }.apply { contentDescription = "Draw" }, cell())
        kit.addView(GlyphTap(context, Glyphs.G.MIC, Retro.AVOCADO) { record() }.apply { contentDescription = "Voice note" }, cell())
        val bar = Ui.hbox(context)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.addView(undoPill, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        bar.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(kit, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        bar.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(panelButton, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        pullUp(panelButton)
        toolsRow.addView(bar, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.CENTER_VERTICAL))
        toolsRow.minimumHeight = (54 * d).toInt()
        dock.addView(toolsRow, Ui.lp())

        // Something picked on a canvas: its tools (see fillPickRow).
        photoRow.gravity = Gravity.CENTER_VERTICAL
        photoRow.visibility = View.GONE
        dock.addView(photoRow, Ui.lp())

        // Drawing: undo and redo, the pens and the eraser; then the lasso, words, the colours, and done.
        val tools = Ui.hbox(context)
        tools.gravity = Gravity.CENTER_VERTICAL
        val pill = Ui.hbox(context)
        pill.background = Glass(22 * d, d, null, Glass.Depth.WELL)
        pill.setPadding((4 * d).toInt(), (2 * d).toInt(), (4 * d).toInt(), (2 * d).toInt())
        pill.addView(drawUndo, LinearLayout.LayoutParams((38 * d).toInt(), (40 * d).toInt()))
        pill.addView(drawRedo, LinearLayout.LayoutParams((38 * d).toInt(), (40 * d).toInt()))
        tools.addView(pill)
        tools.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        fun chipLp() = LinearLayout.LayoutParams((42 * d).toInt(), (42 * d).toInt()).apply { leftMargin = (3 * d).toInt() }
        for ((i, p) in Ink.PENS.withIndex()) {
            val chip = PenChip(context, p, null) { choosePen(i) }
            pens.add(chip)
            tools.addView(chip, chipLp())
        }
        val rubber = PenChip(context, null, null) { chooseTool(CanvasView.Tool.ERASE) }
        pens.add(rubber)
        tools.addView(rubber, chipLp())
        drawRow.addView(tools, Ui.lp(bottom = (10 * d).toInt()))
        val colours = Ui.hbox(context)
        colours.gravity = Gravity.CENTER_VERTICAL
        val lasso = PenChip(context, null, null, Glyphs.G.LASSO) { chooseTool(CanvasView.Tool.LASSO) }
        val words = PenChip(context, null, null, Glyphs.G.TYPE) { chooseTool(CanvasView.Tool.WORDS) }
        pens.add(lasso); pens.add(words)
        colours.addView(lasso, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()))
        colours.addView(words, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { leftMargin = (3 * d).toInt(); rightMargin = (6 * d).toInt() })
        for ((i, c) in inks.withIndex()) {
            val chip = PenChip(context, null, c) { chooseInk(i) }
            dots.add(chip)
            colours.addView(chip, LinearLayout.LayoutParams(0, (32 * d).toInt(), 1f))
        }
        colours.addView(RoundButton(context, Glyphs.G.CHECK, filled = true) { endDraw() }.apply { size = 52 },
            LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (6 * d).toInt() })
        drawRow.addView(colours, Ui.lp())
        drawRow.visibility = View.GONE
        dock.addView(drawRow, Ui.lp())
        syncPens()
    }

    /** One of the dock's rows in place of the others, rising in on the house spring. */
    private fun showRow(row: View) {
        for (r in listOf(toolsRow, photoRow, drawRow, recRow)) if (r !== row && r.visibility == View.VISIBLE) Motion.put(r, false)
        if (row.visibility != View.VISIBLE) Motion.show(row, true)
    }

    /** One of the formatting capsule's cells: words or a letter, lit with a soft mustard wash when it's on. */
    private fun formatCell(s: String, onTap: () -> Unit): TextView {
        val t = TextView(context)
        t.text = s
        t.gravity = Gravity.CENTER
        t.setTextColor(Retro.INK)
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        t.isSingleLine = true
        Ui.pressable(t)
        t.isFocusable = false
        t.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onTap() }
        return t
    }

    private fun lightCell(t: TextView, on: Boolean) {
        t.background = if (on) android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 20 * d; setColor(Retro.withAlpha(Retro.MUSTARD, 0.24f))
        } else null
        t.setTextColor(if (on) Retro.blend(Retro.INK, Retro.MUSTARD, 0.55f) else Retro.INK)
    }

    /** The capsule turns to the sizes (or back to the styles). */
    private fun showSizes(on: Boolean) {
        if (on == (sizeCells.visibility == View.VISIBLE && sizeCells.alpha > 0.5f)) return
        Motion.show(styleCells, !on, 0f)
        Motion.show(sizeCells, on, 0f)
    }

    /** The selected lines as body words, a heading or a title. */
    private fun size(kind: Int) {
        val f = formatting ?: return
        val a = minOf(f.selectionStart, f.selectionEnd)
        val b = maxOf(f.selectionStart, f.selectionEnd)
        if (a < 0 || a == b) return
        val on = Format.active(f.text, a, b)
        when {
            kind == 0 -> { if (Span.H1 in on) format(Span.H1) else if (Span.H2 in on) format(Span.H2) }
            kind !in on -> format(kind)
        }
    }

    private fun formatPill(s: String, onTap: () -> Unit): TextView {
        val t = TextView(context)
        t.text = s
        t.gravity = Gravity.CENTER
        t.setTextColor(Retro.INK)
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        t.setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
        Ui.paintPill(t, false)
        Ui.pressable(t)
        // Pressing it mustn't take the focus (and so the selection) away from the words.
        t.isFocusable = false
        t.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onTap() }
        return t
    }

    private var formatShown = false
    private var formatting: NoteEdit? = null

    private fun selectionMoved(e: NoteEdit, a: Int, b: Int) {
        if (loading) return
        smartEdit = e
        showSmart(if (a == b && a >= 0 && e.hasFocus() && !trash) editor.smartAt(e, a) else null)
        offerTitles(if (a == b && e.hasFocus() && !trash) e else null, a)
        // In a list item: links and times only (an item keeps no formatting).
        val show = a != b && e.hasFocus() && editor.blockOf(e)?.kind != Block.LIST
        if (show) {
            formatting = e
            val on = Format.active(e.text, minOf(a, b), maxOf(a, b))
            for ((k, t) in formatButtons) {
                lightCell(t, k in on)
                (t.tag as? Pair<*, *>)?.let { (face, style) -> t.setTypeface(face as? android.graphics.Typeface, style as Int) }
            }
            bodyCell?.let { lightCell(it, Span.H1 !in on && Span.H2 !in on) }
        } else if (formatting !== e && formatting?.hasFocus() == true) return
        if (show == formatShown) return
        formatShown = show
        // Each time it comes up, it starts at the styles.
        if (show) { Motion.put(styleCells, true); Motion.put(sizeCells, false) }
        Motion.show(formatRow, show, 12f)
    }

    private fun format(kind: Int) {
        val f = formatting ?: return
        val e = f.text
        val a = minOf(f.selectionStart, f.selectionEnd)
        val b = maxOf(f.selectionStart, f.selectionEnd)
        if (a < 0 || a == b) return
        if (kind == Span.H1 || kind == Span.H2) Format.heading(e, a, b, kind) else Format.toggle(e, a, b, kind)
        // Formatting doesn't change the words; count it here.
        changed()
        selectionMoved(f, a, b)
        f.invalidate()
        f.requestLayout()
    }

    private fun clearFormat() {
        val f = formatting ?: return
        val a = minOf(f.selectionStart, f.selectionEnd)
        val b = maxOf(f.selectionStart, f.selectionEnd)
        if (a < 0 || a == b) return
        Format.clear(f.text, a, b)
        changed()
        selectionMoved(f, a, b)
        f.requestLayout()
    }

    /**
     * The selected words cleaned up: sentences start with a capital, a lone "i" is "I", spaces are tidied,
     * then words the phone's spell checker is sure are slips are put right. Links, emails and code are left
     * alone and formatting stays on its words. One step back with undo.
     */
    private fun cleanSelection() {
        val f = formatting ?: return
        val e = f.text
        var a = minOf(f.selectionStart, f.selectionEnd)
        var b = maxOf(f.selectionStart, f.selectionEnd)
        if (a < 0 || a == b) return
        // Whole words, and no spaces at the end that the next word needs.
        while (a > 0 && e[a - 1].isLetterOrDigit()) a--
        while (b < e.length && e[b].isLetterOrDigit()) b++
        while (b > a && e[b - 1] == ' ' && b < e.length && e[b] != '\n') b--
        val lead = run { var i = a - 1; while (i >= 0 && e[i] == ' ') i--; i < 0 || e[i] == '\n' || e[i] in ".!?" }
        commit()
        fun kept(): BooleanArray {
            val t = e.substring(a, b)
            return Tidy.kept(t, Format.read(e).filter { it.kind == Span.CODE }.map { Span(it.start - a, it.end - a, it.kind) })
        }
        fun put(fixes: List<Tidy.Fix>) {
            for (x in fixes.sortedByDescending { it.start }) {
                e.replace(a + x.start, a + x.end, x.to)
                b += x.to.length - (x.end - x.start)
            }
        }
        var any = false
        repeat(3) {
            val fixes = Tidy.rules(e.substring(a, b), kept(), lead)
            if (fixes.isEmpty()) return@repeat
            put(fixes); any = true
        }
        f.setSelection(a, b)
        val sp = Tidy.Speller(context)
        val before = e.toString()
        val done = { spelled: Int, heard: Boolean ->
            if (any || spelled > 0) {
                commit()
                changed()
                Buzz.buzz(this, Buzz.Kind.CONFIRM)
                host.undo.show(Tidy.said(spelled)) { undo() }
            } else host.note(Tidy.already(heard))
        }
        if (!sp.there) { done(0, false); return }
        sp.check(listOf(e.substring(a, b) to kept()), {}) { all ->
            val fixes = all.firstOrNull().orEmpty()
            // Only if the words are still as they were when the checker read them.
            if (fixes.isEmpty() || !isAttachedToWindow || f.text.toString() != before) { done(0, sp.answered); return@check }
            put(fixes)
            f.setSelection(a, b.coerceAtMost(e.length))
            done(fixes.size, true)
        }
    }

    // ---- The panel: everything about the note ----

    /** Pulling [v] up opens the panel too (a tap still taps). */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun pullUp(v: View) {
        val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var fired = false
        v.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) fired = false
            if (fired) return@setOnTouchListener true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    Motion.squeeze(v, 0.9f); Press.light(v, e.x, e.y, true)
                }
                MotionEvent.ACTION_MOVE -> {
                    Press.follow(v, e.x, e.y)
                    val up = downY - e.rawY
                    if (up > slop + 8 * d && up > kotlin.math.abs(e.rawX - downX)) {
                        // Once pulled, the rest of the touch is the pull's, not a tap.
                        fired = true
                        val c = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                        v.onTouchEvent(c)
                        c.recycle()
                        Motion.squeeze(v, 1f); Press.light(v, e.x, e.y, false)
                        Buzz.buzz(v, Buzz.Kind.TICK)
                        openPanel()
                        return@setOnTouchListener true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { Motion.squeeze(v, 1f); Press.light(v, e.x, e.y, false) }
            }
            false
        }
    }

    /** Everything about the note, pulled up from the dock. */
    private fun openPanel() {
        if (sheet?.parent != null || menu != null) return
        editor.current()
        host.hideKeyboard()
        val p = NotePanel(context, note, edited.text.toString(), object : NotePanel.Does {
            override fun colour(c: Int) { setColour(c) }
            override fun reminder() = this@NoteScreen.reminder()
            override fun labels() = this@NoteScreen.labels()
            override fun send() = share()
            override fun find() = openFind()
            override fun cleanUp() = cleanNote()
            override fun lock(on: Boolean) { saveNow(); Locks.setLocked(host, note, on) }
            override fun capsule() = this@NoteScreen.capsule()
            override fun history() = this@NoteScreen.history()
            override fun jumpTo() = jumpMenu()
            override fun trash() = toTrash()
            override fun say(s: String) = host.note(s)
        }) { }
        sheet = p
        addView(p, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        p.open()
    }

    // ---- Jumping to a heading ----

    /** The note's headings (big and small), in order. */
    private fun headings(): List<Block> = note.blocks.filter { it.kind == Block.TEXT && (it.style == Block.H1 || it.style == Block.H2) && it.text.isNotBlank() }

    /** The headings in a list over the dock; tap one and the note scrolls it to near the top. */
    private fun jumpMenu() {
        if (menu != null) return
        editor.flush()
        val rows = headings().map { b ->
            val line = b.text.trim().lineSequence().first().let { if (it.length > 26) it.take(25).trimEnd() + "…" else it }
            MenuPop.Row(if (b.style == Block.H2) "   $line" else line, if (b.style == Block.H1) Glyphs.G.HEADING else Glyphs.G.TEXT, Retro.TEAL) { jumpTo(b) }
        }
        if (rows.isEmpty()) return
        host.hideKeyboard()
        menu = MenuPop(context, panelButton, rows, { host.note(it) }, { menu = null })
        menu?.open(this)
    }

    private fun jumpTo(b: Block) {
        val v = editor.viewOf(b) ?: return
        val r = android.graphics.Rect(0, 0, v.width, v.height)
        page.scroll.offsetDescendantRectToMyCoords(v, r)
        Buzz.buzz(this, Buzz.Kind.SOFT)
        page.scroll.smoothScrollTo(0, (r.top - 24 * d).toInt().coerceAtLeast(0))
    }

    // ---- Photos and GIFs ----

    private fun takePhoto() {
        host.takePhoto { f ->
            if (f == null) return@takePhoto
            Media.importImageFile(context, f) { a -> f.delete(); addPhotos(listOfNotNull(a)) }
        }
    }

    private fun choosePhotos() {
        host.pickPhotos(videos = true) { uris -> importPhotos(uris) }
    }

    private fun importPhotos(all: List<Uri>) {
        // A video becomes a GIF first, on its own page; more than one go one after another.
        val (videos, uris) = all.partition { Media.isVideo(context, it) }
        if (videos.isNotEmpty()) gifFrom(videos)
        if (uris.isEmpty()) return
        val got = ArrayList<Attachment>()
        var left = uris.size
        for (u in uris) Media.importImage(context, u) { a ->
            if (a != null) got.add(a)
            if (--left == 0) addPhotos(got)
        }
    }

    /** Each video in turn, made into a GIF on its own page; each GIF lands on the canvas like a photo. */
    private fun gifFrom(videos: List<Uri>) {
        val u = videos.firstOrNull() ?: return
        host.hideKeyboard()
        saveNow()
        host.push(VideoGifScreen(host, u) { a ->
            // Leaving one without a GIF leaves the rest too.
            if (a != null) { addPhotos(listOf(a)); if (videos.size > 1) post { gifFrom(videos.drop(1)) } }
        })
    }

    /** Photos (or GIFs) go on the canvas at the cursor, or a new one there. */
    private fun addPhotos(list: List<Attachment>) {
        if (list.isEmpty()) { host.note("Couldn't read that photo"); return }
        commit()
        note.attachments.addAll(list)
        // Laid out on their own first, then put on the page under the line you're on, with room made for them.
        val set = Block.canvas(0f)
        for (a in list) Arrange.place(set, a, note)
        val w = editor.width.coerceAtLeast(1)
        // How tall they are together, measured before they're put out of sight.
        val tall = Arrange.bottom(set, note) * w
        val at = set.pics.map { it.y }
        // Out of sight till then (and not put anywhere else meanwhile).
        set.offset(BlockEditor.HIDDEN)
        note.page.pics.addAll(set.pics)
        editor.room(tall + 12 * d) { y ->
            for ((i, p) in set.pics.withIndex()) p.y = at[i] + y / w
            editor.page.canvas.requestLayout()
            editor.page.canvas.invalidate()
            editor.page.requestLayout()
            dirty = true
            saveNow()
            commit()
            post { revealY(y, tall) }
            // Picked as soon as it's there, ready to move or size (tap off it to type).
            set.pics.firstOrNull()?.let { p -> post { if (p in note.page.pics) editor.page.canvas.select(p) } }
        }
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
    }

    /** Scrolls so the page from [y] (pixels down the words), [tall] high, is in view. */
    private fun revealY(y: Float, tall: Float) {
        val r = android.graphics.Rect(0, y.toInt(), 1, (y + tall).toInt())
        page.scroll.offsetDescendantRectToMyCoords(editor, r)
        val sv = page.scroll
        val top = r.top - (80 * d).toInt()
        val bottom = r.bottom - sv.height + sv.paddingBottom + (40 * d).toInt()
        if (r.top < sv.scrollY + 60 * d || r.bottom > sv.scrollY + sv.height - sv.paddingBottom) sv.smoothScrollTo(0, maxOf(0, minOf(top, maxOf(bottom, 0))))
    }

    /** Scrolls so [v] is in view. */
    private fun reveal(v: View) {
        val r = android.graphics.Rect(0, 0, v.width, v.height)
        page.scroll.offsetDescendantRectToMyCoords(v, r)
        val sv = page.scroll
        val top = r.top - (80 * d).toInt()
        val bottom = r.bottom - sv.height + sv.paddingBottom + (40 * d).toInt()
        if (r.top < sv.scrollY + 60 * d || r.bottom > sv.scrollY + sv.height - sv.paddingBottom) sv.smoothScrollTo(0, maxOf(0, minOf(top, maxOf(bottom, 0))))
    }

    /** The dock's tools for what's picked: done, a hint, then what suits it, and hold the bin to take it away. */
    private fun fillPickRow(thing: Any) {
        photoRow.removeAllViews()
        // No Done button: tapping anywhere off it lets it go.
        val hint = when (thing) {
            is Drawing -> "Drag to move, corners to size, tap to draw on it. Tap off it when you're done"
            is Caption -> "Drag to move, corners to size, tap to change. Tap off it when you're done"
            else -> "Drag to move, corners to size. Tap off it when you're done"
        }
        photoRow.addView(Ui.text(context, hint, 12.5f, Fonts.body, Retro.DIM).apply { maxLines = 3 },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (6 * d).toInt(); rightMargin = (8 * d).toInt() })
        fun gap() = LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (6 * d).toInt() }
        fun add(v: View) = photoRow.addView(v, gap())
        when (thing) {
            is Pic -> {
                add(RoundButton(context, Glyphs.G.CROP) { (picked?.selected as? Pic)?.let { p -> note.attachment(p.id)?.let { openPhoto(it, crop = true) } } }.apply { size = 48 })
                add(RoundButton(context, Glyphs.G.WIDTH) { picked?.fitWidth() }.apply { size = 48 })
                if (picked?.overlapsAnother() == true) add(frontButton())
            }
            is Drawing -> {
                add(RoundButton(context, Glyphs.G.PEN) { val c = picked; if (c != null) draw(c, thing) }.apply { size = 48 })
                if (picked?.overlapsAnother() == true) add(frontButton())
            }
            is Caption -> {
                add(RoundButton(context, Glyphs.G.EDIT) { val c = picked; if (c != null) editCaption(c, thing, thing.x, thing.y) }.apply { size = 48 })
            }
        }
        val what = when (thing) { is Drawing -> "this drawing"; is Caption -> "these words"; else -> "this photo" }
        add(HoldRound(context, Glyphs.G.TRASH, Retro.BRICK, 500L, { host.note("Hold to take $what away") }) { removePicked() }.apply { size = 48 })
    }

    /** Over or under something else on the canvas: brings it on top (and says so). */
    private fun frontButton() = RoundButton(context, Glyphs.G.LAYERS) { picked?.toFront(); host.note("On top") }.apply {
        size = 48; contentDescription = "Bring to the front"
    }

    // A tap anywhere off a picked photo, drawing or words lets it go (the dock's tools for it don't).
    private var offFrom: CanvasView? = null
    private var frameOff = false
    private var rowsOff = false
    private var onlyLetGo = false
    private var offX = 0f
    private var offY = 0f
    private val spot = IntArray(2)

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val c = picked
            // Off the picked thing itself (and its corners and knob), not just off the page it's on.
            val sel = c?.selected
            offFrom = if (c != null && sel != null && drawingOn == null && !c.rectOnScreen(sel).apply { inset(-44 * d, -64 * d) }.contains(e.rawX, e.rawY) && !over(page.dock, e)) c else null
            // A framed video or voice note: a tap anywhere else lets it go.
            frameOff = editor.framedView?.let { f -> !over(f, e) && !over(page.dock, e) } ?: false
            // Rows picked in a list: a tap off the list lets them go.
            rowsOff = rowsList?.let { l -> !over(l, e) && !over(page.dock, e) } ?: false
            // A tap off it only lets it go (no cursor, no keyboard): the next tap types. One on another thing picks that.
            onlyLetGo = rowsOff || (offFrom != null || frameOff) && !over(head, e) && !editor.page.claims(e.rawX, e.rawY) && !editor.page.canvas.thingUnder(e.rawX, e.rawY)
            offX = e.rawX; offY = e.rawY
        }
        val tap = kotlin.math.hypot(e.rawX - offX, e.rawY - offY) < android.view.ViewConfiguration.get(context).scaledTouchSlop
        if (e.actionMasked == MotionEvent.ACTION_UP && tap && onlyLetGo) {
            val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            if (offFrom != null && picked === offFrom) editor.unpick()
            if (frameOff) editor.unframe()
            if (rowsOff) rowsList?.clearPicked()
            offFrom = null
            frameOff = false
            rowsOff = false
            onlyLetGo = false
            return true
        }
        val r = super.dispatchTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            // Only if nothing else was picked by the same tap.
            if (tap && offFrom != null && picked === offFrom) editor.unpick()
            if (tap && frameOff) editor.unframe()
            offFrom = null
            frameOff = false
        }
        if (e.actionMasked == MotionEvent.ACTION_CANCEL) { offFrom = null; onlyLetGo = false }
        return r
    }

    private fun over(v: View, e: MotionEvent): Boolean {
        v.getLocationOnScreen(spot)
        return e.rawX >= spot[0] && e.rawX < spot[0] + v.width && e.rawY >= spot[1] && e.rawY < spot[1] + v.height
    }

    private fun removePicked() {
        val c = picked ?: return
        when (val t = c.selected) {
            is Pic -> removePic(c, t)
            is Drawing -> {
                val at = c.block.drawings.indexOf(t)
                commit()
                c.block.drawings.remove(t)
                editor.unpick()
                c.requestLayout()
                canvasChanged()
                host.undo.show("Drawing taken out") {
                    c.block.drawings.add(at.coerceIn(0, c.block.drawings.size), t)
                    c.requestLayout(); c.invalidate()
                    canvasChanged()
                }
            }
            is Caption -> {
                val at = c.block.captions.indexOf(t)
                commit()
                c.block.captions.remove(t)
                editor.unpick()
                c.requestLayout()
                canvasChanged()
                host.undo.show("Words taken off") {
                    c.block.captions.add(at.coerceIn(0, c.block.captions.size), t)
                    c.requestLayout(); c.invalidate()
                    canvasChanged()
                }
            }
        }
    }

    private fun removePic(c: CanvasView, p: Pic) {
        val a = note.attachment(p.id) ?: return
        val at = c.block.pics.indexOf(p)
        val fileAt = note.attachments.indexOf(a)
        commit()
        c.block.pics.remove(p)
        note.attachments.remove(a)
        editor.unpick()
        c.requestLayout()
        dirty = true
        saveNow()
        commit()
        host.undo.show("Photo taken out") {
            note.attachments.add(fileAt.coerceIn(0, note.attachments.size), a)
            c.block.pics.add(at.coerceIn(0, c.block.pics.size), p)
            note.tidyPics()
            c.requestLayout(); c.invalidate()
            dirty = true
            saveNow()
            commit()
        }
    }

    private fun openPhoto(a: Attachment, crop: Boolean = false) {
        host.hideKeyboard()
        saveNow()
        photoOpen = true
        // A GIF isn't cropped: it opens as it is.
        host.push(ImageScreen(host, note, a, readOnly = trash, spot = { x -> photoSpot(x) }, straight = crop && !trash && !Media.animated(a), changed = { if (isAttachedToWindow) reload() }))
    }

    /** Where [a] sits on its canvas on screen (window coordinates), if it's there and in view: the photo grows out of it. */
    private fun photoSpot(a: Attachment): RectF? {
        val b = note.page.takeIf { k -> k.pics.any { it.id == a.id } } ?: return null
        val v = editor.page.canvas
        if (!v.isAttachedToWindow || v.width == 0) return null
        val r = v.picRect(b.pics.first { it.id == a.id })
        val sv = IntArray(2)
        page.scroll.getLocationInWindow(sv)
        return r.takeIf { it.bottom > sv[1] && it.top < sv[1] + page.scroll.height }
    }

    // ---- Drawing ----

    /**
     * Draws on [on] (a picked drawing, carried on), or on the canvas whose photo is picked, or the one by
     * the cursor (a new one if there's none): strokes join a drawing they start on, or begin a new one.
     */
    private fun draw(canvas: CanvasView? = null, on: Drawing? = null) {
        host.hideKeyboard()
        val c = canvas ?: picked ?: editor.page.canvas
        editor.unpick()
        drawingOn = c
        if (tool == CanvasView.Tool.LASSO || tool == CanvasView.Tool.WORDS) tool = CanvasView.Tool.PEN
        c.target = on
        c.drawing = true
        pensTo(c)
        showRow(drawRow)
        if (formatShown) { formatShown = false; Motion.show(formatRow, false) }
        Buzz.buzz(this, Buzz.Kind.SOFT)
    }

    private fun endDraw() {
        val c = drawingOn ?: return
        drawingOn = null
        c.drawing = false
        showRow(toolsRow)
        commit()
    }

    private fun pensTo(c: CanvasView) {
        c.pen = Ink.PENS[penAt]
        c.color = inks[inkAt.coerceIn(0, inks.size - 1)]
        c.tool = tool
        syncPens()
    }

    private fun choosePen(i: Int) { penAt = i; tool = CanvasView.Tool.PEN; drawingOn?.let { pensTo(it) } }
    /** The eraser, the lasso or words; tapping the one in use goes back to the pen. */
    private fun chooseTool(t: CanvasView.Tool) {
        tool = if (tool == t) CanvasView.Tool.PEN else t
        drawingOn?.let { pensTo(it) }
        when (tool) {
            CanvasView.Tool.LASSO -> host.note("Draw a loop round part of a drawing to lift it out")
            CanvasView.Tool.WORDS -> host.note("Tap where the words should go")
            else -> {}
        }
    }
    private fun chooseInk(i: Int) { inkAt = i; if (tool == CanvasView.Tool.ERASE || tool == CanvasView.Tool.LASSO) tool = CanvasView.Tool.PEN; drawingOn?.let { pensTo(it) } }

    private fun syncPens() {
        val pen = tool == CanvasView.Tool.PEN
        for ((i, p) in pens.withIndex()) {
            p.on = when (i) {
                in Ink.PENS.indices -> pen && i == penAt
                Ink.PENS.size -> tool == CanvasView.Tool.ERASE
                Ink.PENS.size + 1 -> tool == CanvasView.Tool.LASSO
                else -> tool == CanvasView.Tool.WORDS
            }
            p.ink = inks[inkAt.coerceIn(0, inks.size - 1)]
        }
        for ((i, p) in dots.withIndex()) p.on = i == inkAt && tool != CanvasView.Tool.ERASE && tool != CanvasView.Tool.LASSO
    }

    // ---- Voice notes ----

    private fun record() {
        if (Voice.recording) return
        host.ask(android.Manifest.permission.RECORD_AUDIO) { ok ->
            if (!ok) { host.note("Notes needs the microphone to record. Allow it in the phone's Settings"); return@ask }
            Voice.stopPlaying()
            if (!Voice.start(context, note)) { host.note("The microphone is busy. Try again in a moment"); return@ask }
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            host.hideKeyboard()
            recLevels.clear()
            recWave.bars = FloatArray(0)
            recPause.glyph = Glyphs.G.PAUSE
            Voice.onLevel = { level, ms ->
                recLevels.add(level)
                recWave.bars = Voice.squash(recLevels.takeLast(160), 40)
                recWave.invalidate()
                recTime.text = Voice.duration(ms)
                (recRow.tag as? View)?.alpha = if ((ms / 500) % 2 == 0L) 1f else 0.35f
            }
            showRow(recRow)
        }
    }

    /** Paused (the dot still, Carry on in place of Pause), or stopped somewhere else (the row goes). */
    private fun recState() {
        if (recRow.visibility != View.VISIBLE) return
        if (!Voice.recording) { Voice.onLevel = null; showRow(toolsRow); return }
        recPause.glyph = if (Voice.paused) Glyphs.G.MIC else Glyphs.G.PAUSE
        recPause.contentDescription = if (Voice.paused) "Carry on" else "Pause"
        recPause.invalidate()
        (recRow.tag as? View)?.alpha = if (Voice.paused) 0.35f else 1f
        if (Voice.paused) recTime.text = Voice.duration(Voice.elapsed())
        Buzz.buzz(recPause, Buzz.Kind.SOFT)
    }

    private fun stopRecording(keep: Boolean) {
        Voice.onLevel = null
        if (keep) {
            val a = Voice.stop()
            if (a != null) {
                note.attachments.add(a)
                editor.addVoice(a)
                dirty = true
                saveNow()
                Buzz.buzz(this, Buzz.Kind.CONFIRM)
                writeOut(a, asked = false)
            } else host.note("That was too short to keep")
        } else {
            Voice.cancel()
            Buzz.buzz(this, Buzz.Kind.SOFT)
        }
        showRow(toolsRow)
    }

    /** [a] written out on the phone (see [Transcribe]); kept with the note once it's done, even if you've left it. */
    private fun writeOut(a: Attachment, asked: Boolean) {
        val app = context.applicationContext
        host.ask(android.Manifest.permission.RECORD_AUDIO) { ok ->
            if (!ok) { if (asked) host.note("Writing out needs the microphone allowed for Notes"); return@ask }
            Transcribe.start(app, a, asked, { msg -> host.note(msg) }) {
                if (note.attachments.none { it === a }) return@start
                if (isAttachedToWindow) saveNow()
                // Words written out aren't an edit: the note's "Edited" time stays.
                Store.put(app, note, touch = false)
            }
        }
    }

    override fun writeOut(a: Attachment) = writeOut(a, asked = true)

    override fun removeVoice(a: Attachment) {
        if (Voice.playing == a.file) Voice.stopPlaying()
        editor.flush()
        val at = note.attachments.indexOf(a)
        // Where it sat, so the pill puts it back there.
        val before = note.blocks.map { it.copy() }
        val floats = note.page.floats.map { it.copy() }
        note.attachments.remove(a)
        refreshVoices()
        dirty = true
        saveNow()
        host.undo.show("Voice note taken out") {
            note.attachments.add(at.coerceIn(0, note.attachments.size), a)
            note.blocks.clear()
            note.blocks.addAll(before)
            note.page.floats = floats.toMutableList()
            editor.reset()
            dirty = true
            saveNow()
        }
    }

    /** What was among the blocks went onto the page as the note opened: that's where undo starts from. */
    override fun absorbed() {
        dirty = true
        saveNow()
        if (undos.isEmpty() && !pending) { base = snap(); syncUndo() } else commit()
    }

    // ---- Reminder, colour, labels and the rest ----

    private fun reminder() {
        host.hideKeyboard()
        host.ask(android.Manifest.permission.POST_NOTIFICATIONS) { ok ->
            if (!ok) host.note("Reminders need notifications. Allow them in the phone's Settings")
            sheet = Sheets.reminder(host, this, note) {
                Reminders.cancel(context, note)
                if (note.remindAt > 0) Reminders.schedule(context, note)
                keepMeta()
                if (!Reminders.overdue(note) && dueRow.visibility == View.VISIBLE) Motion.show(dueRow, false, 12f)
            }
        }
    }

    /** For screenshots: the time capsule's choices. */
    fun demoCapsule() = capsule()

    /** Sealed as a time capsule: pick when it opens, and the note closes until then (Undo lets it out again). */
    private fun capsule() {
        host.hideKeyboard()
        val rows = Capsule.choices().map { (name, at) ->
            MenuPop.Row(name, Glyphs.G.CAPSULE, Retro.MUSTARD, detail = Capsule.day(at)) {
                saveNow()
                val n = Store.get(note.id) ?: note
                Capsule.seal(context, n, at)
                Buzz.buzz(this, Buzz.Kind.LONG)
                host.pop()
                host.undo.show("Sealed until ${Capsule.day(at)}. See you then", forMs = 8000L) { Capsule.unseal(host, n) }
            }
        }
        menu?.close()
        menu = MenuPop(context, panelButton, rows, { host.note(it) }, { menu = null })
        menu?.open(this)
    }

    private fun colour() {
        host.hideKeyboard()
        sheet = Sheets.colour(host, this, note.color) { c -> setColour(c) }
    }

    private fun setColour(c: Int) {
        note.color = c
        glow.color = NoteColor.ALL.getOrElse(c) { 0 }
        page.ground = NoteGlow.ground(glow.color)
        page.invalidate()
        invalidate()
        keepMeta()
    }

    private fun labels() {
        host.hideKeyboard()
        sheet = Sheets.labels(host, this, listOf(note)) { keepMeta() }
    }

    /** The "Pinned" chip at the top of the note takes the pin off (Undo puts it back). */
    private fun pin(on: Boolean) {
        note.pinned = on
        keepMeta()
        host.undo.show(if (on) "Pinned" else "Unpinned") { note.pinned = !on; keepMeta() }
    }

    private fun archive(on: Boolean) {
        note.archived = on
        if (on) note.pinned = false
        keepMeta()
        if (on) {
            host.pop()
            host.undo.show("Archived") { note.archived = false; Store.put(context, note, touch = false) }
        } else host.undo.show("Back from the archive") { note.archived = true; keepMeta() }
    }

    /** Send: as words, as a PDF, or with its voice notes (a small menu over the dock; see [Send]). */
    private fun share() {
        saveNow()
        Send.choose(host, this, panelButton, note) { pdf -> saveOut(pdf) }
    }

    /** The Send menu, open (for screenshots). */
    fun demoSend() = Send.menu(host, this, panelButton, note) { pdf -> saveOut(pdf) }

    private fun toTrash() {
        saveNow()
        if (!kept) { host.pop(); return }
        note.trashed = System.currentTimeMillis()
        Reminders.cancel(context, note)
        Store.put(context, note, touch = false)
        host.pop()
        host.undo.show("Moved to the trash") { note.trashed = 0; Store.put(context, note, touch = false); Reminders.schedule(context, note) }
    }

    private fun restore() {
        note.trashed = 0
        Store.put(context, note, touch = false)
        Reminders.schedule(context, note)
        host.pop()
        host.undo.show("Brought back") { note.trashed = System.currentTimeMillis(); Store.put(context, note, touch = false) }
    }

    private fun deleteForever() {
        Store.deleteForever(context, note)
        host.pop()
        host.note("Deleted for good")
    }

    // ---- Coming and going ----

    private val grow = Motion.sheet(0f)
    private var growing: Motion.Runner? = null
    private val clip = RectF()
    private var clipR = 0f
    private val full = RectF()
    private var target: RectF? = null

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, o: Outline) {
                if (clip.isEmpty) o.setRect(0, 0, view.width, view.height)
                else o.setRoundRect(clip.left.toInt(), clip.top.toInt(), clip.right.toInt(), clip.bottom.toInt(), clipR)
            }
        }
    }

    // The card, as it looked, carried on the glass while it grows and fading into the page.
    private val ghost = android.graphics.RenderNode("card")
    private var ghostW = 0f
    private var ghostA = 0f
    private var rimA = 0f
    private val rim = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        shader = android.graphics.LinearGradient(0f, 0f, 0f, 1f, intArrayOf(0x66FFFFFF, 0x14FFFFFF, 0x0AFFFFFF), floatArrayOf(0f, 0.35f, 1f), android.graphics.Shader.TileMode.CLAMP)
    }
    private val rimM = android.graphics.Matrix()
    private val tint = android.graphics.Paint()

    /** Remembers how [c] looks, to grow out of (or shrink back into). */
    private fun keep(c: NoteCard?) {
        if (c == null || c.width == 0) { ghostW = 0f; return }
        ghostW = c.width.toFloat()
        ghost.setPosition(0, 0, c.width, c.height)
        val rc = ghost.beginRecording()
        c.draw(rc)
        ghost.endRecording()
    }

    private val seen = RectF()
    private val boardM = android.graphics.Matrix()

    /**
     * [k] 0 is the card (or the + button), 1 the whole screen. [rb] is where the card sits on the board;
     * as the board steps back and forward again the card goes with it, so the pane follows it there
     * every frame and lands exactly on it.
     */
    private fun frame(k: Float, rb: RectF) {
        val kk = k.coerceIn(-0.05f, 1.05f)
        val q = kk.coerceIn(0f, 1f)
        val b = under
        if (b != null) {
            boardAt(q)
            boardM.set(b.matrix)
            boardM.mapRect(seen, rb)
            seen.offset((b.left - left).toFloat(), (b.top - top).toFloat())
        } else seen.set(rb)
        val r = seen
        full.set(0f, 0f, width.toFloat(), height.toFloat())
        clip.set(r.left + (full.left - r.left) * kk, r.top + (full.top - r.top) * kk, r.right + (full.right - r.right) * kk, r.bottom + (full.bottom - r.bottom) * kk)
        clipR = 22 * d * (1f - q) + 2 * d
        clipToOutline = kk < 1f
        invalidateOutline()
        // The page is the card grown up: it starts the card's width, where the card was, and opens out to the screen.
        if (width > 0) {
            val s = (clip.width() / width).coerceAtLeast(0.05f)
            page.pivotX = 0f; page.pivotY = 0f
            page.scaleX = s; page.scaleY = s
            page.translationX = clip.left
            page.translationY = clip.top
        }
        page.alpha = ((kk - 0.06f) / 0.5f).coerceIn(0f, 1f)
        ghostA = if (ghostW > 0f) (1f - kk / 0.45f).coerceIn(0f, 1f) else 0f
        // From the + (no card to become): the glass itself melts into the button near it, never a dark disc over it.
        alpha = if (ghostW > 0f) 1f else ((kk - 0.04f) / 0.36f).coerceIn(0f, 1f)
        // The glass's light comes in as it lifts off, so the first frame is the card exactly as it was.
        rimA = (q / 0.12f).coerceAtMost(1f) * (1f - q)
        // A pane of glass lifting off the board: a shadow while it travels, gone once it fills the screen.
        translationZ = 16 * d * 4f * q * (1f - q)
        invalidate()
    }

    /** The board behind, [q] of the way back: frosted and stepped back as the note comes forward. */
    private fun boardAt(q: Float) {
        val b = under ?: return
        Motion.frost(b, q)
        val sb = 1f - 0.07f * q.coerceIn(0f, 1f)
        b.scaleX = sb; b.scaleY = sb
    }

    /** Puts the page back to plain once it's in place (or the gesture takes over). */
    private fun settled() {
        page.scaleX = 1f; page.scaleY = 1f
        page.translationX = 0f; page.translationY = 0f
        page.alpha = 1f
        ghostA = 0f; rimA = 0f
        translationZ = 0f
        alpha = 1f
        ghost.discardDisplayList()
        invalidate()
    }

    override fun dispatchDraw(c: android.graphics.Canvas) {
        if (rimA > 0f && !clip.isEmpty) {
            // A little light caught in the glass while it moves, so it reads apart from the board behind.
            tint.color = Retro.withAlpha(Retro.INK, 0.05f * rimA)
            c.drawRoundRect(clip, clipR, clipR, tint)
        }
        super.dispatchDraw(c)
        if (ghostA > 0f && ghostW > 0f && !clip.isEmpty && c.isHardwareAccelerated) {
            ghost.alpha = ghostA
            val g = clip.width() / ghostW
            c.save()
            c.translate(clip.left, clip.top)
            c.scale(g, g)
            c.drawRenderNode(ghost)
            c.restore()
        }
        if (rimA > 0f && !clip.isEmpty) {
            rim.strokeWidth = 1.2f * d
            rimM.setScale(1f, clip.height().coerceAtLeast(1f))
            rimM.postTranslate(0f, clip.top)
            rim.shader.setLocalMatrix(rimM)
            rim.alpha = (255 * rimA).toInt()
            val h = rim.strokeWidth / 2
            c.drawRoundRect(clip.left + h, clip.top + h, clip.right - h, clip.bottom - h, clipR, clipR, rim)
        }
    }

    /** Where the sound is on this page: the stop button while it records, the voice note that's playing; null if neither is here. */
    private fun soundFrom(): View? {
        if (recRow.visibility == View.VISIBLE) return recStop
        if (Voice.recording) return null
        val f = Voice.playing ?: return null
        if (f != soundFile || soundRow?.isAttachedToWindow != true) { soundFile = f; soundRow = voiceRow(page.content, f) }
        return soundRow
    }

    private fun voiceRow(v: View, file: String): View? {
        if (v is VoiceRow) return if (v.a.file == file) v.button else null
        if (v is ViewGroup) for (i in 0 until v.childCount) voiceRow(v.getChildAt(i), file)?.let { return it }
        return null
    }

    /** For screenshots: the rings at [level], as if recording (the row showing) or playing the first voice note. */
    fun demoRings(level: Float, playing: Boolean) {
        if (playing) note.voices.firstOrNull()?.let { soundFile = "demo"; soundRow = voiceRow(page.content, it.file) }
        rings.demoSource = if (playing) soundRow else recStop
        rings.demo(level, playing)
    }

    override fun onShown() {
        rings.go()
        // Back from a photo: it may have been cropped or taken out there.
        if (photoOpen) { photoOpen = false; reload() }
        if (opened) return
        opened = true
        // For holding the board's search circle: the notes opened lately.
        NotesApp.prefs(context).noteOpened(note.id)
        val r = from
        if (r != null) {
            // The card at rest (no press bounce, no light) before it's copied: it's carried still, and the
            // frosted board behind isn't blurred again every frame for it.
            card?.let { Motion.rest(it); Press.rest(it) }
            keep(card)
            card?.alpha = 0f
            page.alpha = 0f
            whenLaidOut {
                frame(0f, r)
                grow.snap(0f)
                grow.to(1f)
                // Drawn once into a layer while it grows, so each frame only moves pictures around. The
                // first frame (laying the note out, filling the layer) is the slow one: it shows the card
                // just as it was, and the growing starts on the frame after, so it can't jump ahead.
                page.setLayerType(LAYER_TYPE_HARDWARE, null)
                postOnAnimation {
                    growing = Motion.run(this, grow, { k -> frame(k, r) }, { page.setLayerType(LAYER_TYPE_NONE, null); clip.setEmpty(); clipToOutline = false; settled(); landed() })
                }
            }
        } else post { landed() }
    }

    private var opened = false

    /** In place: a new note gets the keyboard (or starts recording, or picking photos). */
    private fun landed() {
        pendingFind?.let { pendingFind = null; findFrom(it) }
        pendingLand?.let { pendingLand = null; editor.land(it) }
        if (!isNew || trash) return
        when (start) {
            "voice" -> record()
            "photo" -> choosePhotos()
            "draw" -> draw()
            else -> editor.focusStart()
        }
    }

    override fun onLeaving() {
        if (Voice.recording) stopRecording(keep = true)
        Voice.stopPlaying()
        saveNow()
        if (kept && note.isEmpty && !trash) {
            if (isNew) {
                // Made just now and left empty: nothing was ever in it, so nothing is left behind.
                Store.deleteForever(context, note)
                host.note("Empty note discarded")
            } else {
                // A note that had words before, emptied: never gone for good. It goes to the trash, history and all.
                note.trashed = System.currentTimeMillis()
                Reminders.cancel(context, note)
                Store.put(context, note, touch = false)
                val n = note
                host.undo.show("Emptied note moved to the trash") { n.trashed = 0; Store.put(context, n, touch = false); Reminders.schedule(context, n) }
            }
        }
    }

    override fun leave(done: () -> Unit) {
        rememberSpot()
        onLeavingEarly()
        val board = under as? BoardScreen
        board?.landing(note.id)
        val fin = { card?.alpha = 1f; board?.cardRect(note.id)?.second?.alpha = 1f; done() }
        board?.whenLaidOut {
            val gone = kept && note.isEmpty
            val found = if (gone) null else board.cardRect(note.id)
            keep(found?.second ?: card.takeIf { !kept })
            found?.second?.alpha = 0f
            val r = found?.first ?: from?.takeIf { !kept && !gone }
            if (r == null) {
                // No card to go back to (archived, trashed, or off screen): it sinks away instead.
                val s = Motion.leave(0f)
                s.to(1f)
                growing?.cancel()
                val y0 = translationY
                setLayerType(LAYER_TYPE_HARDWARE, null)
                Motion.run(this, s, { k ->
                    alpha = 1f - k
                    translationY = y0 + k * 80 * d
                    boardAt(1f - k)
                }, fin)
                return@whenLaidOut
            }
            growing?.cancel()
            grow.snap(grow.value.coerceAtMost(1f))
            val back = Motion.sheet(1f)
            back.to(0f)
            host.hideKeyboard()
            page.setLayerType(LAYER_TYPE_HARDWARE, null)
            // After a back swipe it's still pulled aside a little: it straightens up on the way down.
            val s0 = scaleX
            val x0 = translationX
            growing = Motion.run(this, back, { k ->
                val t = 1f - k.coerceIn(0f, 1f)
                val sc = s0 + (1f - s0) * t
                scaleX = sc; scaleY = sc
                translationX = x0 * (1f - t)
                frame(k, r)
            }, fin)
        } ?: fin()
    }

    private var leftEarly = false
    /** [onLeaving] runs after [leave] starts; the saving has to happen first, so the card is right. */
    private fun onLeavingEarly() {
        if (leftEarly) return
        leftEarly = true
        saveNow()
    }

    override fun backPull(p: Float, fromLeft: Boolean) {
        growing?.cancel()
        page.setLayerType(LAYER_TYPE_NONE, null)
        if (rimA > 0f || page.scaleX != 1f) settled()
        val s = 1f - 0.09f * p
        pivotX = width / 2f
        pivotY = height * 0.6f
        scaleX = s; scaleY = s
        translationX = (if (fromLeft) 1f else -1f) * p * 18 * d
        clip.set(0f, 0f, width.toFloat(), height.toFloat())
        clipR = 30 * d * p
        clipToOutline = p > 0f
        invalidateOutline()
        boardAt(1f - 0.4f * p)
    }

    override fun backSettle() {
        val s = Motion.settle(0f)
        s.to(1f)
        val s0 = scaleX
        val x0 = translationX
        val r0 = clipR
        growing = Motion.run(this, s, { k ->
            val sc = s0 + (1f - s0) * k
            scaleX = sc; scaleY = sc
            translationX = x0 * (1f - k)
            clipR = r0 * (1f - k)
            invalidateOutline()
            boardAt(0.6f + 0.4f * k)
        }, { clip.setEmpty(); clipToOutline = false })
    }

    override fun onBack(): Boolean {
        if (finding) { closeFind(); return true }
        menu?.let { if (!it.closing) { it.close(); return true } }
        sheet?.let { if (it.parent != null) { it.close(); sheet = null; return true } }
        if (Voice.recording) { stopRecording(keep = true); return true }
        if (drawingOn != null) { endDraw(); return true }
        if (picked != null) { editor.unpick(); return true }
        val f = formatting
        if (formatShown && f != null) { f.setSelection(f.selectionEnd); return true }
        return false
    }

    // ---- Links, numbers, places and times ----

    private fun showSmart(f: Smart.Found?) {
        val show = f != null && !(f.kind == Smart.WHEN && (f.at <= System.currentTimeMillis() || (note.remindAt == f.at && note.repeat == f.repeat)))
        if (show && f != null) {
            smartFound = f
            calendarPill?.visibility = if (f.kind == Smart.WHEN && Calendars.there(context)) View.VISIBLE else View.GONE
            smartPill?.text = when (f.kind) {
                Smart.LINK -> "Open " + f.value.substringAfter("://").removePrefix("www.").substringBefore('/')
                Smart.MAIL -> "Write to " + f.value
                Smart.PHONE -> "Call " + f.value
                Smart.PLACE -> "Show on a map"
                Smart.ANSWER -> "= " + f.value
                Smart.NOTE -> NoteLinks.target(f.value, note.id)?.let { "Open " + Sort.name(it).let { t -> if (t.length > 24) t.take(23).trimEnd() + "…" else t } } ?: "No note called that"
                else -> "Remind me " + Reminders.describe(f.at, f.repeat).let { w -> if (w.startsWith("Today") || w.startsWith("Tomorrow")) w.replaceFirstChar { it.lowercase() } else w }
            }
        }
        if (show == smartShown) return
        smartShown = show
        Motion.show(smartRow, show, 12f)
    }

    private fun act(f: Smart.Found) {
        if (f.kind == Smart.WHEN) { remindAt(f.at, f.repeat); showSmart(null); return }
        if (f.kind == Smart.NOTE) { openLinked(f.value); return }
        if (f.kind == Smart.ANSWER) { putAnswer(f); return }
        val uri = when (f.kind) {
            Smart.LINK -> Uri.parse(f.value)
            Smart.MAIL -> Uri.parse("mailto:" + f.value)
            Smart.PHONE -> Uri.parse("tel:" + f.value)
            else -> Uri.parse("geo:0,0?q=" + Uri.encode(f.value))
        }
        val i = android.content.Intent(if (f.kind == Smart.PHONE) android.content.Intent.ACTION_DIAL else if (f.kind == Smart.MAIL) android.content.Intent.ACTION_SENDTO else android.content.Intent.ACTION_VIEW, uri)
        try { host.startActivity(i) } catch (_: android.content.ActivityNotFoundException) { host.note("Nothing on the phone opens that") }
    }

    /** The answer written after its line: "70f to c" becomes "70f to c = 21.11 °C", the cursor after it. */
    private fun putAnswer(f: Smart.Found) {
        val e = smartEdit ?: return
        val t = e.text
        if (f.end > t.length || t.substring(f.start, f.end).let { Answers.inLine(it) } != f.value) return
        var at = f.end
        while (at > f.start && t[at - 1] == ' ') at--
        val add = " = " + f.value
        t.replace(at, f.end, add)
        e.setSelection((at + add.length).coerceAtMost(t.length))
        Buzz.buzz(e, Buzz.Kind.SOFT)
        showSmart(null)
    }

    /** [[A title]]: that note opens on top of this one (a locked one asks for your fingerprint first). */
    private fun openLinked(title: String) {
        val n = NoteLinks.target(title, note.id) ?: run { host.note("No note called that"); return }
        // Restored from a backup and still sealed with its password: it opens from Settings › Backups.
        if (n.sealed != null) { host.note("That note waits for its backup password in Settings › Backups"); return }
        saveNow()
        host.hideKeyboard()
        if (n.locked) Locks.unlock(host, Locks.name(n)) { if (Store.get(n.id) === n) host.push(NoteScreen(host, n)) }
        else host.push(NoteScreen(host, n))
    }

    /** While "[[" is being typed in [e], titles to link to show over the dock, fewer as more is typed. */
    private fun offerTitles(e: NoteEdit?, at: Int) {
        val typed = e?.let { Smart.typingNote(it.text, at) }
        val titles = if (typed != null) NoteLinks.titles(typed.second, note.id) else emptyList()
        val show = titles.isNotEmpty()
        if (show) { linking = e; titlePills.show(titles) }
        if (show == titlesShown) return
        titlesShown = show
        Motion.show(titlePills, show, 12f)
    }

    /** A title picked: what was typed after "[[" becomes [[That title]], the cursor after it. */
    private fun writeLink(title: String) {
        val e = linking ?: return
        val at = e.selectionStart
        val (start, _) = Smart.typingNote(e.text, at) ?: return
        var end = at
        if (e.text.length >= end + 2 && e.text.substring(end, end + 2) == "]]") end += 2
        val link = "[[$title]]"
        e.text.replace(start, end, link)
        e.setSelection((start + link.length).coerceAtMost(e.text.length))
        offerTitles(null, 0)
    }

    /** The overdue reminder dealt with: done (it goes), or [tomorrow] at the same time. The pill can put it back. */
    private fun dueDone(tomorrow: Boolean) {
        val was = note.reminder()
        if (tomorrow) note.remindAt = Reminders.tomorrow(note.remindAt, System.currentTimeMillis()) else note.clearReminder()
        Reminders.cancel(context, note)
        if (note.remindAt > 0) Reminders.schedule(context, note)
        keepMeta()
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        Motion.show(dueRow, false, 12f)
        host.undo.show(if (tomorrow) "Reminder " + Reminders.describe(note) else "Reminder done") {
            note.putReminder(was)
            Reminders.cancel(context, note)
            if (note.remindAt > 0) Reminders.schedule(context, note)
            keepMeta()
            if (Reminders.overdue(note)) Motion.show(dueRow, true, 12f)
        }
    }

    /** The line [f] was found in (the words around the cursor), for a calendar event's title. */
    private fun smartLine(f: Smart.Found): String {
        val t = (findFocus() as? EditText)?.text?.toString().orEmpty()
        if (f.start > t.length) return Sort.name(note)
        val a = t.lastIndexOf('\n', f.start - 1) + 1
        val b = t.indexOf('\n', f.end.coerceAtMost(t.length)).let { if (it < 0) t.length else it }
        return t.substring(a, b).trim().ifEmpty { Sort.name(note) }
    }

    /** A reminder at [at], from a time in the words, coming round again as [repeat] says ("every monday 8am": weekly). */
    private fun remindAt(at: Long, repeat: Int = Repeat.NONE) {
        host.ask(android.Manifest.permission.POST_NOTIFICATIONS) { ok ->
            if (!ok) host.note("Reminders need notifications. Allow them in the phone's Settings")
            val was = note.reminder()
            note.clearReminder()
            note.remindAt = at
            note.repeat = repeat
            Reminders.cancel(context, note)
            Reminders.schedule(context, note)
            keepMeta()
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            host.undo.show("Reminder " + Reminders.describe(at, repeat)) {
                note.putReminder(was)
                Reminders.cancel(context, note)
                if (note.remindAt > 0) Reminders.schedule(context, note)
                keepMeta()
            }
        }
    }

    // ---- Finding words ----

    private fun buildFind(dock: LinearLayout) {
        findField.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_SEARCH
        findField.setOnEditorActionListener { _, _, _ -> stepFind(1); true }
        findField.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { if (finding) runFind() }
        })
        val up = GlyphTap(context, Glyphs.G.BACK, Retro.INK) { stepFind(-1) }.apply { rotation = 90f }
        val down = GlyphTap(context, Glyphs.G.BACK, Retro.INK) { stepFind(1) }.apply { rotation = -90f }
        val shut = GlyphTap(context, Glyphs.G.CLOSE, Retro.DIM) { closeFind() }
        val pill = Ui.pill(context, null, findField, findCount)
        pill.setPadding((16 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
        findRow.gravity = Gravity.CENTER_VERTICAL
        findRow.addView(pill, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        for (g in listOf(up, down, shut)) findRow.addView(g, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { leftMargin = (4 * d).toInt() })
        findRow.visibility = View.GONE
        dock.addView(findRow, Ui.lp(bottom = (10 * d).toInt()))
    }

    private fun openFind() {
        finding = true
        editor.unpick()
        Motion.show(findRow, true, 12f)
        findField.requestFocus()
        findField.selectAll()
        host.showKeyboard(findField)
        runFind()
    }

    /** Opened from Links: the cursor lands on the address (the keyboard stays down), scrolled into sight. */
    fun landOn(block: String, item: String?, at: Int) { pendingLand = BlockEditor.Focus(block, item, at); aimed = true }

    /** Opened from search: Find in note is open with what was searched for, on the first place it's found (the keyboard stays down). */
    fun findOnOpen(q: String) { pendingFind = q; aimed = true }

    private fun findFrom(q: String) {
        finding = true
        editor.unpick()
        Motion.show(findRow, true, 12f)
        findField.setText(q)
        findField.setSelection(findField.text.length)
        runFind()
    }

    private fun runFind() {
        hits = editor.find(findField.text.toString())
        hitAt = 0
        showHits()
    }

    private fun stepFind(by: Int) {
        if (hits.isEmpty()) return
        hitAt = (hitAt + by + hits.size) % hits.size
        Buzz.buzz(this, Buzz.Kind.SOFT)
        showHits()
    }

    private fun showHits() {
        val q = findField.text.toString()
        findCount.text = when {
            q.isBlank() -> ""
            hits.isEmpty() -> "None"
            else -> "${hitAt + 1} of ${hits.size}"
        }
        if (hits.isEmpty()) editor.clearFind() else editor.showFind(hits, hitAt)
    }

    private fun closeFind() {
        finding = false
        hits = emptyList()
        editor.clearFind()
        host.hideKeyboard()
        Motion.show(findRow, false, 12f)
    }

    // ---- Where you were ----

    private val spots get() = context.getSharedPreferences("note_spots", android.content.Context.MODE_PRIVATE)

    /** How far down the note was, and where the cursor was, for next time. */
    private fun rememberSpot() {
        if (trash || note.isEmpty) return
        val f = editor.current()
        val y = page.scroll.scrollY
        val all = spots.all
        val ed = spots.edit()
        // Only the last 300 notes' places are kept.
        if (all.size > 300) for (k in all.keys.take(all.size - 300)) ed.remove(k)
        ed.putString(note.id, listOf(y.toString(), f?.block.orEmpty(), f?.item.orEmpty(), (f?.at ?: 0).toString()).joinToString("|")).apply()
    }

    private fun restoreSpot() {
        if (isNew || trash || start.isNotEmpty()) return
        val p = spots.getString(note.id, null)?.split('|') ?: return
        if (p.size < 4) return
        val y = p[0].toIntOrNull() ?: 0
        val f = p[1].takeIf { it.isNotEmpty() }?.let { BlockEditor.Focus(it, p[2].ifEmpty { null }, p[3].toIntOrNull() ?: 0) }
        val sv = page.scroll
        sv.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if ((sv.getChildAt(0)?.height ?: 0) <= 0) return
                sv.viewTreeObserver.removeOnGlobalLayoutListener(this)
                if (aimed) return
                if (f != null) editor.rest(f)
                sv.scrollTo(0, y)
            }
        })
    }

    // A tick from the shade, or a repeating list unticked by its reminder, shows in the open note at once.
    private val storeWatch: () -> Unit = {
        if (Store.get(note.id) === note) for (b in note.blocks) if (b.kind == Block.LIST) (editor.viewOf(b) as? ChecklistView)?.syncTicks()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Store.listen(storeWatch)
        Voice.listenRecording(recWatch)
        Voice.listenKept(recKept)
        if (!trash) viewTreeObserver.addOnGlobalFocusChangeListener(focusWatch)
    }

    /** The list row shows while the cursor is in a list (and words aren't selected). */
    private fun listFocus(now: View?) {
        val inList = now != null && editor.blockOf(now)?.kind == Block.LIST
        if (inList) syncListRow()
        if (!inList) showSuggestions(null, null, emptyList())
        if (inList == listShown) return
        listShown = inList
        // In a list, the dock's list button turns it back into words.
        listTool.glyph = if (inList) Glyphs.G.TEXT else Glyphs.G.CHECKLIST
        listTool.contentDescription = if (inList) "Words" else "List"
        listTool.invalidate()
        listBar?.let { Motion.show(it, inList, 12f) }
    }

    /** Only the list pills that would do something. */
    private fun syncListRow() {
        val l = editor.listHere() ?: return
        val anyTicked = l.items.any { it.checked }
        val anyOpen = l.items.any { !it.checked && it.text.isNotBlank() }
        // One of Tick all and Untick all at a time (Untick only once everything's ticked), so Remove ticked fits.
        tickPill?.visibility = if (anyOpen) View.VISIBLE else View.GONE
        untickPill?.visibility = if (anyTicked && !anyOpen) View.VISIBLE else View.GONE
        clearPill?.visibility = if (anyTicked) View.VISIBLE else View.GONE
        numberPill?.let { Ui.paintPill(it, l.numbered, Retro.MUSTARD) }
    }

    private fun tickAll() {
        val l = editor.listHere() ?: return
        val was = editor.tickAll(l) ?: return
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        syncListRow()
        host.undo.show("Everything ticked") { editor.restoreItems(l, l.items.toList(), was); syncListRow() }
    }

    private fun removeTicked() {
        val l = editor.listHere() ?: editor.last?.let { f -> note.blocks.firstOrNull { it.id == f.block && it.kind == Block.LIST } } ?: return
        val was = editor.removeTicked(l) ?: return
        val n = was.count { it.checked }
        syncListRow()
        host.undo.show(if (n == 1) "1 ticked item taken out" else "$n ticked items taken out") { editor.restoreItems(l, was); syncListRow() }
    }

    /**
     * Clean up for the whole note (the panel's tile): the title, words and list items, as on the board,
     * then spelling. One step back with undo.
     */
    private fun cleanNote() {
        if (trash || note.sealed != null) return
        commit()
        val was = snap()
        val work = Note(title = titleField.text.toString())
        work.blocks = note.blocks.map { Block.fromJson(it.toJson()) }.toMutableList()
        val ruled = Tidy.note(work)
        val pieces = Tidy.pieces(work)
        val sp = Tidy.Speller(context)
        val finish = { spelled: Int, heard: Boolean ->
            if (!ruled && spelled == 0) host.note(Tidy.already(heard))
            // Only onto the note as it was when this started (nothing typed meanwhile).
            else if (isAttachedToWindow && snap().json == was.json) {
                val o = org.json.JSONObject(was.json)
                o.put("title", work.title)
                o.put("blocks", org.json.JSONArray().apply { for (b in work.blocks) put(b.toJson()) })
                undos.add(was)
                redos.clear()
                put(Snap(o.toString(), null, false, 0))
                syncUndo()
                Buzz.buzz(this, Buzz.Kind.CONFIRM)
                host.undo.show(Tidy.said(spelled)) { undo() }
            }
        }
        if (!sp.there) { finish(0, false); return }
        sp.check(pieces.map { it.get() to it.kept() }, {}) { all ->
            var n = 0
            for ((i, p) in pieces.withIndex()) {
                val f = all.getOrNull(i).orEmpty()
                if (f.isNotEmpty()) { p.set(p.get(), f); n += f.size }
            }
            finish(n, sp.answered)
        }
    }

    // ---- Rows picked in a list ----

    override fun rows(list: ChecklistView) {
        if (list.hasPicked) {
            if (rowsList !== list) rowsList?.clearPicked()
            rowsList = list
            val items = list.pickedItems()
            rowsCount?.text = "${items.size} picked"
            rowsTick?.text = if (items.all { it.checked }) "Untick" else "Tick"
            // In place of the formatting row, not under it for a moment (the dock would be two rows tall, then drop).
            if (formatShown) { formatShown = false; Motion.put(formatRow, false) }
            rowsBar?.let { if (it.visibility != View.VISIBLE) Motion.show(it, true, 12f) }
        } else if (rowsList === list) {
            rowsList = null
            rowsBar?.let { Motion.show(it, false, 12f) }
        }
    }

    /** Lets go of picked rows at once, the row bar with them. */
    private fun dropRows() {
        if (rowsList == null) return
        rowsList = null
        rowsBar?.let { Motion.put(it, false) }
    }

    /** Does [act] to the picked rows as one step (undo puts it all back), says what it did, and lets them go. */
    private fun rowsDo(act: (ChecklistView) -> String) {
        val l = rowsList ?: return
        if (note.blocks.none { it === l.block }) { dropRows(); return }
        commit()
        val said = act(l)
        changed()
        commit()
        l.clearPicked()
        host.undo.show(said) { undo() }
    }

    private fun copyRows(cut: Boolean) {
        val l = rowsList ?: return
        val n = l.pickedItems().size
        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Items", l.pickedText()))
        val what = if (n == 1) "1 item" else "$n items"
        if (cut) rowsDo { it.removePicked(); "$what cut" }
        else { l.clearPicked(); host.note("$what copied") }
    }

    /** Clean up for the picked items: capitals, spaces, a lone "i", then spelling. */
    private fun cleanRows() {
        val l = rowsList ?: return
        val items = l.pickedItems()
        val tidied = items.associate { it.id to Tidy.tidy(it.text) }
        val sp = Tidy.Speller(context)
        val finish = { fixed: Map<String, String>, spelled: Int, heard: Boolean ->
            val changedAny = items.any { fixed[it.id] != it.text }
            // Nothing to change: the rows stay picked, to do something else with them.
            if (!changedAny) host.note(Tidy.already(heard))
            else { Buzz.buzz(this, Buzz.Kind.CONFIRM); rowsDo { it.setTexts(fixed); Tidy.said(spelled) } }
        }
        if (!sp.there) { finish(tidied, 0, false); return }
        sp.check(items.map { tidied.getValue(it.id).let { t -> t to Tidy.kept(t) } }, {}) { all ->
            if (rowsList !== l) return@check
            var spelled = 0
            val fixed = items.withIndex().associate { (i, it) ->
                val f = all.getOrNull(i).orEmpty()
                spelled += f.size
                it.id to Tidy.apply(tidied.getValue(it.id), f)
            }
            finish(fixed, spelled, sp.answered)
        }
    }

    // ---- Suggestions while typing an item ----

    override fun typingItem(list: ChecklistView, item: Item, edit: android.widget.EditText, text: String) {
        val q = text.trim()
        if (q.length < 2) { showSuggestions(null, null, emptyList()); return }
        val open = list.block.items.filter { !it.checked }.map { it.text.trim().lowercase() }.toHashSet()
        val pool = LinkedHashSet<String>()
        for (it in list.block.items) if (it.checked) pool.add(it.text.trim())
        pool.addAll(pastItems)
        val words = q.lowercase()
        val hits = pool.filter { p ->
            val low = p.lowercase()
            p.isNotBlank() && low != words && low !in open && (low.startsWith(words) || low.contains(" $words"))
        }.take(3)
        showSuggestions(list, item, hits)
    }

    private fun showSuggestions(list: ChecklistView?, item: Item?, hits: List<String>) {
        if (hits.isNotEmpty() && list != null && item != null) {
            suggestRow.removeAllViews()
            for (h in hits) suggestRow.addView(formatPill(h) {
                // A ticked one comes back unticked instead of being written twice.
                val ticked = list.block.items.firstOrNull { it.checked && it.text.trim().equals(h, true) }
                if (ticked != null && ticked !== item) {
                    list.block.items.remove(item)
                    ticked.checked = false
                    list.block.items.remove(ticked)
                    val at = list.block.items.indexOfLast { !it.checked } + 1
                    list.block.items.add(at, ticked)
                    list.syncAll(); list.build(); list.focusItem(ticked.id, ticked.text.length)
                    changed()
                } else list.fill(item, h)
                Buzz.buzz(this, Buzz.Kind.TICK)
                showSuggestions(null, null, emptyList())
            }, LinearLayout.LayoutParams(Ui.WRAP, (40 * d).toInt()).apply { rightMargin = (6 * d).toInt() })
        }
        val show = hits.isNotEmpty()
        if (show == suggestShown) return
        suggestShown = show
        Motion.show(suggestRow, show, 12f)
    }

    /** What this note's lists have held over the last 7 days, for suggestions. */
    private fun loadPastItems() {
        if (trash || note.locked) return
        Store.history(note) { versions ->
            val seen = LinkedHashSet<String>()
            for (v in versions.asReversed()) v.read()?.let { old -> for (b in old.blocks) if (b.kind == Block.LIST) for (it in b.items) if (it.text.isNotBlank()) seen.add(it.text.trim()) }
            pastItems = seen.toList()
        }
    }

    private fun untickAll() {
        val l = editor.listHere() ?: return
        val was = l.items.map { it.checked }
        if (!editor.untickAll(l)) return
        untickPill?.visibility = View.GONE
        Buzz.buzz(this, Buzz.Kind.SOFT)
        host.undo.show("Everything unticked") {
            for ((i, x) in l.items.withIndex()) x.checked = was.getOrElse(i) { x.checked }
            (editor.viewOf(l) as? ChecklistView)?.let { v -> v.syncAll(); v.build() }
            changed()
        }
    }

    override fun onDetachedFromWindow() {
        Voice.unlistenRecording(recWatch)
        Store.unlisten(storeWatch)
        Voice.unlistenKept(recKept)
        viewTreeObserver.removeOnGlobalFocusChangeListener(focusWatch)
        removeCallbacks(saver)
        editor.release()
        super.onDetachedFromWindow()
    }

    // For screenshots (debug builds only).
    /** For screenshots: a few words typed, so undo lights up. */
    fun demoType() {
        val b = note.blocks.firstOrNull { it.kind == Block.TEXT } ?: return
        (editor.viewOf(b) as? NoteEdit)?.let { it.requestFocus(); it.text.append(" Bring a jacket.") }
        commit()
    }
    /** For screenshots: a time typed, the cursor on it, and the reminder it offers. */
    fun demoSmart() {
        val b = note.blocks.firstOrNull { it.kind == Block.TEXT } ?: return
        (editor.viewOf(b) as? NoteEdit)?.let { it.requestFocus(); it.text.append("\nCall Sam tomorrow 9am"); it.setSelection(it.text.length) }
    }
    /** For screenshots: typing an item, with what the list held before offered above the dock. */
    fun demoSuggest() {
        val l = note.blocks.firstOrNull { it.kind == Block.LIST } ?: return
        (editor.viewOf(l) as? ChecklistView)?.focusLast()
        postDelayed({ (findFocus() as? android.widget.EditText)?.append("Le") }, 200)
    }
    /** For screenshots: a sum worked out as "=" is typed. */
    fun demoSum() {
        val b = note.blocks.firstOrNull { it.kind == Block.TEXT } ?: return
        (editor.viewOf(b) as? NoteEdit)?.let { it.requestFocus(); it.setSelection(it.text.length); it.text.append("\nTaxi 12.50 + 8 "); it.text.append("=") }
    }
    /** For screenshots: a conversion typed in the words, its answer offered above the dock. */
    fun demoAnswer() {
        val b = note.blocks.firstOrNull { it.kind == Block.TEXT } ?: return
        (editor.viewOf(b) as? NoteEdit)?.let { it.requestFocus(); it.setSelection(it.text.length); it.text.append("\nOven at 180c to f"); it.setSelection(it.text.length) }
    }
    /** For screenshots: finding words. */
    fun demoFind(q: String) { openFind(); findField.setText(q) }
    /** For screenshots: a web address typed in a list item, the cursor on it, and the pill it offers. */
    fun demoItemLink() {
        val b = note.blocks.firstOrNull { it.kind == Block.LIST } ?: return
        val e = (editor.viewOf(b) as? ChecklistView)?.editOf(b.items.first().id) ?: return
        e.requestFocus()
        e.text.append(" from farmbox.com")
        e.setSelection(e.text.length)
    }
    /** For screenshots: "[[" typed, the titles to link to over the dock. */
    fun demoLinkTyping(words: String = "\nRecipe: [[To") {
        val b = note.blocks.firstOrNull { it.kind == Block.TEXT } ?: return
        (editor.viewOf(b) as? NoteEdit)?.let { it.requestFocus(); it.text.append(words); it.setSelection(it.text.length) }
    }
    /** For screenshots: words struck through, highlighted and set as code, and some selected (the formatting row showing). */
    fun demoFormats() {
        val b = note.blocks.firstOrNull { it.kind == Block.TEXT } ?: return
        val e = editor.viewOf(b) as? NoteEdit ?: return
        val t = e.text
        fun mark(w: String, kind: Int) { val i = t.indexOf(w); if (i >= 0) Format.toggle(t, i, i + w.length, kind) }
        mark("long walk", Span.HIGHLIGHT)
        mark("birthday dinner", Span.STRIKE)
        mark("7 people", Span.CODE)
        e.requestFocus()
        val i = t.indexOf("long walk")
        if (i >= 0) e.setSelection(i, i + 9)
    }
    /** For screenshots: words picked and the capsule turned to the sizes. */
    fun demoSizes() { demoFormats(); postDelayed({ showSizes(true) }, 400) }
    /** For screenshots: messy words picked, the capsule with Clean up showing, then ([run]) cleaned. */
    fun demoCleanWords(run: Boolean) {
        val b = note.blocks.firstOrNull { it.kind == Block.TEXT } ?: return
        val e = editor.viewOf(b) as? NoteEdit ?: return
        e.requestFocus()
        val from = e.text.length
        e.text.append("\nthen  i went home .teh shop was shut ,so i left")
        e.setSelection(from + 1, e.text.length)
        if (run) postDelayed({ cleanSelection() }, 1200)
    }
    /** For screenshots: 3 rows of the first list picked, the dock's row for them showing. */
    fun demoRows() {
        val b = note.blocks.firstOrNull { it.kind == Block.LIST } ?: return
        (editor.viewOf(b) as? ChecklistView)?.demoPick(0, 2)
    }
    fun demoSelect() {
        val b = note.blocks.firstOrNull { it.kind == Block.TEXT } ?: return
        (editor.viewOf(b) as? NoteEdit)?.let { it.requestFocus(); it.setSelection(0, minOf(12, it.text.length)) }
    }
    fun demoRecord() {
        recLevels.clear()
        for (i in 0 until 120) recLevels.add((0.25f + 0.6f * kotlin.math.abs(kotlin.math.sin(i * 0.37f)) * kotlin.math.abs(kotlin.math.cos(i * 0.11f))))
        recWave.bars = Voice.squash(recLevels, 40)
        recTime.text = "0:14"
        showRow(recRow)
    }
    fun demoReminder() = reminder()
    fun demoMore() = openPanel()
    /** For screenshots: a long note's headings, to jump to. */
    fun demoJump() = jumpMenu()
    fun demoColour() = colour()
    /** For screenshots: the first photo picked, its frame and corners showing. */
    fun demoPick() {
        val p = note.page.pics.lastOrNull() ?: return
        editor.page.canvas.select(p)
    }
    /** For screenshots: the photo moved to the right half of the page, the words beside it, picked. */
    fun demoSide() {
        val p = note.page.pics.firstOrNull() ?: return
        p.x = 0.52f; p.w = 0.46f
        editor.page.canvas.requestLayout()
        editor.page.canvas.invalidate()
        editor.page.canvas.select(p)
    }
    /** For screenshots: a video on the page beside the words, framed to move or size. */
    fun demoVideo() {
        note.page.floats.add(Block.video("https://youtu.be/dQw4w9WgXcQ").also { it.x = 0.44f; it.w = 0.54f; it.y = 0.02f })
        editor.page.sync()
        postDelayed({ editor.page.demoFrame() }, 300)
    }
    /** For screenshots: Crop on a picked photo, straight to cropping. */
    fun demoCropStraight() {
        val p = note.page.pics.lastOrNull() ?: return
        note.attachment(p.id)?.let { openPhoto(it, crop = true) }
    }
    /** For screenshots: a photo added at the cursor, as the photo picker hands it over. */
    /** For screenshots: a photo added before typing anywhere: it goes in at the top, picked. */
    fun demoAddPhotoTop() {
        val a = Store.all().flatMap { it.images }.firstOrNull() ?: return
        editor.demoForget()
        findFocus()?.clearFocus()
        host.hideKeyboard()
        postDelayed({ addPhotos(listOf(Attachment(kind = Attachment.IMAGE, file = a.file, w = a.w, h = a.h))) }, 400)
    }
    fun demoAddPhoto() {
        val a = note.images.firstOrNull() ?: return
        editor.focusStart()
        postDelayed({ addPhotos(listOf(Attachment(kind = Attachment.IMAGE, file = a.file, w = a.w, h = a.h))) }, 400)
    }
    /** For screenshots: the list button on the first line; says so if the cursor passed through the title. */
    fun demoListFirst() {
        editor.focusStart()
        postDelayed({
            var title = false
            val watch = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, now -> if (now === titleField) title = true }
            viewTreeObserver.addOnGlobalFocusChangeListener(watch)
            editor.toggleList()
            postDelayed({
                viewTreeObserver.removeOnGlobalFocusChangeListener(watch)
                host.note(if (title) "The cursor went to the title" else "The cursor stayed in the list")
            }, 700)
        }, 500)
    }
    /** For screenshots: a photo picked, then a tap on the words beside it: it's let go, and no cursor or keyboard comes. */
    fun demoTapOff() {
        val p = note.page.pics.firstOrNull() ?: return
        host.hideKeyboard()
        editor.page.canvas.select(p)
        postDelayed({
            val r = editor.page.canvas.rectOnScreen(p)
            val x = width / 2f
            val y = (r.bottom + 140 * d).coerceAtMost(height - 220 * d)
            val t = android.os.SystemClock.uptimeMillis()
            fun send(a: Int, at: Long) = MotionEvent.obtain(t, at, a, x, y, 0).also { dispatchTouchEvent(it); it.recycle() }
            val before = host.currentFocus
            send(MotionEvent.ACTION_DOWN, t)
            send(MotionEvent.ACTION_UP, t + 60)
            postDelayed({
                val typing = host.currentFocus is android.widget.EditText && host.currentFocus !== before
                host.note(if (picked == null && !typing) "Let go, nothing typed" else if (picked != null) "Still picked" else "The cursor came too")
            }, 600)
        }, 700)
    }
    /** For screenshots: a tap far under the words, the cursor on a line down there. */
    fun demoTapBelow() = editor.tapBelow(editor.contentEnd() + 240 * d)
    /** For screenshots: the first drawing picked, framed, its tools in the dock. */
    fun demoPickDrawing() {
        val k = note.page.drawings.firstOrNull { it.strokes.isNotEmpty() } ?: return
        editor.page.canvas.select(k)
    }
    /** For screenshots: drawing, with a few strokes already down. */
    fun demoDraw() {
        draw()
        val c = drawingOn ?: return
        val k = Drawing().also { c.block.drawings.add(it) }
        fun wave(y: Float, amp: Float, col: Int, pen: Ink.Pen) {
            val pts = FloatArray(80) { i -> if (i % 2 == 0) 0.08f + (i / 2) * 0.021f else y + amp * kotlin.math.sin((i / 2) * 0.35f) }
            k.strokes.add(Stroke(col, pen.width, pen.kind, pts))
        }
        wave(0.16f, 0.04f, Ink.COLORS[0], Ink.PENS[1])
        wave(0.3f, 0.06f, Ink.COLORS[2], Ink.PENS[2])
        wave(0.24f, 0.0f, Ink.COLORS[1], Ink.PENS[3])
        c.requestLayout(); c.invalidate()
    }
}

/** Where a view's laid out, after the next layout pass (or now, if it already is). */
fun View.whenLaidOut(f: () -> Unit) {
    if (!isLayoutRequested && width > 0) { f(); return }
    viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            viewTreeObserver.removeOnPreDrawListener(this)
            f()
            return true
        }
    })
}

