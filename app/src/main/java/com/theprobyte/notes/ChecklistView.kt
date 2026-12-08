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
 * A checklist in a note: a row per item with a circle to tick (or hold, then drag up or down to move the
 * item, sideways to tuck it under the one above) and its words. Enter starts the next item; backspace in an
 * empty one removes it. Ticked items gather below, under "3 ticked", which folds away. Enter in an
 * empty item ends the list (words follow), and backspace at the start of the first item turns it
 * back into words: see [Edges].
 */
@SuppressLint("ViewConstructor")
class ChecklistView(ctx: Context, val block: Block, private val host: MainActivity, private val readOnly: Boolean,
                    private val onChange: () -> Unit, private val edges: Edges? = null) : LinearLayout(ctx) {
    /** What happens at a list's ends, where it meets the words around it. */
    interface Edges {
        /** Enter in an empty item: the list stops there and words go on below. */
        fun leave(list: ChecklistView, item: Item)
        /** Backspace at the start of the first item: it becomes a line of words, joined to what's above. */
        fun backOut(list: ChecklistView, item: Item)
        /** Words being typed into [item] (for suggestions from what this list has held before). */
        fun typing(list: ChecklistView, item: Item, edit: EditText, text: String) {}
        /** An item dragged out of this list and let go at [rawY]: true if another list took it. */
        fun moveOut(list: ChecklistView, item: Item, rawY: Float): Boolean = false
    }
    private val d = resources.displayMetrics.density
    private val open = Ui.vbox(ctx)
    private val done = Ui.vbox(ctx)
    private val addRow = Ui.hbox(ctx)
    private val tickedHead = Ui.hbox(ctx)
    private val tickedWords = Ui.text(ctx, "", 14f, Fonts.bodyMedium, Retro.DIM).apply { fontFeatureSettings = "tnum" }
    // Prices in the items, added up, under the list (only when there are some).
    private val totalWords = Ui.text(ctx, "", 14f, Fonts.mono, Retro.DIM)
    private val fold = GlyphTap(ctx, Glyphs.G.BACK, Retro.DIM) { foldTicked() }
    private val rows = HashMap<String, Row>()
    private var showTicked = true
    private var building = false
    // Where each row was before a rebuild, and the rows sliding to their new places (declared above init: build runs there).
    private val was = HashMap<Row, Float>()
    private val slides = HashMap<Row, Motion.Runner>()
    private var built = false
    /** An item's words changed, or its cursor moved (the editor marks links and times in it, and offers them above the dock). */
    var onTyped: ((EditText) -> Unit)? = null
    var onSelection: ((NoteEdit, Int, Int) -> Unit)? = null
    /** Rows were picked, or let go (see [pickedItems]). */
    var onRows: ((ChecklistView) -> Unit)? = null

    init {
        orientation = VERTICAL
        // A dragged item can be carried out past the list's edges (into another list).
        clipChildren = false
        open.clipChildren = false
        addView(open, Ui.lp())
        // No "add" line: Enter on an item starts the next one.
        addRow.gravity = Gravity.END
        addRow.addView(totalWords, LayoutParams(Ui.WRAP, Ui.WRAP).apply { rightMargin = (12 * d).toInt() })
        addView(addRow, Ui.lp(top = (2 * d).toInt()))
        tickedHead.gravity = Gravity.CENTER_VERTICAL
        tickedHead.addView(fold, LayoutParams((36 * d).toInt(), (36 * d).toInt()))
        tickedHead.addView(tickedWords, LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (4 * d).toInt() })
        tickedHead.setOnClickListener { foldTicked() }
        addView(tickedHead, Ui.lp(top = (14 * d).toInt()))
        addView(done, Ui.lp())
        fold.rotation = -90f
        build()
    }

    // A numbered list keeps ticked steps where they are: their place is their number.
    private val ticksBelow get() = NotesApp.prefs(context).tickedToBottom && !block.numbered

    /** "Total $42.50" from the prices in the items (and how much of it is ticked). */
    private fun refreshTotal() {
        val all = Calc.total(block.items.map { it.text })
        totalWords.text = if (all == null) "" else {
            val ticked = Calc.total(block.items.filter { it.checked }.map { it.text })?.first
            "Total " + all.first + (if (ticked != null) " · $ticked ticked" else "")
        }
        totalWords.visibility = if (all == null) View.GONE else View.VISIBLE
        addRow.visibility = totalWords.visibility
    }

    /** Puts [text] in [item] (a suggestion picked), the cursor at its end. */
    fun fill(item: Item, text: String) {
        val r = rows[item.id] ?: return
        item.text = text
        r.setText(text)
        r.focus(text.length)
        refreshTotal()
        onChange()
    }

    /** Where [r] sits now, in this view's own coordinates (its slide included). */
    private fun yOf(r: Row): Float {
        val box = r.parent as? View ?: return Float.NaN
        if (box.visibility != View.VISIBLE || r.height == 0) return Float.NaN
        return box.top + r.top + r.translationY
    }

    /**
     * Lays the rows out from the note's items, reusing the rows that stay (so the keyboard stays put).
     * Rows that move (a ticked item going down, a new one pushing the rest along) slide there on the
     * settle spring; new ones rise in.
     */
    fun build() {
        was.clear()
        if (built && Motion.on) for (r in rows.values) { val y = yOf(r); if (!y.isNaN()) was[r] = y }
        building = true
        val below = ticksBelow
        val openItems = if (below) block.items.filter { !it.checked } else block.items
        val doneItems = if (below) block.items.filter { it.checked } else emptyList()
        place(open, openItems)
        place(done, doneItems)
        rows.keys.retainAll(block.items.map { it.id }.toSet())
        val n = doneItems.size
        tickedHead.visibility = if (n == 0) View.GONE else View.VISIBLE
        tickedWords.text = "$n ticked"
        refreshTotal()
        done.visibility = if (n > 0 && showTicked) View.VISIBLE else View.GONE
        building = false
        if (built && Motion.on && dragging == null) slideAfterLayout()
        built = true
    }

    private fun slideAfterLayout() {
        val before = HashMap(was)
        viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                viewTreeObserver.removeOnPreDrawListener(this)
                for (r in rows.values) {
                    if (r.parent == null || (r.parent as View).visibility != View.VISIBLE) continue
                    val old = before[r]
                    slides.remove(r)?.cancel()
                    val now = (r.parent as View).top + r.top.toFloat()
                    if (old == null) {
                        // A new item: it rises into its place.
                        r.alpha = 0f
                        r.translationY = 10 * d
                        val s = Motion.sheet(0f)
                        s.to(1f)
                        slides[r] = Motion.run(r, s, { k -> r.alpha = k.coerceIn(0f, 1f); r.translationY = 10 * d * (1f - k) }, { slides.remove(r) })
                        continue
                    }
                    val dy = old - now
                    if (kotlin.math.abs(dy) < 1f) { r.translationY = 0f; continue }
                    r.translationY = dy
                    r.alpha = 1f
                    val s = Motion.settle(0f)
                    s.to(1f)
                    slides[r] = Motion.run(r, s, { k -> r.translationY = dy * (1f - k) }, { slides.remove(r) })
                }
                return true
            }
        })
    }

    private fun place(box: LinearLayout, items: List<Item>) {
        val want = items.map { rowFor(it) }
        for (i in box.childCount - 1 downTo 0) {
            val r = box.getChildAt(i)
            if (r in want) continue
            // An item taken out fades where it was; one moving to the other part (ticked) just goes there.
            // (One swiped off has already gone: the rows under it close up, with no copy fading where it was.)
            if (r is Row && r.swept) { box.removeViewAt(i); r.unsweep() }
            else if (r is Row && block.items.none { it === r.item } && built) Motion.fadeAway(box, r) else box.removeViewAt(i)
        }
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
        // The arrow turns on the pop spring; the ticked items rise in under it, or sink away.
        val from = fold.rotation
        val to = if (showTicked) -90f else 180f
        val s = Motion.pop(0f)
        s.to(1f)
        Motion.run(fold, s, { k -> fold.rotation = from + (to - from) * k })
        Motion.show(done, showTicked, 6f)
    }

    /** Where an item let go at [rawY] (on screen) would go among this list's items. */
    fun indexAt(rawY: Float): Int {
        val at = IntArray(2)
        for ((i, it) in block.items.withIndex()) {
            if (it.checked && ticksBelow) continue
            val r = rows[it.id] ?: continue
            r.getLocationOnScreen(at)
            if (rawY < at[1] + r.height / 2f) return i
        }
        return block.items.indexOfLast { !it.checked } + 1
    }

    /** Every item's field (for finding words in the note). */
    fun edits(): List<EditText> = rows.values.map { it.edit }

    /** [id]'s field, unfolding the ticked items if it's among them. */
    fun editOf(id: String): EditText? {
        val r = rows[id] ?: return null
        if (r.parent === done && !showTicked) foldTicked()
        return r.edit
    }

    /** Every row shows its item as it is now (after the items changed underneath). */
    fun syncAll() { for (r in rows.values) r.sync() }

    /** Ticks changed somewhere else (the shade, or a repeating reminder starting the list afresh): shown here too. */
    fun syncTicks() {
        val off = rows.values.filter { it.check.checked != it.item.checked }
        if (off.isEmpty()) return
        for (r in off) r.sync()
        build()
    }

    fun focusFirst() {
        if (block.items.isEmpty()) block.items.add(Item())
        build()
        val first = block.items.firstOrNull { !it.checked } ?: block.items.first()
        rows[first.id]?.focus(0)
    }

    /** Puts the cursor in [id]'s item, [at] letters in. */
    fun focusItem(id: String, at: Int) {
        rows[id]?.focus(at)
    }

    /** The item and where in it the cursor is, if it's in this list. */
    fun cursor(): Pair<String, Int>? {
        for ((id, r) in rows) if (r.edit.hasFocus()) return id to r.edit.selectionStart
        return null
    }

    fun focusLast() {
        val last = block.items.lastOrNull { !it.checked }
        if (last == null || last.text.isNotEmpty()) addAtEnd() else rows[last.id]?.focus(last.text.length)
    }

    private fun addAtEnd() {
        if (readOnly) return
        val lastOpen = block.items.indexOfLast { !it.checked }
        val it = Item()
        block.items.add(lastOpen + 1, it)
        build()
        rows[it.id]?.focus(0)
        onChange()
    }

    /** Enter: the words after the cursor move to a new item below (an empty item at the end of a run of them stays one). */
    private fun split(item: Item, at: Int) {
        val i = block.items.indexOf(item)
        if (i < 0) return
        val r = rows[item.id] ?: return
        val text = r.edit.text.toString()
        val cut = at.coerceIn(0, text.length)
        // Enter in an empty, tucked-in item: it comes back out instead (as in Keep).
        if (text.isEmpty() && item.indent > 0) { item.indent = 0; r.sync(); onChange(); return }
        // Enter in an empty item: the list ends here.
        if (text.isEmpty() && edges != null && !item.checked) { edges.leave(this, item); return }
        item.text = text.substring(0, cut)
        val next = Item(text = text.substring(cut), indent = item.indent)
        block.items.add(i + 1, next)
        r.setText(item.text)
        build()
        rows[next.id]?.focus(0)
        onChange()
    }

    /** Backspace at the start: joins this item onto the one above (or, empty, simply removes it). */
    private fun joinUp(item: Item) {
        val i = block.items.indexOf(item)
        val above = (i - 1 downTo 0).map { block.items[it] }.firstOrNull { it.checked == item.checked || !ticksBelow }
        if (item.indent > 0 && rows[item.id]?.edit?.text.isNullOrEmpty()) { item.indent = 0; rows[item.id]?.sync(); onChange(); return }
        if (above == null) {
            if (edges != null && !item.checked) { item.text = rows[item.id]?.edit?.text?.toString() ?: item.text; edges.backOut(this, item); return }
            if (item.text.isEmpty() && block.items.size > 1) { block.items.remove(item); build(); onChange() }
            return
        }
        val r = rows[item.id] ?: return
        val mine = r.edit.text.toString()
        val ar = rows[above.id] ?: return
        val theirs = ar.edit.text.toString()
        above.text = theirs + mine
        block.items.remove(item)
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
            val i = block.items.indexOf(item)
            var j = i + 1
            while (j < block.items.size && block.items[j].indent > 0) { block.items[j].checked = on; j++ }
        }
        host.hideKeyboard()
        // The tick draws itself and a line runs through the words straight away...
        for (r in rows.values) r.sync()
        // ...then, a beat later, it moves down (or back up).
        postDelayed({ build(); onChange() }, if (ticksBelow) 260L else 0L)
        if (!ticksBelow) onChange()
    }

    private fun remove(item: Item) {
        val at = block.items.indexOf(item)
        if (at < 0) return
        block.items.removeAt(at)
        build()
        onChange()
        host.undo.show("Item taken out") { block.items.add(at.coerceIn(0, block.items.size), item); build(); onChange() }
    }

    // ---- Picking rows ----
    // Hold an item's words (they're selected, as anywhere) and carry on down or up past its row: every row
    // the finger passes is picked, lit in mustard. Then a tap on a row adds it or takes it out, and the dock
    // offers what to do with them all. Near the top or bottom of the screen, the note scrolls along.

    private val picked = LinkedHashSet<String>()
    private var picking = false
    private var tapPicks = false
    private var pickDown: Row? = null
    private var pickX = 0f
    private var pickY = 0f
    private var pickLastY = 0f
    private val pickSlop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop

    /** The picked items, in the list's order. */
    fun pickedItems(): List<Item> = block.items.filter { it.id in picked }
    val hasPicked get() = picked.isNotEmpty()

    /** Lets every picked row go. */
    fun clearPicked() {
        if (picked.isEmpty()) return
        picked.clear()
        for (r in rows.values) r.invalidate()
        onRows?.invoke(this)
    }

    /** The rows as they show, top to bottom (ticked ones under the rest when they're kept below). */
    private fun shownRows(): List<Row> {
        val out = ArrayList<Row>()
        for (box in listOf(open, done)) if (box.visibility == View.VISIBLE) for (i in 0 until box.childCount) (box.getChildAt(i) as? Row)?.let { out.add(it) }
        return out
    }

    /** The row at [rawY] on the screen; past the ends, the first or last ([exact]: none). */
    private fun rowAt(rawY: Float, exact: Boolean): Row? {
        val shown = shownRows()
        val at = IntArray(2)
        for (r in shown) {
            r.getLocationOnScreen(at)
            if (rawY >= at[1] && rawY < at[1] + r.height) return r
        }
        if (exact || shown.isEmpty()) return null
        shown.first().getLocationOnScreen(at)
        return if (rawY < at[1]) shown.first() else shown.last()
    }

    private fun pickTo(rawY: Float) {
        val shown = shownRows()
        val a = shown.indexOf(pickDown ?: return)
        val b = shown.indexOf(rowAt(rawY, exact = false))
        if (a < 0 || b < 0) return
        val now = shown.subList(minOf(a, b), maxOf(a, b) + 1).map { it.item.id }
        if (now == picked.toList()) return
        picked.clear(); picked.addAll(now)
        Buzz.buzz(this, Buzz.Kind.TICK)
        for (r in rows.values) r.invalidate()
        onRows?.invoke(this)
    }

    // Near the top or bottom of the screen while picking: the note scrolls and the picking follows.
    private val pickScroll = object : Runnable {
        override fun run() {
            if (!picking) return
            val sc = scroller ?: return
            val at = IntArray(2)
            sc.getLocationOnScreen(at)
            val edge = 72 * d
            val top = at[1] + edge
            val bottom = at[1] + sc.height - sc.paddingBottom - edge
            val by = when {
                pickLastY < top -> -((top - pickLastY) / edge).coerceAtMost(1f) * 14 * d
                pickLastY > bottom -> ((pickLastY - bottom) / edge).coerceAtMost(1f) * 14 * d
                else -> 0f
            }
            if (by != 0f) { sc.scrollBy(0, by.toInt()); pickTo(pickLastY) }
            postOnAnimation(this)
        }
    }

    private fun cancelChildren(e: MotionEvent) {
        val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (readOnly || dragging != null) return super.dispatchTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                picking = false
                pickDown = rowAt(e.rawY, exact = true)
                pickX = e.rawX; pickY = e.rawY
                // While rows are picked, a tap on a row adds it or takes it out (it doesn't type).
                tapPicks = picked.isNotEmpty()
                if (tapPicks) return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (picking) { pickLastY = e.rawY; pickTo(e.rawY); return true }
                if (tapPicks) {
                    if (kotlin.math.hypot(e.rawX - pickX, e.rawY - pickY) > pickSlop) tapPicks = false
                    return true
                }
                val r = pickDown
                if (r != null && r.edit.hasSelection()) {
                    val at = IntArray(2)
                    r.getLocationOnScreen(at)
                    val past = 8 * d
                    if (e.rawY < at[1] - past || e.rawY > at[1] + r.height + past) {
                        // Out of the item's own row with words held: from here it picks rows.
                        picking = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        cancelChildren(e)
                        r.edit.setSelection(r.edit.selectionEnd)
                        r.edit.clearFocus()
                        host.hideKeyboard()
                        picked.clear()
                        pickLastY = e.rawY
                        pickTo(e.rawY)
                        postOnAnimation(pickScroll)
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (picking) {
                    picking = false
                    removeCallbacks(pickScroll)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    onRows?.invoke(this)
                    return true
                }
                if (tapPicks) {
                    tapPicks = false
                    val r = if (e.actionMasked == MotionEvent.ACTION_UP) rowAt(e.rawY, exact = true) else null
                    if (r != null) {
                        if (!picked.remove(r.item.id)) picked.add(r.item.id)
                        Buzz.buzz(this, Buzz.Kind.TICK)
                        r.invalidate()
                        onRows?.invoke(this)
                    }
                    return true
                }
            }
        }
        if (tapPicks) return true
        return super.dispatchTouchEvent(e)
    }

    /** For screenshots: items [from] to [to] picked. */
    fun demoPick(from: Int, to: Int) {
        picked.clear()
        picked.addAll(block.items.drop(from).take(to - from + 1).map { it.id })
        for (r in rows.values) r.invalidate()
        onRows?.invoke(this)
    }

    /** The picked items' words, one to a line. */
    fun pickedText(): String = pickedItems().joinToString("\n") { it.text }

    /** Takes the picked items out of the list. */
    fun removePicked() {
        val gone = pickedItems().toSet()
        if (gone.isEmpty()) return
        block.items.removeAll(gone)
        picked.clear()
        build()
        onChange()
        onRows?.invoke(this)
    }

    /** Ticks every picked item (or unticks them, if they're all ticked already). */
    fun tickPicked() {
        val items = pickedItems()
        if (items.isEmpty()) return
        val on = !items.all { it.checked }
        for (it in items) it.checked = on
        Buzz.buzz(this, if (on) Buzz.Kind.CONFIRM else Buzz.Kind.SOFT)
        for (r in rows.values) r.sync()
        postDelayed({ build(); onChange() }, if (ticksBelow) 260L else 0L)
        if (!ticksBelow) onChange()
    }

    /** Puts new words in items (Clean up), keeping everything else about them. */
    fun setTexts(texts: Map<String, String>) {
        for (it in block.items) texts[it.id]?.let { t -> it.text = t; rows[it.id]?.setText(t) }
        refreshTotal()
        onChange()
    }

    // ---- Dragging a row ----
    // The row follows your finger; the others slide aside to make a gap where it would land. Nothing
    // moves between boxes until you let go (taking a view out mid-drag would end the drag).

    private var dragging: Row? = null
    private var dragBox: LinearLayout? = null
    private var dragY0 = 0f
    private var dragX0 = 0f
    private var indentAt0 = 0
    private var from = 0
    private var slot = 0
    private var scrolled = 0f
    private var lastRawY = 0f
    private val gaps = HashMap<Row, Spring>()
    private val gapRuns = HashMap<Row, Motion.Runner>()
    private val scroller get() = generateSequence(parent) { it.parent }.firstOrNull { it is android.widget.ScrollView } as? android.widget.ScrollView

    private fun startDrag(r: Row, rawX: Float, rawY: Float) {
        if (readOnly || dragging != null) return
        val box = r.parent as? LinearLayout ?: return
        host.hideKeyboard()
        dragging = r
        dragBox = box
        dragY0 = rawY
        dragX0 = rawX
        lastRawY = rawY
        scrolled = 0f
        indentAt0 = r.item.indent
        from = box.indexOfChild(r)
        slot = from
        for (s in slides.values) s.cancel()
        slides.clear()
        for (i in 0 until box.childCount) (box.getChildAt(i) as? Row)?.let { if (it !== r) it.translationY = 0f }
        r.translationY = 0f
        r.elevation = 8 * d
        Motion.squeeze(r, 1.025f)
        r.background = Glass(18 * d, d, Retro.withAlpha(Retro.SHEET, 0.92f), Glass.Depth.FLOAT)
        Buzz.buzz(r, Buzz.Kind.LONG)
        parent?.requestDisallowInterceptTouchEvent(true)
        postOnAnimation(edgeScroll)
    }

    private fun dragMove(e: MotionEvent) {
        val r = dragging ?: return
        lastRawY = e.rawY
        follow(r)
        // Sideways: tuck under the item above, or bring back out.
        val dx = e.rawX - dragX0
        val want = when { dx > 36 * d -> 1; dx < -36 * d -> 0; else -> indentAt0 }
        if (want != r.item.indent && !(want == 1 && slot == 0)) { r.item.indent = want; r.sync(); Buzz.buzz(r, Buzz.Kind.TICK) }
    }

    /** Puts the row under the finger and works out where it would land. */
    private fun follow(r: Row) {
        val box = dragBox ?: return
        r.translationY = lastRawY - dragY0 + scrolled
        val mid = r.top + r.translationY + r.height / 2f
        // Its new place: after every other row whose middle is above its middle.
        var to = 0
        for (i in 0 until box.childCount) {
            val o = box.getChildAt(i)
            if (o === r) continue
            if (o.top + o.height / 2f < mid) to++
        }
        if (to == slot) return
        slot = to
        Buzz.buzz(r, Buzz.Kind.TICK)
        val h = r.height.toFloat()
        for (i in 0 until box.childCount) {
            val o = box.getChildAt(i) as? Row ?: continue
            if (o === r) continue
            val want = when {
                from < slot && i in (from + 1)..slot -> -h
                from > slot && i in slot until from -> h
                else -> 0f
            }
            val s = gaps.getOrPut(o) { Motion.follow(o.translationY) }
            if (s.target == want) continue
            s.to(want)
            gapRuns.remove(o)?.cancel()
            gapRuns[o] = Motion.run(o, s, { v -> o.translationY = v }, { gapRuns.remove(o) })
        }
    }

    /** Held near the top or bottom of what you can see, the page scrolls along. */
    private val edgeScroll = object : Runnable {
        override fun run() {
            val r = dragging ?: return
            val sv = scroller
            if (sv != null) {
                val at = IntArray(2)
                sv.getLocationOnScreen(at)
                val top = at[1] + 90 * d
                val bottom = at[1] + sv.height - sv.paddingBottom - 40 * d
                val speed = when {
                    lastRawY < top -> -((top - lastRawY) / (90 * d)).coerceAtMost(1f)
                    lastRawY > bottom -> ((lastRawY - bottom) / (90 * d)).coerceAtMost(1f)
                    else -> 0f
                }
                if (speed != 0f) {
                    val y0 = sv.scrollY
                    sv.scrollBy(0, (speed * 18 * d).toInt())
                    val moved = sv.scrollY - y0
                    if (moved != 0) { scrolled += moved; follow(r) }
                }
            }
            postOnAnimation(this)
        }
    }

    private fun endDrag() {
        val r = dragging ?: return
        val box = dragBox ?: return
        removeCallbacks(edgeScroll)
        for (g in gapRuns.values) g.cancel()
        gapRuns.clear()
        gaps.clear()
        r.elevation = 0f
        r.background = null
        Motion.squeeze(r, 1f)
        // Let go outside this list, over another one: it goes there.
        val at = IntArray(2)
        getLocationOnScreen(at)
        if ((lastRawY < at[1] - 6 * d || lastRawY > at[1] + height + 6 * d)) {
            dragging = null
            dragBox = null
            if (edges?.moveOut(this, r.item, lastRawY) == true) {
                r.translationY = 0f
                for (i in 0 until box.childCount) box.getChildAt(i).translationY = 0f
                return
            }
            dragging = r
            dragBox = box
        }
        // The rows of this box in their new order; the note's items take it, in the places they had.
        val now = (0 until box.childCount).mapNotNull { box.getChildAt(it) as? Row }.toMutableList()
        now.remove(r)
        now.add(slot.coerceIn(0, now.size), r)
        val mine = now.map { it.item }.toHashSet()
        val it = now.iterator()
        for (i in block.items.indices) if (block.items[i] in mine && it.hasNext()) block.items[i] = it.next().item
        // The first item can't be tucked under nothing.
        val first = block.items.firstOrNull()
        if (first != null && first.indent > 0) { first.indent = 0; rows[first.id]?.sync() }
        dragging = null
        dragBox = null
        // Everything slides from where it shows now to its new place.
        build()
        onChange()
    }

    /** One item: its tick circle (tap to tick, hold to move it) and its words. Backspace an empty one to take it out. */
    private inner class Row(val item: Item) : LinearLayout(context) {
        val check = CheckCircle(context)
        val edit = NoteEdit(context)
        // Holding the circle: a beat, then the item lifts and follows the finger.
        private var heldDown = false
        private var lifted = false
        private var hx = 0f
        private var hy = 0f
        private val lift = Runnable { if (heldDown && !lifted) { lifted = true; check.isPressed = false; startDrag(this, hx, hy) } }
        private var setting = false
        // Ticking draws a line through the words, left to right; unticking draws it back.
        private val strike = Motion.text(if (item.checked) 1f else 0f)
        private var strikeRun: Motion.Runner? = null
        private val strikePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        // Swiped sideways: right ticks it, left takes it out. How far it's gone, and which way it'll go if let go now.
        private var swipe = 0f
        private var swiping = false
        private var armed = 0
        private var sx0 = 0f
        private var sy0 = 0f
        private var swipeRun: Motion.Runner? = null
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        private val swipePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val swipeGlyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val swipeRect = android.graphics.RectF()
        /** Swiped all the way off: it's gone from view, and leaves without fading back in. */
        var swept = false
            private set

        /** Ready to show again (brought back by the pill). */
        fun unsweep() { swept = false; swipe = 0f; swipeRun?.cancel(); swipeRun = null; invalidate() }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
            addView(check, LayoutParams((44 * d).toInt(), (40 * d).toInt()).apply { leftMargin = (4 * d).toInt() })
            noteField(edit, "", 16.5f, multiline = false)
            edit.setPadding(0, (9 * d).toInt(), 0, (9 * d).toInt())
            edit.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NEXT
            addView(edit, LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (4 * d).toInt(); rightMargin = (12 * d).toInt() })
            if (readOnly) {
                edit.isFocusable = false
            } else {
                check.setOnClickListener { tick(item, !item.checked) }
                check.setOnTouchListener { _, e -> held(e) }
                edit.setOnEditorActionListener { _, a, ev ->
                    if (a == EditorInfo.IME_ACTION_NEXT || a == EditorInfo.IME_ACTION_DONE || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { split(item, edit.selectionStart); true } else false
                }
                edit.setOnKeyListener { _, code, ev ->
                    if (code == KeyEvent.KEYCODE_DEL && ev.action == KeyEvent.ACTION_DOWN && edit.selectionStart == 0 && edit.selectionEnd == 0) { joinUp(item); true }
                    else false
                }
                edit.onSelection = { a, b -> onSelection?.invoke(edit, a, b) }
                edit.addTextChangedListener(object : TextWatcher {
                    var at = 0
                    var n = 0
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { at = a; n = c }
                    override fun afterTextChanged(s: Editable?) {
                        if (setting || building) return
                        val t = s?.toString().orEmpty()
                        // Pasted lines become items of their own.
                        if (t.contains('\n')) { pasted(t); return }
                        item.text = t
                        onChange()
                        onTyped?.invoke(edit)
                        refreshTotal()
                        edges?.typing(this@ChecklistView, item, edit, t)
                        // "12.50 + 8 =" works itself out.
                        if (n == 1 && at == t.length - 1 && t.endsWith("=")) t.dropLast(1).let { Calc.answer(it) ?: Answers.inLine(it, loose = true) }?.let { ans ->
                            post { if (edit.text.toString() == t) { edit.text.append(" $ans"); edit.setSelection(edit.text.length); Buzz.buzz(edit, Buzz.Kind.SOFT) } }
                        }
                    }
                })
            }
            sync()
        }

        private fun pasted(t: String) {
            val parts = t.split('\n').map { it.trimEnd('\r') }
            item.text = parts.first()
            setText(item.text)
            var at = block.items.indexOf(item)
            var last = item
            for (p in parts.drop(1)) {
                if (p.isBlank()) continue
                last = Item(text = p, indent = item.indent)
                block.items.add(++at, last)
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
            val to = if (item.checked) 1f else 0f
            if (strike.value != to) {
                strikeRun?.cancel()
                if (isAttachedToWindow && Motion.on) {
                    strike.to(to)
                    strikeRun = Motion.run(this, strike, { inked() }, { strikeRun = null })
                } else { strike.snap(to); inked() }
            } else inked()
            setPadding((item.indent * 26 * d).toInt(), 0, 0, 0)
            check.number = if (block.numbered) block.numberOf(block.items.indexOf(item)) else null
        }

        private fun inked() {
            edit.setTextColor(Retro.blend(Retro.INK, Retro.DIM, strike.value.coerceIn(0f, 1f)))
            invalidate()
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (readOnly || dragging != null) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx0 = e.x; sy0 = e.y; swiping = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - sx0
                    val dy = e.y - sy0
                    if (sx0 > check.right && kotlin.math.abs(dx) > slop * 1.5f && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 2f) {
                        swiping = true
                        armed = 0
                        swipeRun?.cancel()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!swiping) return super.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - sx0
                    val limit = minOf(width * 0.28f, 110 * d)
                    // Past the point where it acts, it gives less, as if on a spring.
                    swipe = if (kotlin.math.abs(dx) < limit) dx else Math.copySign(limit + (kotlin.math.abs(dx) - limit) * 0.4f, dx)
                    val now = when { dx > limit -> 1; dx < -limit -> -1; else -> 0 }
                    if (now != armed) { armed = now; Buzz.buzz(this, if (now != 0) Buzz.Kind.TICK else Buzz.Kind.SOFT) }
                    invalidate()
                }
                MotionEvent.ACTION_UP -> letGo(armed)
                MotionEvent.ACTION_CANCEL -> letGo(0)
            }
            return true
        }

        private fun letGo(way: Int) {
            swiping = false
            parent?.requestDisallowInterceptTouchEvent(false)
            if (way == -1) {
                // Slides away, then goes (the pill can bring it back).
                val s = Motion.leave(swipe)
                s.to(-width.toFloat())
                swipeRun = Motion.run(this, s, { v -> swipe = v; invalidate() }, { swept = true; remove(item) })
                return
            }
            if (way == 1) tick(item, !item.checked)
            val s = Motion.settle(swipe)
            s.to(0f)
            swipeRun = Motion.run(this, s, { v -> swipe = v; invalidate() }, { swipeRun = null })
        }

        override fun dispatchDraw(c: Canvas) {
            if (item.id in picked) {
                // Picked: lit in mustard, edge to edge.
                swipePaint.color = Retro.withAlpha(Retro.MUSTARD, 0.2f)
                swipeRect.set(0f, 1 * d, width.toFloat(), height - 1 * d)
                c.drawRoundRect(swipeRect, 12 * d, 12 * d, swipePaint)
            }
            if (swipe != 0f) {
                // What letting go will do, showing under the item as it slides.
                val limit = minOf(width * 0.28f, 110 * d)
                val k = (kotlin.math.abs(swipe) / limit).coerceIn(0f, 1f)
                val right = swipe > 0
                // Past the point of no return, the wash fades with the item as it goes.
                val leaving = if (!right && -swipe > limit) (1f - (-swipe - limit) / (width - limit).coerceAtLeast(1f)).coerceIn(0f, 1f) else 1f
                swipePaint.color = Retro.withAlpha(if (right) Retro.TEAL else Retro.BRICK, (0.12f + 0.3f * k) * leaving)
                swipeRect.set(0f, 2 * d, width.toFloat(), height - 2 * d)
                c.drawRoundRect(swipeRect, 14 * d, 14 * d, swipePaint)
                swipeGlyph.color = Retro.withAlpha(Retro.INK, (0.35f + 0.6f * k) * leaving)
                swipeGlyph.strokeWidth = 1.8f * d
                val cy = 20 * d
                if (right) Glyphs.draw(c, if (item.checked) Glyphs.G.UNTICK else Glyphs.G.CHECK, 26 * d, cy, 20 * d, swipeGlyph)
                else Glyphs.draw(c, Glyphs.G.TRASH, width - 26 * d, cy, 20 * d, swipeGlyph)
                c.save()
                c.translate(swipe, 0f)
            }
            super.dispatchDraw(c)
            drawStrike(c)
            if (swipe != 0f) c.restore()
        }

        private fun drawStrike(c: Canvas) {
            val k = strike.value.coerceIn(0f, 1f)
            val l = edit.layout ?: return
            if (k <= 0.01f || edit.text.isEmpty()) return
            strikePaint.color = Retro.withAlpha(Retro.DIM, 0.9f)
            strikePaint.strokeWidth = 1.4f * d
            // Through every line of the words, one after the other.
            val total = (0 until l.lineCount).sumOf { l.getLineWidth(it).toDouble() }.toFloat()
            var left = total * k
            for (i in 0 until l.lineCount) {
                if (left <= 0f) break
                val w = minOf(l.getLineWidth(i), left)
                left -= w
                val x0 = edit.left + edit.paddingLeft + l.getLineLeft(i)
                val y = edit.top + edit.paddingTop + (l.getLineTop(i) + l.getLineBottom(i)) / 2f + 1 * d
                c.drawLine(x0, y, x0 + w, y, strikePaint)
            }
        }

        fun focus(at: Int) {
            edit.requestFocus()
            edit.setSelection(at.coerceIn(0, edit.text.length))
            host.showKeyboard(edit)
        }

        /** The circle under a finger: a tap ticks it; held still a beat, the item lifts and moves with the finger. */
        private fun held(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    heldDown = true; lifted = false
                    hx = e.rawX; hy = e.rawY
                    postDelayed(lift, Motion.HOLD_MS)
                }
                MotionEvent.ACTION_MOVE -> if (lifted) dragMove(e) else if (kotlin.math.hypot(e.rawX - hx, e.rawY - hy) > slop) {
                    // Moved before the beat was up: the page scrolls instead.
                    heldDown = false
                    removeCallbacks(lift)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(lift)
                    heldDown = false
                    if (lifted) { lifted = false; endDrag(); return true }
                }
            }
            // A lifted item keeps the touch; otherwise the circle goes on as a button (a tap ticks).
            return lifted
        }
    }
}
