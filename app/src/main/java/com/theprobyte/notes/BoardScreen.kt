package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.RectF
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Cards in columns, each dropped into the shorter one (as in Keep). Section words ("Pinned") run
 * across all columns. When cards move (one archived, a note edited to the top), they glide from
 * where they were to where they go on the house spring; new ones rise in.
 */
class Masonry(ctx: Context) : ViewGroup(ctx) {
    private val d = resources.displayMetrics.density
    var columns = 2
        set(v) { field = v; requestLayout() }
    private val gap = (10 * d).toInt()
    private val was = HashMap<View, IntArray>()
    private val runs = HashMap<View, Motion.Runner>()
    /** New cards rise in (off for the first fill, which has its own staggered entrance). */
    var animateNew = false
    /** Cards that land in place without moving (one a note is shrinking back into). */
    var still: (View) -> Boolean = { false }

    private fun full(v: View) = v !is NoteCard

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        val colW = (w - gap * (columns - 1)) / columns
        val h = IntArray(columns)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            if (full(c)) {
                c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                val top = h.max()
                for (k in h.indices) h[k] = top + c.measuredHeight
            } else {
                c.measure(MeasureSpec.makeMeasureSpec(colW, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                val k = h.indices.minBy { h[it] }
                h[k] += c.measuredHeight + gap
            }
        }
        setMeasuredDimension(w, h.maxOrNull() ?: 0)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val colW = (w - gap * (columns - 1)) / columns
        val h = IntArray(columns)
        val seen = HashSet<View>()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val x: Int
            val y: Int
            if (full(c)) {
                y = h.max(); x = 0
                c.layout(0, y, w, y + c.measuredHeight)
                for (k in h.indices) h[k] = y + c.measuredHeight
            } else {
                val k = h.indices.minBy { h[it] }
                x = k * (colW + gap); y = h[k]
                c.layout(x, y, x + colW, y + c.measuredHeight)
                h[k] += c.measuredHeight + gap
            }
            seen.add(c)
            val old = was[c]
            if (still(c)) { runs.remove(c)?.cancel(); c.translationX = 0f; c.translationY = 0f }
            else if (old != null && (old[0] != x || old[1] != y) && Motion.on) glide(c, old[0] - x, old[1] - y)
            else if (old == null && animateNew && Motion.on) rise(c)
            was[c] = intArrayOf(x, y)
        }
        was.keys.retainAll(seen)
    }

    private fun glide(c: View, dx: Int, dy: Int) {
        runs.remove(c)?.cancel()
        val fx = c.translationX + dx
        val fy = c.translationY + dy
        c.translationX = fx; c.translationY = fy
        val s = Motion.settle(0f)
        s.to(1f)
        runs[c] = Motion.run(c, s, { k -> c.translationX = fx * (1f - k); c.translationY = fy * (1f - k) }, { runs.remove(c) })
    }

    private fun rise(c: View) {
        c.alpha = 0f
        c.translationY = 18 * d
        val s = Motion.sheet(0f)
        s.to(1f)
        runs[c] = Motion.run(c, s, { k -> c.alpha = (k * 1.4f).coerceIn(0f, 1f); c.translationY = 18 * d * (1f - k) }, { runs.remove(c) })
    }

    /** Forgets where [v] was, so it lands in place without gliding (a card coming back from its note). */
    fun forget(v: View) { was.remove(v) }
}

