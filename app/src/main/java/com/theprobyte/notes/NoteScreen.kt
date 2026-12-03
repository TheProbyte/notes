package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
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
    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onSelection?.invoke(selStart, selEnd)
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
 * The title and the text (or the list) fill the page; everything you press sits in the dock at the
 * bottom: list or text, a photo, a voice note, a reminder, a colour, More, and Done. Select some
 * text and the formatting row slides in above them. Changes keep themselves as you type.
 */
@SuppressLint("ViewConstructor")
class NoteScreen(host: MainActivity, val note: Note, private val from: RectF? = null, private val card: NoteCard? = null,
                 private val start: String = "", private val isNew: Boolean = false) : Screen(host) {

    companion object {
        /** A new note on its own (from the lock screen, a shortcut, or with no board to grow from). */
        fun fresh(host: MainActivity, kind: String): NoteScreen {
            val n = Note()
            if (kind == "list") n.toggleList()
            return NoteScreen(host, n, start = kind, isNew = true)
        }
    }

    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = false)
    private val glow = NoteGlow(d)
    private val col = page.content
    private val chips = Flow(context, (8 * d).toInt(), (8 * d).toInt())
    private val photos = PhotoGrid(context) { a -> openPhoto(a) }
    private val titleField = EditText(context)
    private val bodyField = NoteEdit(context)
    private var checklist: ChecklistView? = null
    private val voices = Ui.vbox(context)
    private val edited = Ui.text(context, "", 12.5f, Fonts.body, Retro.FAINT)
    private val trash = note.inTrash

    // Dock rows: formatting (while text is selected), recording (while recording), the tools, or (in the trash) restore.
    private val formatRow = Ui.hbox(context)
    private val formatButtons = LinkedHashMap<Int, TextView>()
    private val recRow = Ui.hbox(context)
    private val recWave = Wave(context).apply { color = Retro.BRICK }
    private val recTime = Ui.text(context, "0:00", 14f, Fonts.mono, Retro.INK)
    private val recLevels = ArrayList<Float>()
    private val toolsRow = Ui.hbox(context)
    private val listTool = RoundButton(context, Glyphs.G.CHECKLIST) { toggleList() }.apply { size = 44 }
    private val photoTool = RoundButton(context, Glyphs.G.IMAGE) { photoMenu(it) }.apply { size = 44 }
    private val micTool = RoundButton(context, Glyphs.G.MIC) { record() }.apply { size = 44 }
    private val bellTool = RoundButton(context, Glyphs.G.BELL) { reminder() }.apply { size = 44 }
    private val colourTool = RoundButton(context, Glyphs.G.PALETTE) { colour() }.apply { size = 44 }
    private val moreTool = RoundButton(context, Glyphs.G.MORE) { more(it) }.apply { size = 44 }
    private val doneTool = RoundButton(context, Glyphs.G.CHECK, filled = true) { host.pop() }.apply { size = 48 }
    // Undo and redo for typing, beside Done while there's something to take back.
    private val undoTool = GlyphTap(context, Glyphs.G.UNDO) { undo() }
    private val redoTool = GlyphTap(context, Glyphs.G.REDO) { redo() }
    // The steps behind and ahead (declared above init: it sets the first one).
    private val undos = ArrayList<Snap>()
    private val redos = ArrayList<Snap>()
    private var base: Snap? = null
    private var pending = false
    private var restoring = false
    private val commitLater = Runnable { commit() }

    private var dirty = false
    private var kept = !isNew
    private var loading = true
    private var sheet: Sheet? = null
    private var menu: MenuPop? = null
    private val saver = Runnable { saveNow() }

    override val way: Way get() = Way.RISE
    override val glass: Boolean get() = from != null

    init {
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
        page.backdrop = glow
        glow.color = NoteColor.ALL.getOrElse(note.color) { 0 }
        col.setPadding((22 * d).toInt(), (34 * d).toInt(), (22 * d).toInt(), (24 * d).toInt())

        col.addView(chips, Ui.lp(bottom = (14 * d).toInt()))
        col.addView(photos, Ui.lp(bottom = (16 * d).toInt()))

        noteField(titleField, "Title", 27f, multiline = false)
        titleField.typeface = Fonts.display
        titleField.setLineSpacing(0f, 1.05f)
        titleField.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NEXT
        titleField.setOnEditorActionListener { _, _, _ ->
            val c = checklist
            if (c != null) c.focusFirst() else { bodyField.requestFocus(); bodyField.setSelection(0) }
            true
        }
        col.addView(titleField, Ui.lp(bottom = (12 * d).toInt()))

        noteField(bodyField, "Note", 17f, multiline = true)
        bodyField.onSelection = { a, b -> selectionMoved(a, b) }
        bodyField.minHeight = (160 * d).toInt()
        bodyField.gravity = Gravity.TOP or Gravity.START
        col.addView(bodyField, Ui.lp())
        col.addView(voices, Ui.lp(top = (14 * d).toInt()))
        col.addView(edited, Ui.lp(top = (22 * d).toInt()).apply { gravity = Gravity.END })
        edited.gravity = Gravity.END

        // Tapping the empty space under the text goes to its end, as in a paper notebook.
        col.setOnClickListener {
            if (trash) return@setOnClickListener
            val c = checklist
            if (c != null) c.focusLast() else { host.showKeyboard(bodyField); bodyField.setSelection(bodyField.text.length) }
        }

        buildDock()
        fill()
        watch()
        loading = false
        if (trash) readOnly()
        base = snap()
    }

    // ---- Undo and redo: the text as it was at each pause in typing ----

    private class Snap(val title: String, val body: String, val spans: List<Span>, val inTitle: Boolean, val at: Int)


    private fun snap() = Snap(titleField.text.toString(), bodyField.text.toString(), Format.read(bodyField.text), titleField.hasFocus(),
        if (titleField.hasFocus()) titleField.selectionStart else bodyField.selectionStart)

    private fun same(a: Snap, b: Snap) = a.title == b.title && a.body == b.body &&
        a.spans.map { Triple(it.start, it.end, it.kind) } == b.spans.map { Triple(it.start, it.end, it.kind) }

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
        if (same(b, now)) { syncUndo(); return }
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

    private fun put(s: Snap) {
        restoring = true
        titleField.setText(s.title)
        bodyField.setText(s.body)
        Format.apply(bodyField.text, s.spans)
        restoring = false
        base = s
        val f: EditText = if (s.inTitle) titleField else bodyField
        f.requestFocus()
        f.setSelection(s.at.coerceIn(0, f.text.length))
        changed()
        Buzz.buzz(this, Buzz.Kind.SOFT)
        syncUndo()
    }

    private fun syncUndo() {
        val canUndo = undos.isNotEmpty() || pending
        val canRedo = redos.isNotEmpty()
        if (canUndo != (undoTool.visibility == View.VISIBLE)) Motion.show(undoTool, canUndo, 0f)
        if (canRedo != (redoTool.visibility == View.VISIBLE)) Motion.show(redoTool, canRedo, 0f)
    }

    // ---- Filling the page from the note ----

    private fun fill() {
        titleField.setText(note.title)
        if (note.isList) showList() else showText()
        refreshChips()
        refreshPhotos()
        refreshVoices()
        refreshEdited()
    }

    private fun showText() {
        checklist?.let { col.removeView(it) }
        checklist = null
        bodyField.visibility = View.VISIBLE
        val t = android.text.SpannableStringBuilder(note.body)
        Format.apply(t, note.spans)
        bodyField.setText(t)
        listTool.tint = null
        listTool.invalidate()
    }

    private fun showList() {
        bodyField.visibility = View.GONE
        val c = ChecklistView(context, note, host, readOnly = trash) { changed() }
        checklist?.let { col.removeView(it) }
        checklist = c
        col.addView(c, col.indexOfChild(bodyField) + 1, Ui.lp())
        listTool.tint = Retro.MUSTARD
        listTool.invalidate()
    }

    private fun watch() {
        val w = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { if (!loading) { changed(); typed() } }
        }
        titleField.addTextChangedListener(w)
        bodyField.addTextChangedListener(w)
    }

    private fun refreshChips() {
        chips.removeAllViews()
        if (note.pinned) chips.addView(Chip(context, "Pinned", Glyphs.G.PIN_FILLED) { pin(false) })
        if (note.remindAt > 0) {
            val c = Chip(context, Reminders.describe(note.remindAt, note.repeat), Glyphs.G.BELL) { reminder() }
            c.past = note.repeat == Repeat.NONE && note.remindAt < System.currentTimeMillis()
            chips.addView(c)
        }
        for (l in note.labels) chips.addView(Chip(context, l, Glyphs.G.LABEL) { labels() })
        if (note.archived) chips.addView(Chip(context, "Archived", Glyphs.G.ARCHIVE) { archive(false) })
        if (trash) {
            val left = ((Store.goesOn(note) - System.currentTimeMillis()) / (24 * 3600 * 1000L)).coerceAtLeast(0)
            chips.addView(Chip(context, if (left < 1) "Deleted for good today" else "Deleted for good in ${left + 1} days", Glyphs.G.TRASH))
        }
        chips.visibility = if (chips.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun refreshPhotos() {
        photos.editable = !trash
        photos.onChanged = { order ->
            // The photos take their new order among the note's files (voice notes stay where they were).
            val it = order.iterator()
            for (i in note.attachments.indices) if (note.attachments[i].kind == Attachment.IMAGE && it.hasNext()) note.attachments[i] = it.next()
            dirty = true
            saveNow()
        }
        photos.set(note.images)
        photos.visibility = if (note.images.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun refreshVoices() {
        voices.removeAllViews()
        for (a in note.voices) {
            val r = VoiceRow(context, a, if (trash) null else { x -> removeVoice(x) })
            voices.addView(r, Ui.lp(bottom = (8 * d).toInt()))
        }
        voices.visibility = if (voices.childCount == 0) View.GONE else View.VISIBLE
    }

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

    private fun readOnly() {
        titleField.isFocusable = false
        bodyField.isFocusable = false
        titleField.isLongClickable = false
        bodyField.setTextIsSelectable(true)
    }

    // ---- Keeping it ----

    /** Something changed: it keeps itself a moment after you stop typing. */
    fun changed() {
        dirty = true
        removeCallbacks(saver)
        postDelayed(saver, 700)
    }

    /** Keeps what's on the page now (leaving, going to the background). */
    fun saveNow() {
        removeCallbacks(saver)
        if (!dirty || trash) return
        dirty = false
        note.title = titleField.text.toString()
        if (!note.isList) {
            note.body = bodyField.text.toString()
            note.spans = Format.read(bodyField.text)
        }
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
        // Formatting.
        val fm = listOf(Span.BOLD to "B", Span.ITALIC to "I", Span.UNDERLINE to "U", Span.H1 to "H1", Span.H2 to "H2")
        for ((kind, s) in fm) {
            val t = formatPill(s) { format(kind) }
            when (kind) {
                Span.BOLD -> t.typeface = Fonts.bodyBold
                Span.ITALIC -> t.setTypeface(Fonts.body, android.graphics.Typeface.ITALIC)
                Span.UNDERLINE -> t.paintFlags = t.paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                else -> t.typeface = Fonts.display
            }
            formatButtons[kind] = t
            formatRow.addView(t, LinearLayout.LayoutParams(0, (40 * d).toInt(), 1f).apply { rightMargin = (6 * d).toInt() })
        }
        formatRow.addView(formatPill("Clear") { clearFormat() }, LinearLayout.LayoutParams(Ui.WRAP, (40 * d).toInt()))
        formatRow.visibility = View.GONE
        dock.addView(formatRow, Ui.lp(bottom = (10 * d).toInt()))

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
        recRow.addView(RoundButton(context, Glyphs.G.STOP, filled = true, accent = Retro.BRICK) { stopRecording(keep = true) }.apply { size = 48 })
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

        val tools = listOf(listTool, photoTool, micTool, bellTool, colourTool, moreTool)
        for ((i, t) in tools.withIndex()) toolsRow.addView(t, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { if (i > 0) leftMargin = (2 * d).toInt() })
        toolsRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        toolsRow.addView(undoTool, LinearLayout.LayoutParams((34 * d).toInt(), (44 * d).toInt()))
        toolsRow.addView(redoTool, LinearLayout.LayoutParams((34 * d).toInt(), (44 * d).toInt()).apply { rightMargin = (4 * d).toInt() })
        undoTool.visibility = View.GONE
        redoTool.visibility = View.GONE
        toolsRow.addView(doneTool)
        toolsRow.gravity = Gravity.CENTER_VERTICAL
        dock.addView(toolsRow, Ui.lp())
        if (note.remindAt > 0) bellTool.tint = Retro.MUSTARD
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
        // Pressing it mustn't take the focus (and so the selection) away from the text.
        t.isFocusable = false
        t.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onTap() }
        return t
    }

    private var formatShown = false

    private fun selectionMoved(a: Int, b: Int) {
        if (loading || note.isList) return
        val show = a != b && bodyField.hasFocus()
        if (show) {
            val on = Format.active(bodyField.text, minOf(a, b), maxOf(a, b))
            for ((k, t) in formatButtons) Ui.paintPill(t, k in on, Retro.MUSTARD)
        }
        if (show == formatShown) return
        formatShown = show
        Motion.show(formatRow, show, 12f)
    }

    private fun format(kind: Int) {
        val e = bodyField.text
        val a = minOf(bodyField.selectionStart, bodyField.selectionEnd)
        val b = maxOf(bodyField.selectionStart, bodyField.selectionEnd)
        if (a < 0 || a == b) return
        if (kind == Span.H1 || kind == Span.H2) Format.heading(e, a, b, kind) else Format.toggle(e, a, b, kind)
        // Spans changing don't count as typing; count them here.
        changed()
        typed()
        selectionMoved(a, b)
        bodyField.invalidate()
        bodyField.requestLayout()
    }

    private fun clearFormat() {
        val a = minOf(bodyField.selectionStart, bodyField.selectionEnd)
        val b = maxOf(bodyField.selectionStart, bodyField.selectionEnd)
        if (a < 0 || a == b) return
        Format.clear(bodyField.text, a, b)
        changed()
        selectionMoved(a, b)
        bodyField.requestLayout()
    }

    // ---- Tools ----

    private fun toggleList() {
        Buzz.buzz(this, Buzz.Kind.SOFT)
        if (!note.isList) {
            note.body = bodyField.text.toString()
            note.spans = Format.read(bodyField.text)
        }
        val was = note.copy()
        note.toggleList()
        if (note.isList) showList() else showText()
        changed()
        if (!was.isList && was.spans.isNotEmpty()) host.undo.show("Made a list. Its formatting is set aside") { back(was) }
        else host.undo.show(if (note.isList) "Now a list" else "Now text") { back(was) }
    }

    /** Puts the note back as it was before turning list/text. */
    private fun back(was: Note) {
        note.isList = was.isList
        note.body = was.body
        note.spans = was.spans
        note.items = was.items
        loading = true
        if (note.isList) showList() else showText()
        loading = false
        changed()
    }

    private fun photoMenu(anchor: View) {
        menu = MenuPop(context, anchor, listOf(
            MenuPop.Row("Take a photo", Glyphs.G.CAMERA) { takePhoto() },
            MenuPop.Row("Choose photos", Glyphs.G.IMAGE) { choosePhotos() },
        ), { host.note(it) }, { menu = null })
        menu?.open(this)
    }

    private fun takePhoto() {
        host.takePhoto { f ->
            if (f == null) return@takePhoto
            Media.importImageFile(context, f) { a -> f.delete(); addPhotos(listOfNotNull(a)) }
        }
    }

    private fun choosePhotos() {
        host.pickPhotos { uris ->
            if (uris.isEmpty()) return@pickPhotos
            val got = ArrayList<Attachment>()
            var left = uris.size
            for (u in uris) Media.importImage(context, u) { a ->
                if (a != null) got.add(a)
                if (--left == 0) addPhotos(got)
            }
        }
    }

    private fun addPhotos(list: List<Attachment>) {
        if (list.isEmpty()) { host.note("Couldn't read that photo"); return }
        note.attachments.addAll(list)
        refreshPhotos()
        dirty = true
        saveNow()
    }

    private fun openPhoto(a: Attachment) {
        host.hideKeyboard()
        saveNow()
        host.push(ImageScreen(host, note, a, readOnly = trash))
    }

    // Voice notes.
    private fun record() {
        if (Voice.recording) return
        host.ask(android.Manifest.permission.RECORD_AUDIO) { ok ->
            if (!ok) { host.note("Notes needs the microphone to record. Allow it in Android's settings"); return@ask }
            Voice.stopPlaying()
            if (!Voice.start(context)) { host.note("The microphone is busy. Try again in a moment"); return@ask }
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            host.hideKeyboard()
            recLevels.clear()
            recWave.bars = FloatArray(0)
            Voice.onLevel = { level, ms ->
                recLevels.add(level)
                recWave.bars = Voice.squash(recLevels.takeLast(160), 40)
                recWave.invalidate()
                recTime.text = Voice.duration(ms)
                (recRow.tag as? View)?.alpha = if ((ms / 500) % 2 == 0L) 1f else 0.35f
            }
            swapRow(toolsRow, recRow)
        }
    }

    private fun stopRecording(keep: Boolean) {
        Voice.onLevel = null
        if (keep) {
            val a = Voice.stop()
            if (a != null) {
                note.attachments.add(a)
                refreshVoices()
                dirty = true
                saveNow()
                Buzz.buzz(this, Buzz.Kind.CONFIRM)
            } else host.note("That was too short to keep")
        } else {
            Voice.cancel()
            Buzz.buzz(this, Buzz.Kind.SOFT)
        }
        swapRow(recRow, toolsRow)
    }

    private fun swapRow(out: View, inn: View) {
        out.visibility = View.GONE
        Motion.show(inn, true)
    }

    private fun removeVoice(a: Attachment) {
        if (Voice.playing == a.file) Voice.stopPlaying()
        val at = note.attachments.indexOf(a)
        note.attachments.remove(a)
        refreshVoices()
        dirty = true
        saveNow()
        host.undo.show("Voice note removed") {
            note.attachments.add(at.coerceIn(0, note.attachments.size), a)
            refreshVoices()
            dirty = true
            saveNow()
        }
    }

    private fun reminder() {
        host.hideKeyboard()
        host.ask(android.Manifest.permission.POST_NOTIFICATIONS) { ok ->
            if (!ok) host.note("Reminders need notifications. Allow them in Android's settings")
            sheet = Sheets.reminder(host, this, note) {
                Reminders.cancel(context, note)
                if (note.remindAt > 0) Reminders.schedule(context, note)
                bellTool.tint = if (note.remindAt > 0) Retro.MUSTARD else null
                bellTool.invalidate()
                keepMeta()
            }
        }
    }

    private fun colour() {
        host.hideKeyboard()
        sheet = Sheets.colour(host, this, note.color) { c ->
            note.color = c
            glow.color = NoteColor.ALL.getOrElse(c) { 0 }
            page.invalidate()
            invalidate()
            keepMeta()
        }
    }

    private fun labels() {
        host.hideKeyboard()
        sheet = Sheets.labels(host, this, listOf(note)) { keepMeta() }
    }

    private fun more(anchor: View) {
        host.hideKeyboard()
        val rows = ArrayList<MenuPop.Row>()
        rows.add(MenuPop.Row(if (note.pinned) "Unpin" else "Pin", if (note.pinned) Glyphs.G.PIN_FILLED else Glyphs.G.PIN) { pin(!note.pinned) })
        rows.add(MenuPop.Row("Labels", Glyphs.G.LABEL) { labels() })
        rows.add(MenuPop.Row(if (note.archived) "Unarchive" else "Archive", if (note.archived) Glyphs.G.UNARCHIVE else Glyphs.G.ARCHIVE) { archive(!note.archived) })
        rows.add(MenuPop.Row("Make a copy", Glyphs.G.COPY) { copyNote() })
        rows.add(MenuPop.Row("Send", Glyphs.G.SHARE) { share() })
        rows.add(MenuPop.Row("Move to trash", Glyphs.G.TRASH, Retro.BRICK, holdMs = 600L) { toTrash() })
        menu = MenuPop(context, anchor, rows, { host.note(it) }, { menu = null })
        menu?.open(this)
    }

    private fun pin(on: Boolean) {
        note.pinned = on
        if (on && note.archived) note.archived = false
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

    private fun copyNote() {
        saveNow()
        val c = note.copy(newId = true)
        c.created = System.currentTimeMillis()
        c.pinned = false
        c.remindAt = 0
        c.repeat = Repeat.NONE
        if (c.title.isNotBlank()) c.title = c.title
        Store.put(context, c)
        host.pop()
        host.undo.show("Copied") { Store.deleteForever(context, c) }
    }

    private fun share() {
        saveNow()
        val text = note.plain()
        val imgs = note.images.map { Media.shareUri(it) }
        val i = if (imgs.isEmpty()) Intent(Intent.ACTION_SEND).setType("text/plain")
        else if (imgs.size == 1) Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, imgs[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/jpeg").putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(imgs))
        if (text.isNotBlank()) i.putExtra(Intent.EXTRA_TEXT, text)
        if (note.title.isNotBlank()) i.putExtra(Intent.EXTRA_SUBJECT, note.title)
        if (imgs.isNotEmpty()) {
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = android.content.ClipData.newRawUri("", imgs[0]).also { c -> for (u in imgs.drop(1)) c.addItem(android.content.ClipData.Item(u)) }
        }
        host.launchOutside(Intent.createChooser(i, null))
    }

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
        host.undo.show("Restored") { note.trashed = System.currentTimeMillis(); Store.put(context, note, touch = false) }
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

    /** [k] 0 is the card (or the + button), 1 the whole screen. */
    private fun frame(k: Float, r: RectF) {
        val kk = k.coerceIn(-0.05f, 1.05f)
        full.set(0f, 0f, width.toFloat(), height.toFloat())
        clip.set(r.left + (full.left - r.left) * kk, r.top + (full.top - r.top) * kk, r.right + (full.right - r.right) * kk, r.bottom + (full.bottom - r.bottom) * kk)
        clipR = 22 * d * (1f - kk).coerceIn(0f, 1f) + 2 * d
        clipToOutline = kk < 1f
        invalidateOutline()
        // The page's words come in once there's room for them, rising from where the card was.
        val a = ((kk - 0.25f) / 0.6f).coerceIn(0f, 1f)
        page.alpha = a
        page.translationY = (1f - a) * 24 * d
        under?.let { Motion.frost(it, k.coerceIn(0f, 1f)) }
    }

    override fun onShown() {
        if (sheet == null && menu == null) {
            // Back from a photo, say: the note may have changed there.
            if (!loading) refreshPhotos()
        }
        if (opened) return
        opened = true
        val r = from
        if (r != null) {
            card?.alpha = 0f
            page.alpha = 0f
            whenLaidOut {
                frame(0f, r)
                grow.snap(0f)
                grow.to(1f)
                // Drawn once into a layer while it grows, so each frame only moves pictures around.
                page.setLayerType(LAYER_TYPE_HARDWARE, null)
                growing = Motion.run(this, grow, { k -> frame(k, r) }, { page.setLayerType(LAYER_TYPE_NONE, null); clip.setEmpty(); clipToOutline = false; landed() })
            }
        } else post { landed() }
    }

    private var opened = false

    /** In place: a new note gets the keyboard (or starts recording, or picking photos). */
    private fun landed() {
        if (!isNew || trash) return
        when (start) {
            "list" -> checklist?.focusFirst()
            "voice" -> record()
            "photo" -> choosePhotos()
            else -> host.showKeyboard(bodyField)
        }
    }

    override fun onLeaving() {
        if (Voice.recording) stopRecording(keep = true)
        Voice.stopPlaying()
        saveNow()
        // Opened and left empty: nothing was kept, so nothing is left behind.
        if (kept && note.isEmpty && !trash) {
            Store.deleteForever(context, note)
            host.note("Empty note discarded")
        }
    }

    override fun leave(done: () -> Unit) {
        onLeavingEarly()
        val board = under as? BoardScreen
        board?.landing(note.id)
        val fin = { card?.alpha = 1f; board?.cardRect(note.id)?.second?.alpha = 1f; done() }
        board?.whenLaidOut {
            val gone = kept && note.isEmpty
            val r = if (gone) null else board.cardRect(note.id)?.also { it.second.alpha = 0f }?.first ?: from?.takeIf { !kept }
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
                    under?.let { Motion.frost(it, 1f - k) }
                }, fin)
                return@whenLaidOut
            }
            growing?.cancel()
            grow.snap(grow.value.coerceAtMost(1f))
            val back = Motion.sheet(1f)
            back.to(0f)
            host.hideKeyboard()
            page.setLayerType(LAYER_TYPE_HARDWARE, null)
            growing = Motion.run(this, back, { k -> frame(k, r) }, fin)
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
        val s = 1f - 0.09f * p
        pivotX = width / 2f
        pivotY = height * 0.6f
        scaleX = s; scaleY = s
        translationX = (if (fromLeft) 1f else -1f) * p * 18 * d
        clip.set(0f, 0f, width.toFloat(), height.toFloat())
        clipR = 30 * d * p
        clipToOutline = p > 0f
        invalidateOutline()
        under?.let { Motion.frost(it, 1f - 0.4f * p) }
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
            under?.let { Motion.frost(it, 0.6f + 0.4f * k) }
        }, { clip.setEmpty(); clipToOutline = false })
    }

    override fun onBack(): Boolean {
        menu?.let { if (!it.closing) { it.close(); return true } }
        sheet?.let { if (it.parent != null) { it.close(); sheet = null; return true } }
        if (Voice.recording) { stopRecording(keep = true); return true }
        if (formatShown) { bodyField.setSelection(bodyField.selectionEnd); return true }
        return false
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(saver)
        super.onDetachedFromWindow()
    }

    // For screenshots (debug builds only).
    /** For screenshots: a few words typed, so undo shows beside Done. */
    fun demoType() { bodyField.requestFocus(); bodyField.text.append(" Bring a jacket."); commit() }

    fun demoSelect() { bodyField.requestFocus(); bodyField.setSelection(0, minOf(12, bodyField.text.length)) }
    fun demoRecord() {
        recLevels.clear()
        for (i in 0 until 120) recLevels.add((0.25f + 0.6f * kotlin.math.abs(kotlin.math.sin(i * 0.37f)) * kotlin.math.abs(kotlin.math.cos(i * 0.11f))))
        recWave.bars = Voice.squash(recLevels, 40)
        recTime.text = "0:14"
        swapRow(toolsRow, recRow)
    }
    fun demoReminder() = reminder()
    fun demoMore() = more(moreTool)
    fun demoColour() = colour()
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

/**
 * A note's photos. Each is wide (the whole width, at its own shape) or small (2 or 3 to a row); the only
 * photo is wide unless you made it small. Hold one and drag it to move it; pinch one out to make it wide,
 * or in to make it small. Everything else slides to make room, on the house springs.
 */
@SuppressLint("ViewConstructor")
class PhotoGrid(ctx: Context, private val onTap: (Attachment) -> Unit) : ViewGroup(ctx) {
    private val d = resources.displayMetrics.density
    private var list: MutableList<Attachment> = ArrayList()
    val count get() = list.size
    /** Moving and resizing are off in the trash. */
    var editable = true
    /** The photos in their new order, or one has a new size. */
    var onChanged: (List<Attachment>) -> Unit = {}

    private val tiles = HashMap<String, PhotoTile>()
    private val slots = ArrayList<android.graphics.Rect>()
    private val was = HashMap<View, android.graphics.Rect>()
    private val runs = HashMap<View, Motion.Runner>()
    private val gap get() = (6 * d).toInt()

    fun set(l: List<Attachment>) {
        if (l.map { it.file + it.size } == list.map { it.file + it.size } && childCount == l.size) return
        list = l.toMutableList()
        val keep = l.map { it.id }.toSet()
        for (id in tiles.keys.toList()) if (id !in keep) tiles.remove(id)?.let { removeView(it); was.remove(it) }
        for ((i, a) in l.withIndex()) {
            val t = tiles.getOrPut(a.id) {
                PhotoTile(context, a, 16 * d).also { t ->
                    Ui.pressable(t, 0.97f)
                    t.setOnClickListener { onTap(a) }
                }
            }
            if (t.parent == null) addView(t, i) else if (indexOfChild(t) != i) { removeView(t); addView(t, i) }
        }
        requestLayout()
    }

    private fun wide(a: Attachment) = a.size == Attachment.WIDE || (a.size == Attachment.AUTO && list.size == 1)

    /** Where every photo goes in a grid [w] wide; the height it all takes. */
    private fun place(w: Int): Int {
        slots.clear()
        var y = 0
        var i = 0
        while (i < list.size) {
            val a = list[i]
            if (wide(a)) {
                val ratio = if (a.w > 0 && a.h > 0) a.h.toFloat() / a.w else 0.75f
                val h = (w * ratio.coerceIn(0.42f, 1.3f)).toInt()
                if (slots.isNotEmpty()) y += gap
                slots.add(android.graphics.Rect(0, y, w, y + h))
                y += h
                i++
                continue
            }
            // A run of small ones: 2 to a row (3 when there are 5 or more), and a lone one takes half.
            var j = i
            while (j < list.size && !wide(list[j])) j++
            val run = j - i
            val n = if (run >= 5) 3 else 2
            val cw = (w - gap * (n - 1)) / n
            val ch = (cw * 0.82f).toInt()
            for (k in 0 until run) {
                if (k % n == 0 && (slots.isNotEmpty())) y += gap
                val x = (k % n) * (cw + gap)
                slots.add(android.graphics.Rect(x, y, x + cw, y + ch))
                if (k % n == n - 1 || k == run - 1) y += ch
            }
            i = j
        }
        return y
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        val h = place(w)
        for (k in 0 until childCount) {
            val r = slots.getOrNull(k) ?: continue
            getChildAt(k).measure(MeasureSpec.makeMeasureSpec(r.width(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(r.height(), MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (k in 0 until childCount) {
            val v = getChildAt(k)
            val s = slots.getOrNull(k) ?: continue
            v.layout(s.left, s.top, s.right, s.bottom)
            val old = was[v]
            was[v] = android.graphics.Rect(s)
            if (v === dragged) { v.translationX = fingerX - grabX - s.left; v.translationY = fingerY - grabY - s.top; continue }
            if (old == null || old == s || !Motion.on) continue
            glide(v, old, s)
        }
    }

    /** From where it was (and how big) to its new place, so nothing jumps. */
    private fun glide(v: View, from: android.graphics.Rect, to: android.graphics.Rect) {
        runs.remove(v)?.cancel()
        val dx = (from.left - to.left).toFloat()
        val dy = (from.top - to.top).toFloat()
        val sx = from.width().toFloat() / to.width().coerceAtLeast(1)
        val sy = from.height().toFloat() / to.height().coerceAtLeast(1)
        v.pivotX = 0f; v.pivotY = 0f
        val s = Motion.follow(0f)
        s.to(1f)
        val apply = { k: Float ->
            v.translationX = dx * (1f - k); v.translationY = dy * (1f - k)
            v.scaleX = sx + (1f - sx) * k; v.scaleY = sy + (1f - sy) * k
        }
        apply(0f)
        runs[v] = Motion.run(v, s, apply) { runs.remove(v); v.pivotX = v.width / 2f; v.pivotY = v.height / 2f }
    }

    // ---- Holding to move, pinching to resize ----

    private var dragged: View? = null
    private var lifted = false
    private var grabX = 0f
    private var grabY = 0f
    private var fingerX = 0f
    private var fingerY = 0f
    private var downX = 0f
    private var downY = 0f
    private var downOn: View? = null
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
    private val lift = Runnable { downOn?.let { startDrag(it) } }

    private var pinched: View? = null
    private var pinch = 1f
    private val scaler = android.view.ScaleGestureDetector(ctx, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(det: android.view.ScaleGestureDetector): Boolean {
            if (!editable || dragged != null) return false
            val v = childAt(det.focusX, det.focusY) ?: return false
            removeCallbacks(lift)
            pinched = v
            pinch = 1f
            runs.remove(v)?.cancel()
            v.pivotX = det.focusX - v.left; v.pivotY = det.focusY - v.top
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        override fun onScale(det: android.view.ScaleGestureDetector): Boolean {
            val v = pinched ?: return false
            pinch *= det.scaleFactor
            // It follows your fingers a little, with give at the ends.
            val shown = 1f + (pinch - 1f) * 0.45f
            v.scaleX = shown.coerceIn(0.82f, 1.25f); v.scaleY = v.scaleX
            return true
        }
        override fun onScaleEnd(det: android.view.ScaleGestureDetector) {
            val v = pinched ?: return
            pinched = null
            val i = indexOfChild(v)
            val a = list.getOrNull(i)
            val want = when { pinch > 1.12f -> Attachment.WIDE; pinch < 0.9f -> Attachment.SMALL; else -> -1 }
            if (a != null && want >= 0 && wide(a) != (want == Attachment.WIDE)) {
                a.size = want
                Buzz.buzz(v, Buzz.Kind.CONFIRM)
                // Its new size grows from where your fingers left it.
                was[v] = android.graphics.Rect(v.left + ((1 - v.scaleX) * v.pivotX).toInt(), v.top + ((1 - v.scaleY) * v.pivotY).toInt(),
                    v.left + ((1 - v.scaleX) * v.pivotX + v.width * v.scaleX).toInt(), v.top + ((1 - v.scaleY) * v.pivotY + v.height * v.scaleY).toInt())
                v.scaleX = 1f; v.scaleY = 1f
                requestLayout()
                onChanged(list)
            } else Motion.squeeze(v, 1f)
        }
    })

    private fun childAt(x: Float, y: Float): View? {
        for (k in 0 until childCount) {
            val v = getChildAt(k)
            if (x >= v.left && x < v.right && y >= v.top && y < v.bottom) return v
        }
        return null
    }

    private fun startDrag(v: View) {
        dragged = v
        runs.remove(v)?.cancel()
        grabX = downX - v.left; grabY = downY - v.top
        fingerX = downX; fingerY = downY
        v.pivotX = v.width / 2f; v.pivotY = v.height / 2f
        // Raised above the others (drawn on top by its height), and it grows a touch once it moves.
        v.elevation = 12 * d
        lifted = false
        Buzz.buzz(v, Buzz.Kind.LONG)
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (editable) scaler.onTouchEvent(e)
        return super.dispatchTouchEvent(e)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                downOn = if (editable && list.size > 1) childAt(e.x, e.y) else null
                if (downOn != null) postDelayed(lift, Motion.HOLD_MS + 120)
            }
            MotionEvent.ACTION_MOVE -> if (dragged == null && kotlin.math.hypot(e.x - downX, e.y - downY) > slop) removeCallbacks(lift)
            MotionEvent.ACTION_POINTER_DOWN -> removeCallbacks(lift)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(lift)
                // Held and let go without moving: it just settles back.
                if (dragged != null) { drop(); return true }
            }
        }
        return dragged != null || pinched != null
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val v = dragged ?: return pinched != null
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!lifted) { lifted = true; Motion.squeeze(v, 1.06f) }
                fingerX = e.x; fingerY = e.y
                v.translationX = fingerX - grabX - v.left
                v.translationY = fingerY - grabY - v.top
                // Over another photo's place: it moves into that place, the rest make room.
                val cx = fingerX - grabX + v.width / 2f
                val cy = fingerY - grabY + v.height / 2f
                val to = slots.indices.minByOrNull { k -> val s = slots[k]; kotlin.math.hypot(s.exactCenterX() - cx, s.exactCenterY() - cy) } ?: return true
                val from = indexOfChild(v)
                if (to != from && slots[to].contains(cx.toInt(), cy.toInt())) {
                    val a = list.removeAt(from)
                    list.add(to, a)
                    removeView(v); addView(v, to)
                    Buzz.buzz(v, Buzz.Kind.TICK)
                    requestLayout()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drop()
        }
        return true
    }

    /** Let go: it settles into its place. */
    private fun drop() {
        val v = dragged ?: return
        dragged = null
        v.elevation = 0f
        Motion.squeeze(v, 1f)
        val x0 = v.translationX; val y0 = v.translationY
        val s = Motion.follow(0f)
        s.to(1f)
        runs[v] = Motion.run(v, s, { k -> v.translationX = x0 * (1f - k); v.translationY = y0 * (1f - k) }) { runs.remove(v) }
        onChanged(list)
    }
}
