package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout

/**
 * A list note: a row per item with a handle (drag it up or down to move the item, sideways to tuck it
 * under the one above), a circle to tick, and its words. Enter starts the next item; backspace in an
 * empty one removes it. Ticked items gather below, under "3 ticked", which folds away.
 */
@SuppressLint("ViewConstructor")
class ChecklistView(ctx: Context, private val note: Note, private val host: MainActivity, private val readOnly: Boolean,
                    private val onChange: () -> Unit) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val open = Ui.vbox(ctx)
    private val done = Ui.vbox(ctx)
    private val addRow = Ui.hbox(ctx)
    private val tickedHead = Ui.hbox(ctx)
    private val tickedWords = Ui.text(ctx, "", 14f, Fonts.bodyMedium, Retro.DIM)
    private val fold = GlyphTap(ctx, Glyphs.G.BACK, Retro.DIM) { foldTicked() }
    private val rows = HashMap<String, Row>()
    private var showTicked = true
    private var building = false

    init {
        orientation = VERTICAL
        addView(open, Ui.lp())
        if (!readOnly) {
            val plus = GlyphTap(ctx, Glyphs.G.PLUS, Retro.DIM) { addAtEnd() }
            addRow.addView(plus, LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { leftMargin = (18 * d).toInt() })
            val words = Ui.text(ctx, "Add an item", 16f, Fonts.body, Retro.FAINT)
            addRow.addView(words, LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (4 * d).toInt() })
            addRow.setOnClickListener { addAtEnd() }
            addView(addRow, Ui.lp(top = (2 * d).toInt()))
        }
        tickedHead.gravity = Gravity.CENTER_VERTICAL
        tickedHead.addView(fold, LayoutParams((36 * d).toInt(), (36 * d).toInt()))
        tickedHead.addView(tickedWords, LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (4 * d).toInt() })
        tickedHead.setOnClickListener { foldTicked() }
        addView(tickedHead, Ui.lp(top = (14 * d).toInt()))
        addView(done, Ui.lp())
        fold.rotation = -90f
        build()
    }

    private val ticksBelow get() = NotesApp.prefs(context).tickedToBottom

    /** Lays the rows out from the note's items, reusing the rows that stay (so the keyboard stays put). */
    fun build() {
        building = true
        val below = ticksBelow
        val openItems = if (below) note.items.filter { !it.checked } else note.items
        val doneItems = if (below) note.items.filter { it.checked } else emptyList()
        place(open, openItems)
        place(done, doneItems)
        rows.keys.retainAll(note.items.map { it.id }.toSet())
        val n = doneItems.size
        tickedHead.visibility = if (n == 0) View.GONE else View.VISIBLE
        tickedWords.text = "$n ticked"
        done.visibility = if (n > 0 && showTicked) View.VISIBLE else View.GONE
        building = false
    }

    private fun place(box: LinearLayout, items: List<Item>) {
        val want = items.map { rowFor(it) }
        for (i in box.childCount - 1 downTo 0) if (box.getChildAt(i) !in want) box.removeViewAt(i)
        for ((i, r) in want.withIndex()) {
            if (box.getChildAt(i) === r) continue
            Ui.detach(r)
            box.addView(r, i, Ui.lp())
        }
        for (r in want) r.sync()
    }

    private fun rowFor(it: Item): Row = rows.getOrPut(it.id) { Row(it) }

    private fun foldTicked() {
        showTicked = !showTicked
        Buzz.buzz(this, Buzz.Kind.TICK)
        fold.animate().rotation(if (showTicked) -90f else 180f).setDuration(200).setStartDelay(0).start()
        if (showTicked) {
            done.visibility = View.VISIBLE
            done.alpha = 0f
            done.animate().alpha(1f).setDuration(200).setStartDelay(0).start()
        } else done.visibility = View.GONE
    }

    fun focusFirst() {
        if (note.items.isEmpty()) note.items.add(Item())
        build()
        val first = note.items.firstOrNull { !it.checked } ?: note.items.first()
        rows[first.id]?.focus(0)
    }

    fun focusLast() {
        val last = note.items.lastOrNull { !it.checked }
        if (last == null || last.text.isNotEmpty()) addAtEnd() else rows[last.id]?.focus(last.text.length)
    }

    private fun addAtEnd() {
        if (readOnly) return
        val lastOpen = note.items.indexOfLast { !it.checked }
        val it = Item()
        note.items.add(lastOpen + 1, it)
        build()
        rows[it.id]?.focus(0)
        onChange()
    }

    /** Enter: the words after the cursor move to a new item below (an empty item at the end of a run of them stays one). */
    private fun split(item: Item, at: Int) {
        val i = note.items.indexOf(item)
        if (i < 0) return
        val r = rows[item.id] ?: return
        val text = r.edit.text.toString()
        val cut = at.coerceIn(0, text.length)
        // Enter in an empty, tucked-in item: it comes back out instead (as in Keep).
        if (text.isEmpty() && item.indent > 0) { item.indent = 0; r.sync(); onChange(); return }
        item.text = text.substring(0, cut)
        val next = Item(text = text.substring(cut), indent = item.indent)
        note.items.add(i + 1, next)
        r.setText(item.text)
        build()
        rows[next.id]?.focus(0)
        onChange()
    }

    /** Backspace at the start: joins this item onto the one above (or, empty, simply removes it). */
    private fun joinUp(item: Item) {
        val i = note.items.indexOf(item)
        val above = (i - 1 downTo 0).map { note.items[it] }.firstOrNull { it.checked == item.checked || !ticksBelow }
        if (item.indent > 0 && rows[item.id]?.edit?.text.isNullOrEmpty()) { item.indent = 0; rows[item.id]?.sync(); onChange(); return }
        if (above == null) {
            if (item.text.isEmpty() && note.items.size > 1) { note.items.remove(item); build(); onChange() }
            return
        }
        val r = rows[item.id] ?: return
        val mine = r.edit.text.toString()
        val ar = rows[above.id] ?: return
        val theirs = ar.edit.text.toString()
        above.text = theirs + mine
        note.items.remove(item)
        ar.setText(above.text)
        build()
        ar.focus(theirs.length)
        onChange()
    }

    private fun tick(item: Item, on: Boolean) {
        Buzz.buzz(this, if (on) Buzz.Kind.CONFIRM else Buzz.Kind.SOFT)
        item.checked = on
        // A tucked-in item goes with the one it's under.
        if (item.indent == 0) {
            val i = note.items.indexOf(item)
            var j = i + 1
            while (j < note.items.size && note.items[j].indent > 0) { note.items[j].checked = on; j++ }
        }
        host.hideKeyboard()
        // A beat for the tick to draw itself, then it moves down (or back up).
        postDelayed({ build(); onChange() }, if (ticksBelow) 260L else 0L)
        if (!ticksBelow) onChange()
    }

    private fun remove(item: Item) {
        val at = note.items.indexOf(item)
        if (at < 0) return
        note.items.removeAt(at)
        build()
        onChange()
        host.undo.show("Item removed") { note.items.add(at.coerceIn(0, note.items.size), item); build(); onChange() }
    }

    // ---- Dragging a row ----

    private var dragging: Row? = null
    private var dragY0 = 0f
    private var dragX0 = 0f
    private var indentAt0 = 0

    private fun startDrag(r: Row, e: MotionEvent) {
        if (readOnly) return
        host.hideKeyboard()
        dragging = r
        dragY0 = e.rawY
        dragX0 = e.rawX
        indentAt0 = r.item.indent
        r.elevation = 8 * d
        r.animate().scaleX(1.02f).scaleY(1.02f).setDuration(120).setStartDelay(0).start()
        r.background = Glass(18 * d, d, Retro.withAlpha(Retro.SHEET, 0.9f), Glass.Depth.FLOAT)
        Buzz.buzz(r, Buzz.Kind.LONG)
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun dragMove(e: MotionEvent) {
        val r = dragging ?: return
        val box = r.parent as? LinearLayout ?: return
        r.translationY = e.rawY - dragY0
        // Sideways: tuck under the item above, or bring back out.
        val dx = e.rawX - dragX0
        val want = when { dx > 36 * d -> 1; dx < -36 * d -> 0; else -> indentAt0 }
        val idx = box.indexOfChild(r)
        if (want != r.item.indent && !(want == 1 && idx == 0)) { r.item.indent = want; r.sync(); Buzz.buzz(r, Buzz.Kind.TICK) }
        // Past the middle of a neighbour: they swap places.
        val mid = r.top + r.translationY + r.height / 2f
        val up = if (idx > 0) box.getChildAt(idx - 1) else null
        val down = if (idx < box.childCount - 1) box.getChildAt(idx + 1) else null
        if (up != null && mid < up.top + up.height / 2f) swap(box, r, up as Row, -1)
        else if (down != null && mid > down.top + down.height / 2f) swap(box, r, down as Row, 1)
    }

    private fun swap(box: LinearLayout, r: Row, other: Row, dir: Int) {
        val a = note.items.indexOf(r.item)
        val b = note.items.indexOf(other.item)
        if (a < 0 || b < 0) return
        note.items[a] = other.item
        note.items[b] = r.item
        val shift = other.height * dir
        val oldTop = r.top
        box.removeView(r)
        box.addView(r, box.indexOfChild(other) + (if (dir > 0) 1 else 0), Ui.lp())
        // Keep the dragged row under the finger as it changes slots; the other one slides out of the way.
        dragY0 += shift
        r.translationY -= shift.toFloat()
        other.translationY = -shift.toFloat()
        other.animate().translationY(0f).setDuration(160).setStartDelay(0).start()
        if (oldTop != r.top) Buzz.buzz(r, Buzz.Kind.TICK)
    }

    private fun endDrag() {
        val r = dragging ?: return
        dragging = null
        r.elevation = 0f
        r.background = null
        r.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(180).setStartDelay(0).start()
        // The first item can't be tucked under nothing.
        val first = note.items.firstOrNull()
        if (first != null && first.indent > 0) { first.indent = 0; rows[first.id]?.sync() }
        onChange()
    }

    /** One item: handle, tick circle, words, and (while you're in it) a cross to remove it. */
    private inner class Row(val item: Item) : LinearLayout(context) {
        val handle = Handle()
        val check = CheckCircle(context)
        val edit = EditText(context)
        val cross = GlyphTap(context, Glyphs.G.CLOSE, Retro.DIM) { remove(item) }
        private var setting = false

        init {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
            addView(handle, LayoutParams((22 * d).toInt(), (40 * d).toInt()))
            addView(check, LayoutParams((36 * d).toInt(), (40 * d).toInt()))
            noteField(edit, "", 16.5f, multiline = false)
            edit.setPadding(0, (9 * d).toInt(), 0, (9 * d).toInt())
            edit.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NEXT
            addView(edit, LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (6 * d).toInt() })
            addView(cross, LayoutParams((36 * d).toInt(), (40 * d).toInt()))
            cross.visibility = View.INVISIBLE
            if (readOnly) {
                edit.isFocusable = false
                handle.visibility = View.INVISIBLE
            } else {
                check.setOnClickListener { tick(item, !item.checked) }
                edit.setOnEditorActionListener { _, a, ev ->
                    if (a == EditorInfo.IME_ACTION_NEXT || a == EditorInfo.IME_ACTION_DONE || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { split(item, edit.selectionStart); true } else false
                }
                edit.setOnKeyListener { _, code, ev ->
                    if (code == KeyEvent.KEYCODE_DEL && ev.action == KeyEvent.ACTION_DOWN && edit.selectionStart == 0 && edit.selectionEnd == 0) { joinUp(item); true }
                    else false
                }
                edit.setOnFocusChangeListener { _, has -> cross.visibility = if (has) View.VISIBLE else View.INVISIBLE }
                edit.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        if (setting || building) return
                        val t = s?.toString().orEmpty()
                        // Pasted lines become items of their own.
                        if (t.contains('\n')) { pasted(t); return }
                        item.text = t
                        onChange()
                    }
                })
            }
            sync()
        }

        private fun pasted(t: String) {
            val parts = t.split('\n').map { it.trimEnd('\r') }
            item.text = parts.first()
            setText(item.text)
            var at = note.items.indexOf(item)
            var last = item
            for (p in parts.drop(1)) {
                if (p.isBlank()) continue
                last = Item(text = p, indent = item.indent)
                note.items.add(++at, last)
            }
            build()
            rows[last.id]?.focus(last.text.length)
            onChange()
        }

        fun setText(s: String) {
            setting = true
            edit.setText(s)
            setting = false
        }

        fun sync() {
            if (edit.text.toString() != item.text) setText(item.text)
            check.set(item.checked, animate = isAttachedToWindow)
            edit.setTextColor(if (item.checked) Retro.DIM else Retro.INK)
            edit.paintFlags = if (item.checked) edit.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else edit.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            setPadding((item.indent * 26 * d).toInt(), 0, 0, 0)
        }

        fun focus(at: Int) {
            edit.requestFocus()
            edit.setSelection(at.coerceIn(0, edit.text.length))
            host.showKeyboard(edit)
        }

        /** Six dots: hold and drag. */
        inner class Handle : View(context) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.withAlpha(Retro.INK, 0.3f) }
            override fun onDraw(c: Canvas) {
                val cx = width / 2f
                val cy = 20 * d
                for (i in -1..1) for (j in 0..1) c.drawCircle(cx + (j - 0.5f) * 5 * d, cy + i * 5 * d, 1.4f * d, p)
            }

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> startDrag(this@Row, e)
                    MotionEvent.ACTION_MOVE -> dragMove(e)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endDrag()
                }
                return true
            }
        }
    }
}
