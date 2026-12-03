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
            override fun afterTextChanged(s: Editable?) { if (!loading) changed() }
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
        formatRow.animate().cancel()
        if (show) {
            formatRow.visibility = View.VISIBLE
            formatRow.alpha = 0f
            formatRow.translationY = 12 * d
            formatRow.animate().alpha(1f).translationY(0f).setDuration(170).setStartDelay(0).withEndAction(null).start()
        } else {
            formatRow.animate().alpha(0f).translationY(8 * d).setDuration(120).setStartDelay(0).withEndAction { if (!formatShown) formatRow.visibility = View.GONE }.start()
        }
    }

    private fun format(kind: Int) {
        val e = bodyField.text
        val a = minOf(bodyField.selectionStart, bodyField.selectionEnd)
        val b = maxOf(bodyField.selectionStart, bodyField.selectionEnd)
        if (a < 0 || a == b) return
        if (kind == Span.H1 || kind == Span.H2) Format.heading(e, a, b, kind) else Format.toggle(e, a, b, kind)
        // Spans changing don't count as typing; count them here.
        changed()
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
        inn.visibility = View.VISIBLE
        inn.alpha = 0f
        inn.translationY = 10 * d
        inn.animate().alpha(1f).translationY(0f).setDuration(180).setStartDelay(0).start()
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
            if (!loading && note.images.size != photos.count) refreshPhotos()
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
                growing = Motion.run(this, grow, { k -> frame(k, r) }, { clip.setEmpty(); clipToOutline = false; landed() })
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

/** A note's photos: one fills the width; more sit two to a row (three, with five or more), each cropped to fit. */
class PhotoGrid(ctx: Context, private val onTap: (Attachment) -> Unit) : ViewGroup(ctx) {
    private val d = resources.displayMetrics.density
    private var list: List<Attachment> = emptyList()
    val count get() = list.size

    fun set(l: List<Attachment>) {
        if (l.map { it.file } == list.map { it.file }) return
        list = l
        removeAllViews()
        for (a in l) {
            val t = PhotoTile(context, a, 16 * d)
            Ui.pressable(t, 0.97f)
            t.setOnClickListener { onTap(a) }
            addView(t)
        }
        requestLayout()
    }

    private fun perRow() = when { list.size <= 1 -> 1; list.size <= 4 -> 2; else -> 3 }
    private val gap get() = (6 * d).toInt()

    private fun rowHeight(w: Int, n: Int): Int {
        if (list.size == 1) {
            val a = list[0]
            val ratio = if (a.w > 0 && a.h > 0) a.h.toFloat() / a.w else 0.75f
            return (w * ratio.coerceIn(0.45f, 1.25f)).toInt()
        }
        val cw = (w - gap * (n - 1)) / n
        return (cw * 0.82f).toInt()
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        val n = perRow()
        val rows = (list.size + n - 1) / n
        val rh = rowHeight(w, n)
        val cw = (w - gap * (n - 1)) / n
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(rh, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, if (rows == 0) 0 else rows * rh + (rows - 1) * gap)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val n = perRow()
        val w = r - l
        val cw = (w - gap * (n - 1)) / n
        val rh = rowHeight(w, n)
        for (i in 0 until childCount) {
            val x = (i % n) * (cw + gap)
            val y = (i / n) * (rh + gap)
            getChildAt(i).layout(x, y, x + cw, y + rh)
        }
    }
}