/** The board: your notes as glass cards, places and labels to switch between, search, and a new note, all low on the screen. */
@SuppressLint("ViewConstructor")
class BoardScreen(host: MainActivity) : Screen(host), NoteCard.Events {
    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = false)
    private val title = Ui.title(context, "Notes", 40f)
    private val sub = Ui.text(context, "", 14f, Fonts.body, Retro.DIM)
    private val grid = Masonry(context)
    private val empty = Ui.text(context, "", 16f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }
    private val cards = HashMap<String, NoteCard>()
    private val bound = HashMap<String, Int>()
    private val headers = HashMap<String, TextView>()
    private var filter = Filter()
    private val selected = LinkedHashSet<String>()
    private var builtOnce = false

    // The dock: places (or, while searching, kinds), then gear, search and new.
    private val placesHolder = FrameLayout(context)
    private var placesSig = ""
    private var placesRow: HorizontalScrollView? = null
    private val kindsRow = kindPills()
    private val normalRow = Ui.hbox(context)
    private val searchField = Ui.input(context, "Search notes").apply {
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_FULLSCREEN
    }
    private val clearSearch = GlyphTap(context, Glyphs.G.CLOSE) { searchField.setText(""); host.hideKeyboard() }
    private val plus = RoundButton(context, Glyphs.G.PLUS, filled = true) { newNote("text") }
    private val emptyTrash = HoldPill(context, "Hold to empty the trash", Retro.BRICK, 900L, { host.note(it) }) { emptyTrash() }
        .apply { glyph = Glyphs.G.TRASH }
    private val selectRow = Ui.hbox(context)
    private val selectCount = Ui.text(context, "", 22f, Fonts.display).apply { isSingleLine = true; gravity = Gravity.CENTER }
    private var searchWell: View? = null
    // Covered by a note, the board waits (it would only be blurred); it catches up when it's back on top.
    private var stale = false
    private val listen: () -> Unit = { if (host.top() === this) refreshSoon() else stale = true }
    private var landingId: String? = null

    override val way: Way get() = Way.FADE

    init {
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
        val col = page.content
        col.setPadding((12 * d).toInt(), (30 * d).toInt(), (12 * d).toInt(), (16 * d).toInt())
        val head = Ui.vbox(context)
        head.setPadding((10 * d).toInt(), 0, (10 * d).toInt(), (18 * d).toInt())
        head.addView(title, Ui.lp())
        head.addView(sub, Ui.lp(top = (2 * d).toInt()))
        col.addView(head, Ui.lp())
        col.addView(grid, Ui.lp())
        col.addView(empty, Ui.lp(top = (90 * d).toInt()).apply { leftMargin = (30 * d).toInt(); rightMargin = (30 * d).toInt() })
        grid.columns = NotesApp.prefs(context).columns
        grid.still = { v -> v is NoteCard && v.note.id == landingId }

        // Dock.
        val dock = page.dock
        dock.addView(placesHolder, Ui.lp(bottom = (10 * d).toInt()))
        normalRow.addView(RoundButton(context, Glyphs.G.GEAR) { host.push(SettingsScreen(host)) }.apply { size = 52 })
        val well = Ui.pill(context, null, searchField, clearSearch)
        searchWell = well
        well.setPadding((16 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
        val lead = GlyphTap(context, Glyphs.G.SEARCH, Retro.DIM) { host.showKeyboard(searchField) }
        well.addView(lead, 0, LinearLayout.LayoutParams((30 * d).toInt(), (40 * d).toInt()))
        normalRow.addView(well, LinearLayout.LayoutParams(0, (52 * d).toInt(), 1f).apply { leftMargin = (8 * d).toInt(); rightMargin = (8 * d).toInt() })
        normalRow.addView(plus)
        normalRow.addView(emptyTrash, LinearLayout.LayoutParams(Ui.WRAP, (52 * d).toInt()))
        dock.addView(normalRow, Ui.lp())
        clearSearch.visibility = View.GONE
        emptyTrash.visibility = View.GONE
        // Hold + for a list, a photo or a voice note.
        plus.setOnLongClickListener { v ->
            Buzz.buzz(v, Buzz.Kind.LONG)
            MenuPop(context, v, listOf(
                MenuPop.Row("New list", Glyphs.G.CHECKLIST) { newNote("list") },
                MenuPop.Row("Photo note", Glyphs.G.IMAGE) { newNote("photo") },
                MenuPop.Row("Voice note", Glyphs.G.MIC) { newNote("voice") },
                MenuPop.Row("New note", Glyphs.G.TEXT) { newNote("text") },
            ), { host.note(it) }).open(this)
            true
        }

        // Selecting: what you can do to the chosen notes.
        selectRow.addView(RoundButton(context, Glyphs.G.CLOSE) { clearSelection() }.apply { size = 48 })
        // How many are chosen: a number, with the tools on the right.
        selectRow.addView(selectCount, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        dock.addView(selectRow, Ui.lp())
        selectRow.visibility = View.GONE

        searchField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clearSearch.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                filter = filter.copy(query = s?.toString().orEmpty())
                refresh()
            }
        })
        searchField.setOnFocusChangeListener { _, has -> showKinds(has || filter.searching) }
        searchField.setOnEditorActionListener { _, _, _ -> host.hideKeyboard(); true }

        Store.whenLoaded {
            filter = Filter.fromKey(NotesApp.prefs(context).boardFilter, Store.labels)
            refresh()
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Store.listen(listen) }
    override fun onDetachedFromWindow() { Store.unlisten(listen); super.onDetachedFromWindow() }

    override fun onShown() { if (Store.loaded && stale) { stale = false; refresh() } }

    private var pending = false
    private fun refreshSoon() {
        if (pending) return
        pending = true
        post { pending = false; refresh() }
    }

    // ---- Places (All, labels, Reminders, Archive, Trash) and kinds ----

    private fun places(): List<Pair<String, Filter>> {
        val out = ArrayList<Pair<String, Filter>>()
        out.add("All" to Filter())
        for (l in Store.labels) out.add(l to Filter(Filter.Place.LABEL, l))
        out.add("Reminders" to Filter(Filter.Place.REMINDERS))
        out.add("Archive" to Filter(Filter.Place.ARCHIVE))
        out.add("Trash" to Filter(Filter.Place.TRASH))
        return out
    }

    private fun buildPlaces() {
        val list = places()
        val sig = list.joinToString("|") { it.first } + "@" + filter.key()
        if (sig == placesSig && placesRow != null) return
        placesSig = sig
        val at = list.indexOfFirst { it.second.key() == filter.key() }.coerceAtLeast(0)
        val row = Ui.pills(context, list.map { it.first }, at) { i ->
            val f = list[i].second
            go(f)
        }
        val keepScroll = placesRow?.scrollX ?: 0
        placesRow = row
        placesHolder.removeAllViews()
        placesHolder.addView(row, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        row.post { row.scrollTo(keepScroll, 0); (row.getChildAt(0) as? ViewGroup)?.getChildAt(at)?.let { c -> if (c.right > row.width + row.scrollX || c.left < row.scrollX) row.smoothScrollTo((c.left - 40 * d).toInt(), 0) } }
        if (filter.searching || searchField.hasFocus()) showKinds(true)
    }

    private fun go(f: Filter) {
        clearSelection()
        filter = f.copy(query = filter.query, kinds = filter.kinds)
        NotesApp.prefs(context).boardFilter = filter.key()
        placesSig = ""
        page.scroll.smoothScrollTo(0, 0)
        refresh()
    }

    /** While searching, the pills narrow it down by kind (lists, photos, voice notes, reminders); any number at once. */
    private fun kindPills(): HorizontalScrollView {
        val hs = HorizontalScrollView(context)
        hs.isHorizontalScrollBarEnabled = false
        hs.overScrollMode = View.OVER_SCROLL_NEVER
        val row = Ui.hbox(context)
        val kinds = listOf("Lists" to Filter.Kind.LISTS, "Photos" to Filter.Kind.PHOTOS, "Voice" to Filter.Kind.VOICE, "Reminders" to Filter.Kind.REMINDERS)
        for ((name, k) in kinds) {
            val t = TextView(context)
            t.text = name
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            t.setPadding((14 * d).toInt(), (7 * d).toInt(), (14 * d).toInt(), (7 * d).toInt())
            Ui.paintPill(t, false)
            Ui.pressable(t)
            t.setOnClickListener {
                Buzz.buzz(it, Buzz.Kind.SOFT)
                val on = k !in filter.kinds
                filter = filter.copy(kinds = if (on) filter.kinds + k else filter.kinds - k)
                Ui.paintPill(t, on, Retro.TEAL)
                refresh()
            }
            row.addView(t, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { rightMargin = (8 * d).toInt() })
        }
        hs.addView(row)
        return hs
    }

    private fun showKinds(on: Boolean) {
        val want = if (on) kindsRow else placesRow ?: return
        if (want.parent === placesHolder) return
        placesHolder.removeAllViews()
        Ui.detach(want)
        placesHolder.addView(want, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        want.alpha = 0f
        want.animate().alpha(1f).setDuration(160).setStartDelay(0).start()
    }

    // ---- Filling the board ----

    fun refresh() {
        if (!Store.loaded) return
        if (filter.place == Filter.Place.LABEL && filter.label !in Store.labels) filter = Filter(query = filter.query, kinds = filter.kinds)
        buildPlaces()
        grid.columns = NotesApp.prefs(context).columns
        val list = Search.board(Store.all(), filter)
        selected.retainAll(list.map { it.id }.toSet())
        val views = ArrayList<View>()
        val sectioned = !filter.searching && (filter.place == Filter.Place.ALL || filter.place == Filter.Place.LABEL)
        val pinned = if (sectioned) list.filter { it.pinned } else emptyList()
        if (pinned.isNotEmpty()) {
            views.add(header("Pinned"))
            for (n in pinned) views.add(card(n))
            if (list.size > pinned.size) views.add(header("Others"))
            for (n in list) if (!n.pinned) views.add(card(n))
        } else for (n in list) views.add(card(n))
        // Put the children in this order, reusing the views that stay.
        val keep = views.toHashSet()
        for (i in grid.childCount - 1 downTo 0) if (grid.getChildAt(i) !in keep) grid.removeViewAt(i)
        for ((i, v) in views.withIndex()) {
            if (grid.getChildAt(i) === v) continue
            Ui.detach(v)
            grid.addView(v, i)
        }
        cards.keys.retainAll(list.map { it.id }.toSet())
        bound.keys.retainAll(cards.keys)
        // Headings and counts.
        title.text = when {
            filter.query.isNotBlank() || filter.kinds.isNotEmpty() -> "Search"
            filter.place == Filter.Place.LABEL -> filter.label
            filter.place == Filter.Place.REMINDERS -> "Reminders"
            filter.place == Filter.Place.ARCHIVE -> "Archive"
            filter.place == Filter.Place.TRASH -> "Trash"
            else -> "Notes"
        }
        val count = list.size
        sub.text = when {
            filter.searching -> "$count found"
            filter.place == Filter.Place.TRASH -> if (count == 0) "Empty" else "$count ${plural(count)} · each is deleted 7 days after it came here"
            pinned.isNotEmpty() -> "$count ${plural(count)} · ${pinned.size} pinned"
            else -> "$count ${plural(count)}"
        }
        empty.visibility = if (count == 0) View.VISIBLE else View.GONE
        empty.text = when {
            filter.searching -> "Nothing matches that"
            filter.place == Filter.Place.TRASH -> "Nothing in the trash"
            filter.place == Filter.Place.ARCHIVE -> "Nothing archived. Slide a card sideways to archive it"
            filter.place == Filter.Place.REMINDERS -> "No reminders. Open a note and tap the bell"
            filter.place == Filter.Place.LABEL -> "Nothing labelled ${filter.label} yet"
            else -> "No notes yet. Tap + to write one, or hold it for a list, a photo or a voice note"
        }
        val trash = filter.place == Filter.Place.TRASH
        plus.visibility = if (trash) View.GONE else View.VISIBLE
        emptyTrash.visibility = if (trash && count > 0) View.VISIBLE else View.GONE
        // In the trash, Empty takes the search field's place (there's little to search there).
        searchWell?.visibility = if (emptyTrash.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        emptyTrash.layoutParams = (emptyTrash.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; leftMargin = (8 * d).toInt() }
        syncSelection()
        if (!builtOnce) {
            builtOnce = true
            val first = (0 until grid.childCount).map { grid.getChildAt(it) }.take(12)
            if (Motion.on) Motion.enter(first, step = 26L)
            post { grid.animateNew = true }
        }
    }

    private fun plural(n: Int) = if (n == 1) "note" else "notes"

    private fun header(s: String): TextView = headers.getOrPut(s) {
        Ui.text(context, s, 13f, Fonts.bodyMedium, Retro.DIM).apply { setPadding((10 * d).toInt(), (4 * d).toInt(), 0, (10 * d).toInt()) }
    }

    private fun card(n: Note): NoteCard {
        val c = cards.getOrPut(n.id) { NoteCard(context, n, this) }
        val lines = if (grid.columns == 1) 6 else 9
        if (c.note !== n || bound[n.id] != n.rev || c.maxBodyLines != lines) {
            c.maxBodyLines = lines
            c.bind(n)
            bound[n.id] = n.rev
        }
        c.chosen = n.id in selected
        return c
    }

    // ---- Cards ----

    override val selecting: Boolean get() = selected.isNotEmpty()

    override fun tap(c: NoteCard) {
        if (selecting) { toggle(c); return }
        open(c.note)
    }

    override fun hold(c: NoteCard) {
        Buzz.buzz(c, Buzz.Kind.LONG)
        host.hideKeyboard()
        toggle(c)
    }

    private fun toggle(c: NoteCard) {
        if (!selected.add(c.note.id)) selected.remove(c.note.id)
        c.chosen = c.note.id in selected
        Motion.squeeze(c, 1f, from = 0.95f)
        syncSelection()
    }

    override fun swiped(c: NoteCard) {
        val n = c.note
        val f = filter.place
        when {
            n.inTrash -> { n.trashed = 0; Store.put(context, n, touch = false); host.undo.show("Restored") { n.trashed = System.currentTimeMillis(); Store.put(context, n, touch = false) } }
            n.archived -> { n.archived = false; Store.put(context, n, touch = false); host.undo.show("Back from the archive") { n.archived = true; Store.put(context, n, touch = false) } }
            else -> {
                n.archived = true
                Store.put(context, n, touch = false)
                host.undo.show("Archived") { n.archived = false; Store.put(context, n, touch = false) }
            }
        }
        // It went off the edge; once it's out of the board it comes back in the right place (or stays gone).
        c.translationX = 0f
        c.alpha = 1f
        grid.forget(c)
        if (f == Filter.Place.REMINDERS || f == Filter.Place.LABEL || f == Filter.Place.ALL) refresh()
    }

    private fun syncSelection() {
        val on = selected.isNotEmpty()
        if (on) {
            selectCount.text = "${selected.size}"
            title.text = if (selected.size == 1) "1 selected" else "${selected.size} selected"
            // The tools for what's chosen, made fresh each time (they depend on where you are).
            while (selectRow.childCount > 2) selectRow.removeViewAt(2)
            val chosen = selected.mapNotNull { Store.get(it) }
            fun add(v: View) { selectRow.addView(v, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (6 * d).toInt() }) }
            if (filter.place == Filter.Place.TRASH) {
                add(Ui.button(context, "Restore", filled = true, glyph = Glyphs.G.RESTORE) { restoreSelected() })
                add(HoldRound(context, Glyphs.G.TRASH, Retro.BRICK, 800L, { host.note("Hold to delete these for good") }) { deleteSelected() }.apply { size = 48 })
            } else {
                val allPinned = chosen.all { it.pinned }
                add(RoundButton(context, if (allPinned) Glyphs.G.PIN_FILLED else Glyphs.G.PIN) { pinSelected(!allPinned) }.apply { size = 48 })
                add(RoundButton(context, Glyphs.G.PALETTE) { colourSelected() }.apply { size = 48 })
                add(RoundButton(context, Glyphs.G.LABEL) { labelSelected() }.apply { size = 48 })
                val allArchived = chosen.all { it.archived }
                add(RoundButton(context, if (allArchived) Glyphs.G.UNARCHIVE else Glyphs.G.ARCHIVE) { archiveSelected(!allArchived) }.apply { size = 48 })
                add(HoldRound(context, Glyphs.G.TRASH, Retro.BRICK, 600L, { host.note("Hold to move to the trash") }) { trashSelected() }.apply { size = 48 })
            }
        }
        if (on == (selectRow.visibility == View.VISIBLE)) return
        selectRow.visibility = if (on) View.VISIBLE else View.GONE
        normalRow.visibility = if (on) View.GONE else View.VISIBLE
        placesHolder.visibility = if (on) View.INVISIBLE else View.VISIBLE
        val showing = if (on) selectRow else normalRow
        showing.alpha = 0f
        showing.translationY = 10 * d
        showing.animate().alpha(1f).translationY(0f).setDuration(180).setStartDelay(0).start()
    }

    private fun clearSelection() {
        if (selected.isEmpty()) return
        selected.clear()
        for (c in cards.values) c.chosen = false
        // The heading goes back from "2 selected" to the place's name.
        refresh()
    }

    private fun chosen() = selected.mapNotNull { Store.get(it) }

    private fun pinSelected(on: Boolean) {
        val list = chosen()
        val before = list.map { it.pinned }
        for (n in list) { n.pinned = on; if (on) n.archived = false; Store.put(context, n, touch = false) }
        clearSelection()
        host.undo.show(if (on) "Pinned" else "Unpinned") { list.forEachIndexed { i, n -> n.pinned = before[i]; Store.put(context, n, touch = false) } }
    }

    private fun archiveSelected(on: Boolean) {
        val list = chosen()
        for (n in list) { n.archived = on; if (on) n.pinned = false; Store.put(context, n, touch = false) }
        clearSelection()
        host.undo.show(if (on) "Archived ${list.size}" else "Back from the archive") { for (n in list) { n.archived = !on; Store.put(context, n, touch = false) } }
    }

    private fun trashSelected() {
        val list = chosen()
        val now = System.currentTimeMillis()
        for (n in list) { n.trashed = now; Reminders.cancel(context, n); Store.put(context, n, touch = false) }
        clearSelection()
        host.undo.show("Moved ${list.size} to the trash") { for (n in list) { n.trashed = 0; Store.put(context, n, touch = false); Reminders.schedule(context, n) } }
    }

    private fun restoreSelected() {
        val list = chosen()
        for (n in list) { n.trashed = 0; Store.put(context, n, touch = false); Reminders.schedule(context, n) }
        clearSelection()
        host.undo.show("Restored ${list.size}") { for (n in list) { n.trashed = System.currentTimeMillis(); Store.put(context, n, touch = false) } }
    }

    private fun deleteSelected() {
        val list = chosen()
        clearSelection()
        for (n in list) Store.deleteForever(context, n)
        host.note("Deleted for good")
    }

    private fun emptyTrash() {
        val list = Store.all().filter { it.inTrash }
        for (n in list) Store.deleteForever(context, n)
        host.note("The trash is empty")
    }

    private fun colourSelected() {
        val list = chosen()
        Sheets.colour(host, this, list.firstOrNull()?.color ?: 0) { c ->
            val before = list.map { it.color }
            for (n in list) { n.color = c; Store.put(context, n, touch = false) }
            host.undo.show("Colour changed") { list.forEachIndexed { i, n -> n.color = before[i]; Store.put(context, n, touch = false) } }
        }
    }

    private fun labelSelected() {
        val list = chosen()
        Sheets.labels(host, this, list) { for (n in list) Store.put(context, n, touch = false) }
    }

    // ---- Opening notes ----

    /** Where [v] is, in this screen's own coordinates. */
    private fun rectOf(v: View): RectF {
        val a = IntArray(2)
        val b = IntArray(2)
        v.getLocationInWindow(a)
        getLocationInWindow(b)
        return RectF((a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat(), (a[0] - b[0] + v.width).toFloat(), (a[1] - b[1] + v.height).toFloat())
    }

    /** Opens [n]: it grows out of its card if the card is on screen; otherwise it rises. */
    fun open(n: Note) {
        host.hideKeyboard()
        val c = cards[n.id]
        val r = c?.takeIf { it.isAttachedToWindow && it.isShown }?.let { rectOf(it) }
        val onScreen = r != null && r.bottom > 0 && r.top < height
        host.push(NoteScreen(host, n, from = if (onScreen) r else null, card = if (onScreen) c else null))
    }

    /** A new note grows out of the + button (a list, a photo or a voice note start that way). */
    fun newNote(kind: String) {
        clearSelection()
        val n = Note()
        if (kind == "list") n.toggleList()
        if (filter.place == Filter.Place.LABEL) filter.label?.let { n.labels.add(it) }
        if (filter.place == Filter.Place.ARCHIVE) n.archived = false
        val r = if (plus.isShown) rectOf(plus) else null
        host.push(NoteScreen(host, n, from = r, start = kind, isNew = true))
    }

    /** Where a note's card is now (the note page shrinks back into it), or null if it isn't on the board. */
    fun cardRect(id: String): Pair<RectF, NoteCard>? {
        val c = cards[id] ?: return null
        if (!c.isAttachedToWindow || c.parent == null) return null
        val r = rectOf(c)
        // Only if it's on screen; a note archived from its page has no card to go back to.
        if (r.bottom < 0 || r.top > height) return null
        return r to c
    }

    /** A note is closing: the board catches up now, its card landing in place without gliding, for the note to shrink into. */
    fun landing(id: String) {
        landingId = id
        cards[id]?.let { grid.forget(it) }
        stale = false
        refresh()
        post { landingId = null }
    }

    /** Scrolls so [id]'s card is in view (after a note is edited and moves to the top). */
    fun reveal(id: String) {
        val c = cards[id] ?: return
        val top = c.top + grid.top
        if (top < page.scroll.scrollY || top > page.scroll.scrollY + page.scroll.height - 200 * d) page.scroll.scrollTo(0, (top - 80 * d).toInt().coerceAtLeast(0))
    }

    override fun onBack(): Boolean {
        if (selected.isNotEmpty()) { clearSelection(); return true }
        if (filter.query.isNotEmpty() || filter.kinds.isNotEmpty() || searchField.hasFocus()) {
            searchField.setText("")
            filter = filter.copy(query = "", kinds = emptySet())
            host.hideKeyboard()
            showKinds(false)
            placesSig = ""
            refresh()
            return true
        }
        if (filter.place != Filter.Place.ALL) { go(Filter()); return true }
        return false
    }

    // For screenshots (debug builds only).
    fun demoPlus() { plus.performLongClick() }
    fun demoSelect(count: Int) { for (c in cards.values.take(count)) toggle(c) }
    fun demoSearch(q: String) { searchField.setText(q); searchField.setSelection(q.length) }
    fun demoPlace(key: String) { go(Filter.fromKey(key, Store.labels)) }
    fun firstCard(): NoteCard? = (0 until grid.childCount).map { grid.getChildAt(it) }.firstOrNull { it is NoteCard } as? NoteCard
}
