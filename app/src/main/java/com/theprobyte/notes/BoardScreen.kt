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
    /** Room between cards (less between the compact list's lines). */
    var gap = (10 * d).toInt()
        set(v) { if (v != field) { field = v; requestLayout() } }
    private val was = HashMap<View, IntArray>()
    private val runs = HashMap<View, Motion.Runner>()
    /** New cards rise in (off for the first fill, which has its own staggered entrance). */
    var animateNew = false
    /** Cards that land in place without moving (one a note is shrinking back into). */
    var still: (View) -> Boolean = { false }

    /**
     * While a card is being moved: the order to lay the cards out in (the card in its new place), kept
     * apart from the children's own order so the card under the finger is never taken out and put back.
     */
    var sequence: List<View>? = null
    /** The card being moved: it stays under the finger while the others make room. */
    var dragging: View? = null
        set(v) { field = v; if (v != null) runs.remove(v)?.cancel() }

    private fun full(v: View) = v !is NoteCard

    private fun order(): List<View> = sequence ?: List(childCount) { getChildAt(it) }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        val colW = (w - gap * (columns - 1)) / columns
        val h = IntArray(columns)
        for (c in order()) {
            if (c.visibility == GONE || c.parent !== this) continue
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
        for (c in order()) {
            if (c.visibility == GONE || c.parent !== this) continue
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
            if (c === dragging) {
                // Laid out somewhere new, it stays where it's drawn (under the finger).
                if (old != null) { c.translationX += old[0] - x; c.translationY += old[1] - y }
            }
            else if (quiet) { runs.remove(c)?.cancel(); c.translationX = 0f; c.translationY = 0f; c.alpha = 1f }
            else if (still(c)) { runs.remove(c)?.cancel(); c.translationX = 0f; c.translationY = 0f }
            else if (old != null && (old[0] != x || old[1] != y) && Motion.on) glide(c, old[0] - x, old[1] - y)
            else if (old == null && animateNew && Motion.on) rise(c)
            was[c] = intArrayOf(x, y)
        }
        was.keys.retainAll(seen)
        quiet = false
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
    /** The next layout puts every card straight in its place, none gliding or rising (the board changed its look). */
    fun landAll() { quiet = true; requestLayout() }
    private var quiet = false
}

/** The board: your notes as glass cards, places and labels to switch between, search, and a new note, all low on the screen. */
@SuppressLint("ViewConstructor")
class BoardScreen(host: MainActivity) : Screen(host), NoteCard.Events {
    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = false)
    /** The light behind the board: pools in the notes' own colours, or in Reminders the day's arc. */
    private val scene = BoardScene(context, this)
    private val lit = FloatArray(NoteColor.ALL.size)
    // Once scrolling settles (never per scroll frame), the light follows the cards now on the screen.
    private val relight = Runnable { light() }
    private val title = Ui.title(context, "Notes", 40f)
    private val sub = Ui.text(context, "", 14f, Fonts.body, Retro.DIM).apply { fontFeatureSettings = "tnum" }
    /** The title and count; low on the screen normally, small at the top while searching (the results need the room). */
    private val head = Ui.vbox(context)
    private val grid = Masonry(context)
    private val empty = Ui.text(context, "", 16f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }
    private val emptyMark = EmptyMark(context).apply { visibility = View.GONE }
    /** While searching: a sum, a conversion, a timer, a date or the time somewhere else, worked out above what's found. */
    private val answerCard = AnswerCard(context) { useAnswer(it) }.apply { visibility = View.GONE }
    private val cards = HashMap<String, NoteCard>()
    /** What each card was last drawn from: its note's version, and the labels' colours'. */
    private val bound = HashMap<String, Long>()
    private val headers = HashMap<String, TextView>()
    /** The Links place's lines, by note and address. */
    private val linkLines = HashMap<String, LinkLine>()
    private var filter = Filter()
    private val selected = LinkedHashSet<String>()
    private var builtOnce = false

    // The dock: where you are on the left (tap or hold for places and Settings), a big + in
    // the middle and a small search circle on the right, which opens into the search field. The kind
    // pills float above it only while searching.
    private val placesHolder = FrameLayout(context)
    private var placesSig = ""
    private var placesMenu: MenuPop? = null
    private val prefs = NotesApp.prefs(context)
    /** How the board is ordered (one of [Sort]'s). */
    private var sort = prefs.boardSort
    /** The board as single lines rather than cards. */
    private var compact = prefs.compact
    // The kind pills and colour dots (declared before they're made).
    private val kindViews = HashMap<Filter.Kind, TextView>()
    private val colourDots = ArrayList<ColourDot>()
    private val kindsRow = kindPills()
    private val normalRow = FrameLayout(context)
    private val searchField = Ui.input(context, "Search notes").apply {
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_FULLSCREEN
    }
    private val closeSearch = GlyphTap(context, Glyphs.G.CLOSE) { closeSearch() }
    // The menu: tap for the places, how cards look, Sort and Settings, or hold it and slide to one.
    private val placeButton = RoundButton(context, Glyphs.G.MENU) { openPlaces() }.apply { size = 56 }
    // In Reminders, the + makes a reminder.
    private val plus = RoundButton(context, Glyphs.G.PLUS, filled = true) { if (filter.place == Filter.Place.REMINDERS) newReminder() else newNote("text") }.apply { size = 66 }
    private val searchButton = RoundButton(context, Glyphs.G.SEARCH) { openSearch() }.apply { size = 56 }
    // The three side by side in the middle of the dock, the same room between each.
    private val cluster = Ui.hbox(context)
    private val searchWell: LinearLayout = Ui.pill(context, null, searchField, closeSearch)
    private val emptyTrash = HoldPill(context, "Hold to empty", Retro.BRICK, 900L, { host.note(it) }) { emptyTrash() }
        .apply { glyph = Glyphs.G.TRASH }
    private val selectRow = Ui.hbox(context)
    // How open search is: 0 is the small circle, 1 the whole field.
    private val searchK = Motion.sheet(0f)
    private var searchRun: Motion.Runner? = null
    private var searchOpen = false
    private val revealRect = android.graphics.Rect()
    // The dock swapping between its usual buttons and the tools for what's selected.
    private val dockRows = FrameLayout(context)
    private var selectShown = false
    // Covered by a note, the board waits (it would only be blurred); it catches up when it's back on top.
    private var stale = false
    private val listen: () -> Unit = { if (host.top() === this) refreshSoon() else stale = true }
    private var landingId: String? = null
    private val searchLater = Runnable { refresh() }
    private var wasSearching = false
    /** Cards fading out of the board (drawn over it where they were, no longer in it). */
    private val fading = HashMap<View, Motion.Runner>()

    override val way: Way get() = Way.FADE

    init {
        addView(scene, LayoutParams(Ui.MATCH, Ui.MATCH))
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
        scene.start()
        page.scroll.onScrolled { removeCallbacks(relight); postDelayed(relight, 240L) }
        val col = page.content
        col.setPadding((14 * d).toInt(), (30 * d).toInt(), (14 * d).toInt(), (16 * d).toInt())
        // The title sits low, so the first notes start where a thumb reaches (it scrolls away with them).
        head.gravity = Gravity.BOTTOM
        headFor(false)
        head.addView(title, Ui.lp())
        head.addView(sub, Ui.lp(top = (2 * d).toInt()))
        col.addView(head, Ui.lp())
        col.addView(answerCard, Ui.lp(bottom = (12 * d).toInt()).apply { leftMargin = (4 * d).toInt(); rightMargin = (4 * d).toInt() })
        col.addView(grid, Ui.lp())
        col.addView(emptyMark, Ui.lp(top = (70 * d).toInt()))
        emptyMark.setOnClickListener {
            if (emptyMark.asks) { Buzz.buzz(it, Buzz.Kind.TICK); if (filter.place == Filter.Place.REMINDERS) newReminder() else newNote("text") }
        }
        col.addView(empty, Ui.lp(top = (14 * d).toInt()).apply { leftMargin = (30 * d).toInt(); rightMargin = (30 * d).toInt() })
        grid.columns = columns()
        // A card being moved can be carried past the board's edges.
        grid.clipChildren = false
        col.clipChildren = false
        col.clipToPadding = false
        grid.still = { v -> v is NoteCard && v.note.id == landingId }

        // Dock.
        val dock = page.dock
        dock.addView(placesHolder, Ui.lp(bottom = (10 * d).toInt()))
        val mid = Gravity.CENTER_VERTICAL
        cluster.gravity = Gravity.CENTER_VERTICAL
        val gap = (18 * d).toInt()
        cluster.addView(placeButton, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        cluster.addView(plus, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = gap; rightMargin = gap })
        // In the trash, holding to empty it takes the +'s place between the two circles.
        cluster.addView(emptyTrash, LinearLayout.LayoutParams(Ui.WRAP, (52 * d).toInt()).apply { leftMargin = gap; rightMargin = gap })
        cluster.addView(searchButton, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        normalRow.addView(cluster, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
        // The field grows out of the search circle (see searchFrame), over the place button and +.
        searchWell.setPadding((16 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
        searchWell.addView(GlyphTap(context, Glyphs.G.SEARCH, Retro.DIM) { host.showKeyboard(searchField) }, 0,
            LinearLayout.LayoutParams((30 * d).toInt(), (40 * d).toInt()))
        searchWell.clipToOutline = true
        searchWell.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) {
                o.setRoundRect(revealRect, revealRect.height() / 2f)
            }
        }
        normalRow.addView(searchWell, FrameLayout.LayoutParams(Ui.MATCH, (54 * d).toInt(), mid))
        searchWell.visibility = View.INVISIBLE
        normalRow.minimumHeight = (66 * d).toInt()
        // The usual row and the selecting one sit in one frame and fade through each other.
        dockRows.addView(normalRow, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.CENTER_VERTICAL))
        dockRows.minimumHeight = (66 * d).toInt()
        dock.addView(dockRows, Ui.lp())
        emptyTrash.visibility = View.GONE
        // Hold any of the three and its menu opens: slide onto a choice and let go, or lift and tap.
        // The +: what to make. The place button: the same places as a tap. Search: the 5 notes opened last.
        Hold.attach(plus) { _, _ -> newMenu() }
        Hold.attach(placeButton) { _, _ -> Buzz.buzz(placeButton, Buzz.Kind.LONG); openPlaces() }
        Hold.attach(searchButton) { _, _ -> recentMenu() }
        placesHolder.visibility = View.GONE

        // Selecting: what you can do to the chosen notes.
        // As in a note's dock: done on the left, the usual tools in one glass capsule, and the rest in a menu on the right.
        // (The title says how many are chosen.)
        selectRow.gravity = Gravity.CENTER_VERTICAL
        selectRow.addView(RoundButton(context, Glyphs.G.CLOSE) { clearSelection() }.apply { size = 48; contentDescription = "Done selecting" })
        dockRows.addView(selectRow, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.CENTER_VERTICAL))
        selectRow.visibility = View.GONE
        searchWell.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> searchFrame() }

        searchField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                filter = filter.copy(query = s?.toString().orEmpty())
                // Typing quickly, the board waits for a pause (80 ms) before it looks again.
                removeCallbacks(searchLater)
                postDelayed(searchLater, 80)
            }
        })
        searchField.setOnFocusChangeListener { _, has -> if (has && !searchOpen) openSearch(); showKinds(has || filter.searching) }
        searchField.setOnEditorActionListener { _, _, _ -> host.hideKeyboard(); true }

        Store.whenLoaded {
            filter = Filter.fromKey(NotesApp.prefs(context).boardFilter, Store.labels)
            refresh()
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Store.listen(listen) }
    override fun onDetachedFromWindow() { Store.unlisten(listen); super.onDetachedFromWindow() }

    /**
     * What lights the board: the colours of the cards on the screen or near it, pinned ones counting for
     * more. Only a card's colour, which the board shows for a locked note too; nothing else of any note.
     */
    private fun light() {
        // Under a note: left as it is (the board is told again when it's back on top).
        if (host.top() !== this) return
        java.util.Arrays.fill(lit, 0f)
        if (demoPlain) { scene.light(lit); return }
        val sv = page.scroll
        val top = sv.scrollY - page.content.top - grid.top
        val near = sv.height * 0.35f
        for (i in 0 until grid.childCount) {
            val c = grid.getChildAt(i) as? NoteCard ?: continue
            val col = c.note.color
            if (col <= 0 || col >= lit.size) continue
            if (c.bottom < top - near || c.top > top + sv.height + near) continue
            val seen = c.bottom > top && c.top < top + sv.height
            lit[col] += (if (seen) 1f else 0.4f) * (if (c.note.pinned) 1.5f else 1f)
        }
        scene.light(lit)
    }

    override fun onShown() {
        scene.go()
        removeCallbacks(relight); postDelayed(relight, 240L)
        // Settings › Look may have changed how cards are laid out.
        if (compact != prefs.compact || (!compact && grid.columns != prefs.columns)) { compact = prefs.compact; stale = false; grid.landAll(); refresh(); return }
        if (Store.loaded && stale) { stale = false; refresh() }
    }

    private var pending = false
    private fun refreshSoon() {
        if (pending) return
        pending = true
        post { pending = false; refresh() }
    }

    // ---- Places (All, notes by what's in them, labels, Reminders, Archive, Trash) and kinds ----

    private fun places(): List<Pair<String, Filter>> {
        val out = ArrayList<Pair<String, Filter>>()
        out.add("All" to Filter())
        out.add("Reminders" to Filter(Filter.Place.REMINDERS))
        for (p in Filter.SMART) out.add(nameOf(Filter(p)) to Filter(p))
        for (l in Store.labels) out.add(l to Filter(Filter.Place.LABEL, l))
        out.add("Archive" to Filter(Filter.Place.ARCHIVE))
        out.add("Trash" to Filter(Filter.Place.TRASH))
        return out
    }

    private fun nameOf(f: Filter) = when (f.place) {
        Filter.Place.ALL -> "All notes"
        Filter.Place.LABEL -> f.label ?: "Label"
        Filter.Place.REMINDERS -> "Reminders"
        Filter.Place.ARCHIVE -> "Archive"
        Filter.Place.TRASH -> "Trash"
        Filter.Place.PHOTOS -> "Photos"
        Filter.Place.DRAWINGS -> "Drawings"
        Filter.Place.VOICE -> "Voice notes"
        Filter.Place.LISTS -> "Lists"
        Filter.Place.LINKS -> "Links"
    }

    private fun glyphOf(f: Filter) = when (f.place) {
        Filter.Place.ALL -> Glyphs.G.NOTE
        Filter.Place.LABEL -> Glyphs.G.LABEL
        Filter.Place.REMINDERS -> Glyphs.G.BELL
        Filter.Place.ARCHIVE -> Glyphs.G.ARCHIVE
        Filter.Place.TRASH -> Glyphs.G.TRASH
        Filter.Place.PHOTOS -> Glyphs.G.IMAGE
        Filter.Place.DRAWINGS -> Glyphs.G.BRUSH
        Filter.Place.VOICE -> Glyphs.G.MIC
        Filter.Place.LISTS -> Glyphs.G.CHECKLIST
        Filter.Place.LINKS -> Glyphs.G.GLOBE
    }

    private fun colourOf(f: Filter) = when (f.place) {
        Filter.Place.ALL -> Retro.MUSTARD
        Filter.Place.LABEL -> f.label?.let { Store.labelTint(it) }?.takeIf { it != 0 } ?: Retro.TEAL
        Filter.Place.REMINDERS -> Retro.ORANGE
        Filter.Place.ARCHIVE -> Retro.AVOCADO
        Filter.Place.TRASH -> Retro.BRICK
        // As the + makes them: a photo orange, a drawing mauve, a voice note green, a list teal.
        Filter.Place.PHOTOS -> Retro.ORANGE
        Filter.Place.DRAWINGS -> NoteColor.ALL[7]
        Filter.Place.VOICE -> Retro.AVOCADO
        Filter.Place.LISTS -> Retro.TEAL
        Filter.Place.LINKS -> NoteColor.ALL[5]
    }

    /** The place button says where you are; changing place, the old name lifts away as the new one rises. */
    private fun buildPlaces() {
        val sig = filter.key()
        if (sig == placesSig) return
        placesSig = sig
        // The menu's three lines, lit in the place's colour away from all notes (the title says where you are).
        placeButton.glyph = Glyphs.G.MENU
        placeButton.tint = if (filter.place == Filter.Place.ALL) null else colourOf(filter).takeIf { it != 0 && it != Retro.INK }
        placeButton.contentDescription = "Menu: " + nameOf(filter)
        placeButton.invalidate()
    }

    /**
     * Every place, with how many notes are in each (photos, drawings, voice notes and lists only once
     * there are some); Sort and Settings at the foot.
     */
    private fun openPlaces(): MenuPop? {
        if (placesMenu != null) return null
        host.hideKeyboard()
        val all = Store.all()
        // Three groups: everything and what's in notes; your labels; the archive and trash.
        var lastGroup = 0
        val rows = places().mapNotNull { (name, f) ->
            // Links counts the addresses, not the notes they're in.
            val n = if (f.place == Filter.Place.LINKS) all.filter { Search.shows(it, f) }.sumOf { Search.links(it).size } else all.count { Search.shows(it, f) }
            if (f.smart && n == 0 && f.key() != filter.key()) return@mapNotNull null
            val group = when (f.place) { Filter.Place.LABEL -> 1; Filter.Place.ARCHIVE, Filter.Place.TRASH -> 2; else -> 0 }
            val gap = group != lastGroup
            lastGroup = group
            MenuPop.Row(if (f.place == Filter.Place.ALL) "All notes" else name, glyphOf(f), colourOf(f),
                detail = if (n == 0) null else "$n", on = f.key() == filter.key(), gap = gap) { go(f) }
        }
        // Old notes nothing holds on to, to go through one at a time.
        val pile = Pile.of(all, prefs.pileKept).size
        val rowsAll = if (pile == 0) rows else rows + MenuPop.Row("Sort the pile", Glyphs.G.PILE, Retro.AVOCADO, detail = "$pile") { host.push(PileScreen(host)) }
        // Two places to a line, and Sort, Cards and Settings as round buttons across the top: half as tall as a list.
        val tiles = listOf(
            MenuPop.Row("Sort", Glyphs.G.SORT, Retro.MUSTARD) { post { openSort() } },
            MenuPop.Row("Cards", if (compact) Glyphs.G.TEXT else if (prefs.columns == 1) Glyphs.G.ROWS else Glyphs.G.GRID, Retro.TEAL) { post { openLook() } },
            MenuPop.Row("Settings", Glyphs.G.GEAR, Retro.ORANGE) { host.push(SettingsScreen(host)) },
        )
        return pop(rowsAll, tiles = tiles, grid = true)
    }

    /** A small menu over the board from a dock button (the place button unless said); the board softens behind it. */
    private fun pop(rows: List<MenuPop.Row>, anchor: View = placeButton, tiles: List<MenuPop.Row> = emptyList(), grid: Boolean = false): MenuPop {
        placesMenu?.close()
        host.hideKeyboard()
        lateinit var m: MenuPop
        m = MenuPop(context, anchor, rows, { host.note(it) }, {
            if (placesMenu === m) { placesMenu = null; Motion.blurBehind(page, false) }
        }, tiles, grid = grid)
        placesMenu = m
        // The board softens behind the list, so the places read clearly over it.
        Motion.blurBehind(page, true)
        m.open(this)
        return m
    }

    /** The places list's Sort: how the board is ordered, the one it's in now lit. */
    private fun openSort() {
        if (placesMenu != null) return
        val glyphs = listOf(Glyphs.G.EDIT, Glyphs.G.CLOCK, Glyphs.G.TEXT, Glyphs.G.GRIP)
        pop(Sort.NAMES.mapIndexed { i, name ->
            MenuPop.Row(name, glyphs[i], Retro.MUSTARD, on = i == sort) { setSort(i) }
        })
    }

    private fun columns() = if (compact) 1 else prefs.columns

    private fun lookName() = when {
        compact -> "Lines"
        prefs.cardPreview == Preview.SHORT -> "Short"
        prefs.cardPreview == Preview.TITLE -> "Titles"
        else -> if (prefs.columns == 1) "1 across" else "2 across"
    }

    /**
     * How cards look: 2 across, 1 across or single lines (tiles across the top); how much each shows
     * (all it has room for, a few lines, or only its title); and short titles from the words of notes without one.
     */
    private fun openLook() {
        val layouts = listOf(Triple("2 across", Glyphs.G.GRID, 2), Triple("1 across", Glyphs.G.ROWS, 1), Triple("Lines", Glyphs.G.TEXT, 0))
        val now = if (compact) 0 else prefs.columns
        val tiles = layouts.map { (name, g, k) ->
            MenuPop.Row(name, g, if (k == now) Retro.MUSTARD else Retro.INK) { setLook(k) }
        }
        val rows = Preview.NAMES.mapIndexed { i, name ->
            MenuPop.Row(if (i == Preview.FULL) "Full previews" else if (i == Preview.SHORT) "Short previews" else name,
                if (i == Preview.TITLE) Glyphs.G.HEADING else Glyphs.G.TEXT, Retro.MUSTARD, on = i == prefs.cardPreview) { setPreview(i) }
        } + MenuPop.Row("Short titles", Glyphs.G.EDIT, Retro.TEAL, detail = if (prefs.madeTitles) "On" else "Off", on = prefs.madeTitles, gap = true) {
            prefs.madeTitles = !prefs.madeTitles
            host.note(if (prefs.madeTitles) "Notes with no title get a short one from their words" else "Notes with no title show their first words")
            restyle()
        }
        pop(rows, tiles = tiles)
    }

    /** 2 or 1 cards across, or 0 for single lines. */
    private fun setLook(k: Int) {
        if (k == 0) { setCompact(true); return }
        val was = prefs.columns
        prefs.columns = k
        if (compact) { setCompact(false); return }
        if (was != k) restyle()
    }

    private fun setPreview(i: Int) {
        if (i == prefs.cardPreview) return
        prefs.cardPreview = i
        restyle()
    }

    /** Every card laid out afresh, the board fading up into it. */
    private fun restyle() {
        grid.landAll()
        refresh()
        if (!Motion.on) return
        grid.alpha = 0f
        val s = Motion.text(0f)
        s.to(1f)
        Motion.run(grid, s, { k -> grid.alpha = k; grid.translationY = 8 * d * (1f - k) })
    }

    /** Cards, or the compact list of single lines; the board fades across. */
    private fun setCompact(on: Boolean) {
        if (on == compact) return
        compact = on
        prefs.compact = on
        page.scroll.scrollTo(0, 0)
        // Every card lands in its new place at once (no gliding across), and the board fades up into it.
        grid.landAll()
        refresh()
        if (!Motion.on) return
        grid.alpha = 0f
        val s = Motion.text(0f)
        s.to(1f)
        Motion.run(grid, s, { k -> grid.alpha = k; grid.translationY = 8 * d * (1f - k) })
    }

    private fun setSort(to: Int) {
        if (to == sort) return
        sort = to
        prefs.boardSort = to
        page.scroll.smoothScrollTo(0, 0)
        refresh()
    }

    private fun go(f: Filter) {
        clearSelection()
        filter = f.copy(query = filter.query, kinds = filter.kinds, color = filter.color)
        NotesApp.prefs(context).boardFilter = filter.key()
        placesSig = ""
        page.scroll.smoothScrollTo(0, 0)
        refresh()
    }

    /**
     * While searching, the pills narrow it down by kind (lists, photos, drawings, voice notes, reminders,
     * notes with a web address, notes edited this week; any number at once), then colour dots in the same row by
     * the note's colour (tap one again to let it go).
     */
    private fun kindPills(): HorizontalScrollView {
        val hs = HorizontalScrollView(context)
        hs.isHorizontalScrollBarEnabled = false
        // More pills off to the side (Links, This week): the edge fades so they're clearly there.
        hs.isHorizontalFadingEdgeEnabled = true
        hs.setFadingEdgeLength((28 * d).toInt())
        hs.overScrollMode = View.OVER_SCROLL_NEVER
        val col = Ui.vbox(context)
        val row = Ui.hbox(context)
        val kinds = listOf("Lists" to Filter.Kind.LISTS, "Photos" to Filter.Kind.PHOTOS, "Drawings" to Filter.Kind.DRAWINGS,
            "Voice" to Filter.Kind.VOICE, "Reminders" to Filter.Kind.REMINDERS, "Links" to Filter.Kind.LINKS, "This week" to Filter.Kind.WEEK)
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
            kindViews[k] = t
            row.addView(t, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { rightMargin = (8 * d).toInt() })
        }
        col.addView(row)
        // The colours, as small dots after the pills, in the same sliding row.
        row.gravity = Gravity.CENTER_VERTICAL
        val dots = row
        for (i in 1 until NoteColor.ALL.size) {
            val dot = ColourDot(context, NoteColor.ALL[i]) {
                Buzz.buzz(this, Buzz.Kind.SOFT)
                filter = filter.copy(color = if (filter.color == i) 0 else i)
                syncPills()
                refresh()
            }
            dot.contentDescription = NoteColor.NAMES[i]
            colourDots.add(dot)
            dots.addView(dot, LinearLayout.LayoutParams((36 * d).toInt(), (40 * d).toInt()).apply { if (i == 1) leftMargin = (6 * d).toInt() })
        }
        hs.addView(col)
        return hs
    }

    /** The pills and dots lit as the filter has them (after search is closed, say). */
    private fun syncPills() {
        for ((k, t) in kindViews) Ui.paintPill(t, k in filter.kinds, Retro.TEAL)
        for ((i, dot) in colourDots.withIndex()) dot.on = filter.color == i + 1
    }

    /** The kind pills sit over the dock only while searching. */
    private fun showKinds(on: Boolean) {
        if (on == (placesHolder.visibility == View.VISIBLE)) return
        if (kindsRow.parent == null) placesHolder.addView(kindsRow, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        if (!on) { placesHolder.visibility = View.GONE; return }
        placesHolder.visibility = View.VISIBLE
        kindsRow.alpha = 0f
        kindsRow.translationY = 8 * d
        val s = Motion.text(0f)
        s.to(1f)
        Motion.run(kindsRow, s, { k -> kindsRow.alpha = k; kindsRow.translationY = 8 * d * (1f - k) })
    }

    // ---- Search: the small circle opens into the field ----

    private fun headFor(searching: Boolean) {
        head.setPadding((10 * d).toInt(), 0, (10 * d).toInt(), ((if (searching) 10 else 18) * d).toInt())
        head.minimumHeight = if (searching) 0 else (resources.displayMetrics.heightPixels * 0.22f).toInt()
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (searching) 26f else 40f)
    }

    private fun openSearch() {
        if (selecting) return
        searchOpen = true
        animateSearch(1f)
        searchWell.visibility = View.VISIBLE
        headFor(true)
        page.scroll.scrollTo(0, 0)
        host.showKeyboard(searchField)
        showKinds(true)
    }

    /** Closes search: what you typed goes, the field draws back into its circle and the places come back. */
    private fun closeSearch() {
        searchOpen = false
        host.hideKeyboard()
        if (searchField.text.isNotEmpty()) searchField.setText("")
        if (filter.kinds.isNotEmpty() || filter.color != 0) { filter = filter.copy(kinds = emptySet(), color = 0); placesSig = ""; refresh() }
        syncPills()
        showKinds(false)
        headFor(false)
        animateSearch(0f)
    }

    private fun animateSearch(to: Float) {
        searchRun?.cancel()
        searchK.to(to)
        searchRun = Motion.run(this, searchK, { searchFrame() }, { searchRun = null; searchFrame() })
    }

    /**
     * Draws search [searchK] of the way open: the field's glass grows leftward out of the circle, its
     * words fading in once there's room, while the place button and + sink away under it.
     */
    private fun searchFrame() {
        val k = searchK.value
        val w = searchWell.width
        val h = searchWell.height
        if (w == 0) return
        val open = k.coerceIn(0f, 1.05f)
        val c = searchButton.width.toFloat()
        val inset = ((h - c) / 2f * (1f - open.coerceIn(0f, 1f))).toInt()
        // From the search circle (in the middle cluster) out to the dock's whole width.
        val at = (cluster.left + searchButton.left).toFloat()
        val left = (at * (1f - open)).toInt().coerceIn(0, w)
        val right = (at + c + (w - at - c) * open).toInt().coerceIn(left, w)
        revealRect.set(left, inset, right, h - inset)
        searchWell.invalidateOutline()
        val shown = k > 0.003f || searchOpen
        searchWell.visibility = if (shown) View.VISIBLE else View.INVISIBLE
        searchWell.alpha = (k * 4f).coerceIn(0f, 1f)
        val words = ((k - 0.45f) / 0.55f).coerceIn(0f, 1f)
        for (i in 0 until searchWell.childCount) searchWell.getChildAt(i).alpha = words
        searchButton.alpha = (1f - k * 3f).coerceIn(0f, 1f)
        val rest = (1f - k * 1.6f).coerceIn(0f, 1f)
        for (v in listOf(placeButton, plus, emptyTrash)) {
            v.alpha = rest
            v.translationY = 10 * d * (1f - rest)
        }
        placeButton.isEnabled = rest > 0.5f; plus.isEnabled = rest > 0.5f; emptyTrash.isEnabled = rest > 0.5f
        searchButton.isEnabled = k < 0.5f
    }

    // ---- Holding the + ----

    /** Hold the +: the kinds of note across the top, then a reminder, Today and New from… (a template). */
    private fun newMenu(): MenuPop {
        Buzz.buzz(plus, Buzz.Kind.LONG)
        val tiles = listOf(
            MenuPop.Row("Note", Glyphs.G.TEXT) { newNote("text") },
            MenuPop.Row("List", Glyphs.G.CHECKLIST, Retro.TEAL) { newNote("list") },
            MenuPop.Row("Photo", Glyphs.G.IMAGE, Retro.ORANGE) { newNote("photo") },
            MenuPop.Row("Drawing", Glyphs.G.BRUSH, 0xFFC98BB0.toInt()) { newNote("draw") },
            MenuPop.Row("Voice", Glyphs.G.MIC, Retro.AVOCADO) { newNote("voice") },
        )
        val rows = listOf(MenuPop.Row("Reminder", Glyphs.G.BELL, Retro.MUSTARD) { post { newReminder() } },
            MenuPop.Row("Today", Glyphs.G.CALENDAR, Retro.TEAL) { today() }) +
            (if (Templates.all(Store.all()).isEmpty()) emptyList() else listOf(MenuPop.Row("New from…", Glyphs.G.COPY, Retro.MUSTARD) { post { fromTemplate() } }))
        return pop(rows, plus, tiles)
    }

    /** Hold search: the last 5 notes you opened (a locked one by its title only); tap or slide to one to open it. */
    private fun recentMenu(): MenuPop {
        Buzz.buzz(searchButton, Buzz.Kind.LONG)
        val notes = prefs.recentNotes.mapNotNull { Store.get(it) }.filter { !it.inTrash && !it.isEmpty }.take(5)
        val rows = notes.map { n ->
            val name = (if (n.locked) Locks.name(n) else Sort.name(n).ifEmpty { "Untitled" }).let { if (it.length > 24) it.take(23).trimEnd() + "…" else it }
            val glyph = when {
                n.locked -> Glyphs.G.LOCK
                n.isList -> Glyphs.G.CHECKLIST
                n.images.isNotEmpty() -> Glyphs.G.IMAGE
                n.drawn -> Glyphs.G.BRUSH
                n.voices.isNotEmpty() -> Glyphs.G.MIC
                else -> Glyphs.G.NOTE
            }
            MenuPop.Row(name, glyph, NoteColor.ALL[n.color].takeIf { it != 0 } ?: Retro.MUSTARD) { open(n) }
        }.ifEmpty { listOf(MenuPop.Row("Notes you open show here", Glyphs.G.SEARCH) { openSearch() }) }
        return pop(rows, searchButton)
    }

    /** The day's note: opened if it's there, made (titled with the date) if it isn't yet. */
    fun today() {
        val n = Today.find(Store.all())
        if (n != null) { open(n); return }
        startNote(Note(title = Today.title()), "text")
    }

    /** A new note from a template: straight away with one, or pick from a small list with several. */
    private fun fromTemplate() {
        val all = Templates.all(Store.all())
        if (all.size == 1) { startNote(Templates.copy(all[0]), "text"); return }
        if (all.isEmpty() || placesMenu != null) return
        lateinit var m: MenuPop
        m = MenuPop(context, plus, all.map { t -> MenuPop.Row(Sort.name(t).ifEmpty { "Untitled" }, if (t.hasList) Glyphs.G.CHECKLIST else Glyphs.G.NOTE) {
            Store.get(t.id)?.let { startNote(Templates.copy(it), "text") }
        } }, { host.note(it) }, { if (placesMenu === m) { placesMenu = null; Motion.blurBehind(page, false) } })
        placesMenu = m
        Motion.blurBehind(page, true)
        m.open(this)
    }

    // ---- Filling the board ----

    fun refresh() {
        if (!Store.loaded) return
        // A card is being moved (or settling): the board catches up once it's down.
        if (drag != null || settling) { deferred = true; return }
        if (filter.place == Filter.Place.LABEL && filter.label !in Store.labels) filter = Filter(query = filter.query, kinds = filter.kinds, color = filter.color)
        buildPlaces()
        grid.columns = columns()
        grid.gap = ((if (compact) 6 else 10) * d).toInt()
        val list = Search.board(Store.all(), filter, sort)
        selected.retainAll(list.map { it.id }.toSet())
        val views = ArrayList<View>()
        val linking = filter.place == Filter.Place.LINKS
        sectioned = !filter.searching && !linking && (filter.place == Filter.Place.ALL || filter.place == Filter.Place.LABEL || filter.smart)
        val pinned = if (sectioned) list.filter { it.pinned } else emptyList()
        var lines = 0
        if (linking) {
            // Links: one line per web address, in the board's order of their notes.
            val used = HashSet<String>()
            for (n in list) for (l in Search.links(n)) {
                val key = "${n.id}|${l.field.block}|${l.field.item}|${l.start}|${l.url}"
                if (!used.add(key)) continue
                views.add(linkLines.getOrPut(key) { LinkLine(context, { openAt(it) }, { browse(it) }) }.also { it.bind(l) })
            }
            linkLines.keys.retainAll(used)
            lines = used.size
        } else if (filter.place == Filter.Place.REMINDERS && !filter.searching) remindersIn(list, views)
        else if (pinned.isNotEmpty()) {
            views.add(header("Pinned"))
            for (n in pinned) views.add(card(n))
            if (list.size > pinned.size) views.add(header("Others"))
            for (n in list) if (!n.pinned) views.add(card(n))
        } else for (n in list) views.add(card(n))
        // Put the children in this order, reusing the views that stay. While searching, cards that no longer
        // match fade out where they are (the ones that stay glide to their new places, new ones rise in).
        val keep = views.toHashSet()
        val fade = Motion.on && builtOnce && (filter.searching || wasSearching)
        for (i in grid.childCount - 1 downTo 0) {
            val v = grid.getChildAt(i)
            if (v in keep) continue
            if (fade && v.isLaidOut) fadeOut(v) else grid.removeViewAt(i)
        }
        for ((i, v) in views.withIndex()) {
            if (grid.getChildAt(i) === v) continue
            fading.remove(v)?.let { r -> r.cancel(); grid.overlay.remove(v); v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f }
            Ui.detach(v)
            grid.addView(v, i)
        }
        wasSearching = filter.searching
        cards.keys.retainAll(list.map { it.id }.toSet())
        bound.keys.retainAll(cards.keys)
        // Headings and counts.
        val count = list.size
        val name = placeTitle()
        val says = when {
            linking -> "$lines ${if (lines == 1) "address" else "addresses"} in $count ${plural(count)}"
            filter.searching -> "$count found"
            filter.place == Filter.Place.TRASH -> if (count == 0) "Empty" else "$count ${plural(count)} · each is deleted 7 days after it came here"
            pinned.isNotEmpty() -> "$count ${plural(count)} · ${pinned.size} pinned"
            else -> "$count ${plural(count)}"
        }
        showAnswer(count)
        // Only an answer: say where it came from rather than "0 found".
        val under = if (count == 0 && answerCard.answer?.let { it.kind != Answers.Kind.WEB } == true) "Worked out on the phone" else says
        // Another place: its name and count dip out and come back as the new ones, rather than popping.
        if (builtOnce && selected.isEmpty() && title.text.toString() != name) {
            Motion.retell(listOf(title, sub)) { if (selected.isEmpty()) title.text = name; sub.text = under }
        } else { title.text = name; sub.text = under }
        // An answer with nothing found: the answer is enough.
        empty.visibility = if (count == 0 && answerCard.answer == null) View.VISIBLE else View.GONE
        // Each empty place has its own mark, which breathes in as the place empties.
        emptyMark.glyph = when {
            filter.searching -> Glyphs.G.SEARCH
            else -> when (filter.place) {
                Filter.Place.TRASH -> Glyphs.G.TRASH
                Filter.Place.ARCHIVE -> Glyphs.G.ARCHIVE
                Filter.Place.REMINDERS -> Glyphs.G.BELL
                Filter.Place.LABEL -> Glyphs.G.LABEL
                Filter.Place.PHOTOS -> Glyphs.G.IMAGE
                Filter.Place.DRAWINGS -> Glyphs.G.BRUSH
                Filter.Place.VOICE -> Glyphs.G.MIC
                Filter.Place.LISTS -> Glyphs.G.CHECKLIST
                else -> Glyphs.G.NOTE
            }
        }
        // Where a tap can fill the place, the mark asks for it: lit, with a small + (as in Chime).
        val asks = !filter.searching && !linking && (filter.place == Filter.Place.ALL || filter.place == Filter.Place.REMINDERS)
        if (emptyMark.asks != asks) emptyMark.asks = asks
        emptyMark.contentDescription = if (asks) (if (filter.place == Filter.Place.REMINDERS) "New reminder" else "New note") else null
        val markWas = emptyMark.visibility == View.VISIBLE
        emptyMark.visibility = empty.visibility
        if (count == 0 && !markWas) emptyMark.breathe()
        empty.text = when {
            filter.searching -> "Nothing matches that"
            filter.place == Filter.Place.TRASH -> "Nothing in the trash. What you delete rests here for 7 days"
            filter.place == Filter.Place.ARCHIVE -> "Nothing archived. Swipe a card sideways to archive it"
            filter.place == Filter.Place.REMINDERS -> "No reminders. Tap + for one, or set one in a note's panel"
            filter.place == Filter.Place.LABEL -> "Nothing labelled ${filter.label} yet"
            filter.place == Filter.Place.PHOTOS -> "No photos yet. Hold + for a photo note"
            filter.place == Filter.Place.DRAWINGS -> "No drawings yet. Hold + for a drawing"
            filter.place == Filter.Place.VOICE -> "No voice notes yet. Hold + to record one"
            filter.place == Filter.Place.LISTS -> "No lists yet. Hold + for a list"
            linking -> "No web addresses in your notes yet"
            else -> "No notes yet. Tap + to write one, or hold it for a list, a photo or a voice note"
        }
        // In the trash, holding to empty it takes the +'s place in the middle.
        val trash = filter.place == Filter.Place.TRASH
        plus.visibility = if (trash) View.GONE else View.VISIBLE
        emptyTrash.visibility = if (trash && count > 0) View.VISIBLE else View.GONE
        // An empty trash: nothing in the middle, the two circles a gap apart.
        (searchButton.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            val want = if (trash && count == 0) (18 * d).toInt() else 0
            if (lp.leftMargin != want) { lp.leftMargin = want; searchButton.layoutParams = lp }
        }
        scene.reminders(filter.place == Filter.Place.REMINDERS && !filter.searching)
        scene.changed()
        // Once the cards are laid out where they'll be.
        removeCallbacks(relight); postDelayed(relight, if (builtOnce) 240L else 60L)
        syncSelection()
        if (!builtOnce) {
            builtOnce = true
            val first = (0 until grid.childCount).map { grid.getChildAt(it) }.take(12)
            if (Motion.on) Motion.enter(first, step = 26L)
            post { grid.animateNew = true }
        }
    }

    // ---- Answers in search (Bloom's, from its app drawer) ----

    private fun answerFor(q: String, found: Int): Answers.Answer? {
        if (q.isBlank()) return null
        Answers.find(q, h24 = android.text.format.DateFormat.is24HourFormat(context))?.let { return it }
        // Nothing to work out and no note has it: the web can look, or a typed address opens.
        if (found > 0 || q.trim().length < 2) return null
        val t = q.trim()
        if (Regex("^(https?://)?([A-Za-z0-9-]+\\.)+[A-Za-z]{2,}(:\\d+)?(/\\S*)?$").matches(t))
            return Answers.Answer(Answers.Kind.WEB, "Website · tap to open", t, if (t.startsWith("http")) t else "https://$t")
        return Answers.Answer(Answers.Kind.WEB, "Not in your notes · tap to search the web", "\u201C$t\u201D", t)
    }

    private fun showAnswer(found: Int) {
        val a = if (filter.searching) answerFor(filter.query, found) else null
        if (a == null) { if (answerCard.answer != null) { answerCard.clear(); Motion.show(answerCard, false) } ; return }
        val was = answerCard.answer
        answerCard.bind(a)
        if (was == null) Motion.show(answerCard, true, lift = 14f)
    }

    private fun useAnswer(a: Answers.Answer) {
        when (a.kind) {
            Answers.Kind.TIMER -> {
                val i = android.content.Intent(android.provider.AlarmClock.ACTION_SET_TIMER)
                    .putExtra(android.provider.AlarmClock.EXTRA_LENGTH, a.seconds)
                    .putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, "Notes")
                    .putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                try { host.startActivity(i); Buzz.buzz(this, Buzz.Kind.CONFIRM); host.note("Timer started: ${a.text}") }
                catch (_: Exception) { Buzz.buzz(this, Buzz.Kind.REJECT); host.note("No clock app here could start a timer") }
            }
            Answers.Kind.CHANCE -> {
                // Again: a new flip or roll, with a little bounce.
                Answers.find(filter.query)?.let { answerCard.bind(it); Motion.squeeze(answerCard, 1f, from = 0.94f) }
                Buzz.buzz(this, Buzz.Kind.TICK)
            }
            Answers.Kind.WEB -> {
                // Handed to Kite, Notes' sibling browser, when it's on the phone; else the phone's browser or search app.
                // Notes itself sends nothing.
                Buzz.buzz(this, Buzz.Kind.LONG)
                val web = if (a.label.startsWith("Website")) android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(a.copy))
                else android.content.Intent(android.content.Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, a.copy)
                val kite = android.content.Intent(web).setPackage("com.theprobyte.browser")
                try { host.startActivity(kite) }
                catch (_: android.content.ActivityNotFoundException) { try { host.startActivity(web) }
                catch (_: android.content.ActivityNotFoundException) {
                    try { host.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.google.com/search?q=" + android.net.Uri.encode(a.copy)))) }
                    catch (_: android.content.ActivityNotFoundException) { host.note("Nothing on the phone opens that") }
                } }
            }
            else -> {
                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Answer", a.copy))
                Buzz.buzz(this, Buzz.Kind.CONFIRM)
                host.note("Copied ${a.copy}")
            }
        }
    }

    private fun fadeOut(v: View) {
        grid.overlay.add(v)
        val a0 = v.alpha
        val s = Motion.leave(0f)
        s.to(1f)
        fading[v]?.cancel()
        fading[v] = Motion.run(grid, s, { k ->
            val q = k.coerceIn(0f, 1f)
            v.alpha = a0 * (1f - q)
            v.scaleX = 1f - 0.05f * q; v.scaleY = 1f - 0.05f * q
        }) {
            fading.remove(v)
            grid.overlay.remove(v)
            v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f
        }
    }

    /** Reminders under Overdue (in brick), Today and Later, soonest first in each. */
    private fun remindersIn(list: List<Note>, views: ArrayList<View>) {
        val now = System.currentTimeMillis()
        val end = java.util.Calendar.getInstance().apply {
            timeInMillis = now; add(java.util.Calendar.DAY_OF_YEAR, 1)
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val (late, rest) = list.partition { Reminders.overdue(it, now) }
        val (today, later) = rest.partition { it.remindAt < end }
        for ((name, part) in listOf("Overdue" to late, "Today" to today, "Later" to later)) {
            if (part.isEmpty()) continue
            views.add(header(name).apply { setTextColor(if (name == "Overdue") Reminders.PAST else Retro.DIM) })
            for (n in part) views.add(card(n))
        }
    }

    private fun placeTitle(): String = when {
        filter.query.isNotBlank() || filter.kinds.isNotEmpty() || filter.color != 0 -> "Search"
        filter.place == Filter.Place.LABEL -> filter.label ?: "Label"
        filter.place == Filter.Place.REMINDERS -> "Reminders"
        filter.place == Filter.Place.ARCHIVE -> "Archive"
        filter.place == Filter.Place.TRASH -> "Trash"
        filter.smart -> nameOf(filter)
        else -> "Notes"
    }

    private fun plural(n: Int) = if (n == 1) "note" else "notes"

    private fun header(s: String): TextView = headers.getOrPut(s) {
        Ui.text(context, s, 13f, Fonts.bodyMedium, Retro.DIM).apply { setPadding((10 * d).toInt(), (4 * d).toInt(), 0, (10 * d).toInt()) }
    }

    private fun card(n: Note): NoteCard {
        val c = cards.getOrPut(n.id) { NoteCard(context, n, this) }
        val preview = prefs.cardPreview
        val lines = when (preview) { Preview.TITLE -> 0; Preview.SHORT -> 3; else -> if (grid.columns == 1) 6 else 9 }
        // Titles only: a note with none gets one made from its words, or its card would be empty.
        val made = prefs.madeTitles || preview == Preview.TITLE
        val photos = preview != Preview.TITLE
        c.compact = compact
        // An overdue reminder turns its chip brick without the note changing.
        val rev = ((n.rev.toLong() shl 32) or Store.labelRev.toLong()) xor (if (Reminders.overdue(n)) Long.MIN_VALUE else 0L)
        if (c.note !== n || bound[n.id] != rev || c.maxBodyLines != lines || c.madeTitles != made || c.photos != photos) {
            c.maxBodyLines = lines
            c.madeTitles = made
            c.photos = photos
            c.bind(n)
            bound[n.id] = rev
        }
        c.chosen = n.id in selected
        // Searching for words: the card lights them, and shows the line they were found on.
        val q = filter.query
        c.light(if (q.isBlank()) "" else "$q|${n.rev}|${n.locked}") { if (q.isBlank()) null else Search.match(n, q) }
        return c
    }

    // ---- Cards ----

    override val selecting: Boolean get() = selected.isNotEmpty()

    override fun tap(c: NoteCard) {
        if (selecting) { toggle(c); return }
        val n = c.note
        // A reminder opens as the small reminder sheet (As a note opens the whole note).
        if (n.isReminder && !n.locked && !n.inTrash) { editReminder(n); return }
        open(n)
    }

    /** A reminder's circle, tapped: ticked off (Undo puts it back as it was). */
    override fun done(c: NoteCard) {
        val n = c.note
        val before = n.toJson().toString()
        val said = QuickReminder.done(context, n)
        host.undo.show(said) {
            val o = Note.fromJson(org.json.JSONObject(before))
            Store.put(context, o, touch = false)
            Reminders.schedule(context, o)
        }
    }

    /** A new reminder (the + menu's Reminder, or the + in Reminders). */
    fun newReminder() {
        clearSelection()
        QuickReminder.open(host, this, null)
    }

    fun editReminder(n: Note) {
        QuickReminder.open(host, this, n, asNote = { open(it) })
    }

    override fun hold(c: NoteCard) {
        Buzz.buzz(c, Buzz.Kind.LONG)
        host.hideKeyboard()
        wasChosen = c.note.id in selected
        // Choosing several already: a hold adds or takes one away, as a tap does.
        if (selecting) { toggle(c); return }
        cardMenu(c)
    }

    // ---- Holding a card: what you can do to it, beside it ----

    private var cardMenu: MenuPop? = null

    /**
     * A menu beside the held card: pin, colour, labels and archive across the top; then where it shows (a
     * reminder, the shade, the lock); send, rename, make a copy, select (to choose more) and, held, the trash. In the trash: restore, or hold to delete for
     * good. Moving the finger instead lifts the card to be put somewhere else, and the menu goes.
     */
    private fun cardMenu(c: NoteCard) {
        cardMenu?.close()
        placesMenu?.close()
        val n = c.note
        val tiles = ArrayList<MenuPop.Row>()
        val rows = ArrayList<MenuPop.Row>()
        if (n.inTrash) {
            rows.add(MenuPop.Row("Restore", Glyphs.G.RESTORE, Retro.TEAL) { only(n) { restoreSelected() } })
            rows.add(MenuPop.Row("Delete for good", Glyphs.G.TRASH, Retro.BRICK, holdMs = 800L) { only(n) { deleteSelected() } })
        } else {
            tiles.add(MenuPop.Row(if (n.pinned) "Unpin" else "Pin", if (n.pinned) Glyphs.G.PIN_FILLED else Glyphs.G.PIN, Retro.ORANGE) { only(n) { pinSelected(!n.pinned) } })
            tiles.add(MenuPop.Row("Colour", Glyphs.G.PALETTE, NoteColor.ALL[n.color].takeIf { it != 0 } ?: Retro.MUSTARD) { only(n) { colourSelected() } })
            tiles.add(MenuPop.Row("Labels", Glyphs.G.LABEL, Retro.TEAL) { only(n) { labelSelected() } })
            tiles.add(MenuPop.Row(if (n.archived) "Unarchive" else "Archive", if (n.archived) Glyphs.G.UNARCHIVE else Glyphs.G.ARCHIVE, Retro.AVOCADO) { only(n) { archiveSelected(!n.archived) } })
            if (Capsule.closed(n)) rows.add(MenuPop.Row("Open early", Glyphs.G.CAPSULE, Retro.MUSTARD, detail = Capsule.left(n), holdMs = 1200L) { openEarly(n) })
            else if (n.sealed == null) {
                // Where it shows: a reminder, the shade, the lock.
                rows.add(MenuPop.Row(if (n.remindAt > 0) "Reminder" else "Remind me", Glyphs.G.BELL, Retro.MUSTARD,
                    detail = if (n.remindAt > 0) Reminders.describe(n).substringBefore(" · ").substringBefore(", ") else null) { post { remindOne(n) } })
                if (Shade.can(n)) Shade.has(context, n).let { on ->
                    rows.add(MenuPop.Row(if (on) "Take off the shade" else "Pin to shade", Glyphs.G.SHADE, Retro.MUSTARD) { shadeOne(n, !on) })
                }
                rows.add(MenuPop.Row(if (n.locked) "Unlock" else "Lock", if (n.locked) Glyphs.G.LOCK_OPEN else Glyphs.G.LOCK, Retro.BRICK) { Locks.setLocked(host, n, !n.locked) })
                // A locked note's Send asks for your fingerprint first; it isn't copied from here.
                rows.add(MenuPop.Row("Send", Glyphs.G.SHARE, gap = true) { post { Send.choose(host, this, plus, n) } })
                rows.add(MenuPop.Row("Rename", Glyphs.G.EDIT) { post { rename(n) } })
                if (!n.locked) rows.add(MenuPop.Row("Make a copy", Glyphs.G.COPY) { copyOf(n) })
            }
            rows.add(MenuPop.Row("Select", Glyphs.G.CHECK, gap = n.sealed != null || Capsule.closed(n)) { selected.add(n.id); c.chosen = true; Motion.squeeze(c, 1f, from = 0.95f); syncSelection() })
            rows.add(MenuPop.Row("Move to the trash", Glyphs.G.TRASH, Retro.BRICK, holdMs = 600L, gap = true) { only(n) { trashSelected() } })
        }
        lateinit var m: MenuPop
        m = MenuPop(context, c, rows, { host.note(it) }, {
            if (cardMenu === m) cardMenu = null
            if (drag !== c) Motion.squeeze(c, 1f)
        }, tiles, beside = true)
        cardMenu = m
        // The held card stays a little raised while its menu is open.
        Motion.squeeze(c, 1.03f)
        m.open(this)
    }

    /** A reminder for [n], set from the board (the same sheet as in the note). */
    private fun remindOne(n: Note) {
        host.ask(android.Manifest.permission.POST_NOTIFICATIONS) { ok ->
            if (!ok) host.note("Reminders need notifications. Allow them in the phone's Settings")
            Sheets.reminder(host, this, n) {
                Reminders.cancel(context, n)
                if (n.remindAt > 0) Reminders.schedule(context, n)
                Store.put(context, n, touch = false)
            }
        }
    }

    /** [n] kept in the notification shade, or taken off it; Undo puts it back. */
    private fun shadeOne(n: Note, on: Boolean) {
        if (!on) {
            Shade.pin(context, n, false)
            Buzz.buzz(this, Buzz.Kind.SOFT)
            host.undo.show("Taken out of the shade") { Shade.pin(context, n, true) }
            return
        }
        host.ask(android.Manifest.permission.POST_NOTIFICATIONS) { ok ->
            if (!ok) { host.note("The shade needs notifications. Allow them in the phone's Settings"); return@ask }
            Shade.pin(context, n, true)
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            host.undo.show(if (n.allItems.isNotEmpty()) "In the shade. Tick items there as you go" else "In the shade, kept in view") { Shade.pin(context, n, false) }
        }
    }

    /** Does what the selection tools do, to [n] alone. */
    private fun only(n: Note, f: () -> Unit) {
        selected.clear()
        selected.add(n.id)
        f()
        selected.clear()
    }

    /** A copy of [n] beside it on the board (not pinned, no reminder). */
    private fun copyOf(n: Note) {
        val c = n.copy(newId = true)
        c.created = System.currentTimeMillis()
        c.pinned = false
        c.clearReminder()
        Store.put(context, c)
        host.undo.show("Copy made") { Store.deleteForever(context, c) }
    }

    // ---- Moving a card by hand: hold it, then move ----

    private var drag: NoteCard? = null
    /** Whether the held card was chosen before the hold (moving it puts that back). */
    private var wasChosen = false
    private var sectioned = false
    private var grabX = 0f
    private var grabY = 0f
    private var fingerX = 0f
    private var fingerY = 0f
    private var over: NoteCard? = null
    private var overMiddle = false
    private var overSince = 0L
    /** The card it will be merged into if let go now. */
    private var mergeInto: NoteCard? = null
    /** The card it last traded places with: not again until the finger has left it (no flicking back and forth). */
    private var tradedWith: NoteCard? = null
    private var moved = false
    private var settling = false
    private var deferred = false
    private var scrollRest = 0f
    private val seq = ArrayList<View>()
    private val at = IntArray(2)
    private val dragClock = Motion.Clock()
    private val liftK = Motion.pop(0f)
    private var liftRun: Motion.Runner? = null
    private val dragTick = object : Runnable {
        override fun run() { if (drag == null) return; dragFrame(); postOnAnimation(this) }
    }

    override fun canDrag(c: NoteCard): Boolean =
        drag == null && !settling && !filter.searching && filter.place != Filter.Place.TRASH && filter.place != Filter.Place.REMINDERS

    /** Which part of the board a card is in (pinned or the rest): it's moved within its own part. */
    private fun sectionOf(c: NoteCard) = if (sectioned && c.note.pinned && !c.note.archived) 1 else 0

    override fun lift(c: NoteCard, x: Float, y: Float) {
        // Moving it instead: its menu goes.
        cardMenu?.close()
        // Picking it up lets go of the choosing the hold began.
        if (wasChosen) selected.add(c.note.id) else selected.remove(c.note.id)
        c.chosen = c.note.id in selected
        syncSelection()
        if (selected.isEmpty()) title.text = placeTitle()
        drag = c
        c.getLocationOnScreen(at)
        grabX = x - at[0]; grabY = y - at[1]
        fingerX = x; fingerY = y
        seq.clear()
        for (i in 0 until grid.childCount) seq.add(grid.getChildAt(i))
        grid.sequence = seq
        grid.dragging = c
        over = null; tradedWith = null; moved = false; scrollRest = 0f
        Buzz.buzz(c, Buzz.Kind.SOFT)
        // It lifts: a little bigger, casting a shadow.
        Motion.squeeze(c, 1.035f)
        liftRun?.cancel()
        liftK.to(1f)
        liftRun = Motion.run(c, liftK, { k -> c.translationZ = 14 * d * k.coerceAtLeast(0f) })
        dragClock.rest()
        postOnAnimation(dragTick)
    }

    override fun dragTo(c: NoteCard, x: Float, y: Float) { fingerX = x; fingerY = y }

    /** Each frame while a card is carried: the page scrolls near its ends, the card follows the finger, the others make room. */
    private fun dragFrame() {
        val c = drag ?: return
        val dt = dragClock.dt().coerceAtMost(0.05f)
        val sv = page.scroll
        sv.getLocationOnScreen(at)
        val top = at[1].toFloat()
        page.dock.getLocationOnScreen(at)
        val bottom = at[1].toFloat()
        val edge = 90 * d
        val speed = when {
            fingerY < top + edge -> -((top + edge - fingerY) / edge).coerceIn(0f, 1f)
            fingerY > bottom - edge -> ((fingerY - bottom + edge) / edge).coerceIn(0f, 1f)
            else -> 0f
        }
        if (speed != 0f) {
            scrollRest += speed * speed * Math.signum(speed) * 1400 * d * dt
            val px = scrollRest.toInt()
            if (px != 0) { sv.scrollBy(0, px); scrollRest -= px }
        } else scrollRest = 0f
        grid.getLocationOnScreen(at)
        val gx = fingerX - at[0]
        val gy = fingerY - at[1]
        c.translationX = gx - grabX - c.left
        c.translationY = gy - grabY - c.top
        hover(c, gx, gy)
    }

    /**
     * The card under the finger. Near its edges, after a moment, the carried card takes its place; held
     * still over its middle for half a second, it glows, and letting go there merges the two.
     */
    private fun hover(c: NoteCard, gx: Float, gy: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        val t = seq.firstOrNull { it is NoteCard && it !== c && it.visibility == View.VISIBLE &&
            gx >= it.left && gx < it.right && gy >= it.top && gy < it.bottom } as NoteCard?
        val mx = if (t?.compact == true) 0.25f else 0.3f
        val my = if (t?.compact == true) 0.32f else 0.3f
        val middle = t != null && gx > t.left + t.width * mx && gx < t.right - t.width * mx &&
            gy > t.top + t.height * my && gy < t.bottom - t.height * my
        if (t !== over || middle != overMiddle) {
            if (t !== over) tradedWith = null
            over = t; overMiddle = middle; overSince = now
            setMerge(null)
        }
        if (t == null) return
        if (middle && canMerge(c.note, t.note)) {
            if (now - overSince >= 500) setMerge(t)
            return
        }
        if (t === tradedWith || sectionOf(t) != sectionOf(c)) return
        if (now - overSince < 90) return
        val from = seq.indexOf(c)
        val to = seq.indexOf(t)
        if (from < 0 || to < 0) return
        seq.removeAt(from)
        seq.add(to, c)
        tradedWith = t
        moved = true
        Buzz.buzz(c, Buzz.Kind.SOFT)
        grid.requestLayout()
    }

    /** Neither locked (what's in a locked note stays in it), and nothing in the trash. */
    private fun canMerge(a: Note, b: Note) = !a.locked && !b.locked && !a.inTrash && !b.inTrash

    private fun setMerge(t: NoteCard?) {
        if (t === mergeInto) return
        mergeInto?.merging = false
        mergeInto = t
        val c = drag ?: return
        if (t != null) { t.merging = true; Buzz.buzz(t, Buzz.Kind.RISE) }
        // Over a card it would go into, the carried one shrinks a little and lets the light through.
        Motion.squeeze(c, if (t != null) 0.9f else 1.035f)
        c.alpha = if (t != null) 0.82f else 1f
    }

    override fun drop(c: NoteCard) {
        if (drag !== c) return
        drag = null
        val into = mergeInto
        if (into != null) { sinkInto(c, into); return }
        keepOrder(c)
        // It settles into its place and back down onto the board.
        settling = true
        Motion.squeeze(c, 1f)
        liftRun?.cancel()
        liftK.to(0f)
        liftRun = Motion.run(c, liftK, { k -> c.translationZ = 14 * d * k.coerceAtLeast(0f) })
        val fx = c.translationX
        val fy = c.translationY
        val s = Motion.settle(1f)
        s.to(0f)
        Motion.run(c, s, { k -> c.translationX = fx * k; c.translationY = fy * k }) {
            settling = false
            grid.dragging = null
            grid.sequence = null
            seq.clear()
            if (deferred || moved) { deferred = false; refresh() }
        }
    }

    /** Let go over a glowing card: it shrinks into the middle of it and the two notes become one. */
    private fun sinkInto(c: NoteCard, into: NoteCard) {
        into.merging = false
        mergeInto = null
        settling = true
        Buzz.buzz(into, Buzz.Kind.CONFIRM)
        Motion.squeeze(c, 0.35f)
        liftRun?.cancel()
        val fx = c.translationX
        val fy = c.translationY
        val tx = into.left + into.width / 2f - c.width / 2f - c.left
        val ty = into.top + into.height / 2f - c.height / 2f - c.top
        val a0 = c.alpha
        val z0 = c.translationZ
        val s = Motion.leave(0f)
        s.to(1f)
        Motion.run(c, s, { k ->
            c.translationX = fx + (tx - fx) * k
            c.translationY = fy + (ty - fy) * k
            c.alpha = a0 * (1f - k)
            c.translationZ = z0 * (1f - k)
        }) {
            settling = false
            grid.dragging = null
            grid.sequence = null
            seq.clear()
            c.translationX = 0f; c.translationY = 0f; c.translationZ = 0f
            Motion.squeeze(c, 1f, from = 1f)
            grid.forget(c)
            merge(c.note, into.note)
            c.alpha = 1f
            deferred = false
            refresh()
        }
    }

    /** [from] is poured into [into] and goes to the trash; the pill can put both back exactly as they were. */
    private fun merge(from: Note, into: Note) {
        val keepFrom = from.toJson().toString()
        val keepInto = into.toJson().toString()
        val name = Sort.name(into).let { if (it.length > 24) it.take(23).trimEnd() + "…" else it }
        Merge.into(into, from, System.currentTimeMillis())
        Reminders.cancel(context, from)
        Store.put(context, from, touch = false)
        Store.put(context, into)
        Reminders.schedule(context, into)
        host.undo.show(if (name.isEmpty()) "Merged" else "Merged into $name") {
            val a = Note.fromJson(org.json.JSONObject(keepInto))
            val b = Note.fromJson(org.json.JSONObject(keepFrom))
            Store.put(context, a, touch = false)
            Store.put(context, b, touch = false)
            Reminders.schedule(context, a)
            Reminders.schedule(context, b)
        }
    }

    /** The chosen notes put together in the first one chosen (the others go to the trash); Undo parts them again. */
    private fun mergeSelected(list: List<Note>) {
        val into = list.first()
        val kept = list.map { it.toJson().toString() }
        val name = Sort.name(into).let { if (it.length > 24) it.take(23).trimEnd() + "…" else it }
        clearSelection()
        val now = System.currentTimeMillis()
        for (from in list.drop(1)) {
            Merge.into(into, from, now)
            Reminders.cancel(context, from)
            Store.put(context, from, touch = false)
        }
        Store.put(context, into)
        Reminders.schedule(context, into)
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        host.undo.show(if (name.isEmpty()) "${list.size} merged" else "${list.size} merged into $name") {
            for (j in kept) {
                val n = Note.fromJson(org.json.JSONObject(j))
                Store.put(context, n, touch = false)
                Reminders.schedule(context, n)
            }
        }
    }

    /**
     * Keeps where the card was put. Sorted any other way, the board turns to By hand first, every card
     * keeping the place it has now (the pill can take that back).
     */
    private fun keepOrder(c: NoteCard) {
        if (!moved) return
        val cards = seq.filterIsInstance<NoteCard>()
        val switching = sort != Sort.HAND
        val changes = ArrayList<Pair<Note, Long>>()
        if (switching) {
            for (part in 0..1) {
                val notes = cards.filter { sectionOf(it) == part }.map { it.note }
                if (notes.isNotEmpty()) changes.addAll(Order.drop(notes, notes.first(), renumber = true))
            }
        } else changes.addAll(Order.drop(cards.filter { sectionOf(it) == sectionOf(c) }.map { it.note }, c.note, renumber = false))
        val before = changes.map { it.first to it.first.order }
        for ((n, o) in changes) { n.order = o; Store.put(context, n, touch = false) }
        if (!switching) return
        val was = sort
        sort = Sort.HAND
        prefs.boardSort = Sort.HAND
        host.undo.show("Sorted by hand now") {
            for ((n, o) in before) { n.order = o; Store.put(context, n, touch = false) }
            setSort(was)
        }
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
            n.inTrash -> {
                // Its reminder comes back with it (as when brought back from the selection menu).
                n.trashed = 0; Store.put(context, n, touch = false); Reminders.schedule(context, n)
                host.undo.show("Brought back") { n.trashed = System.currentTimeMillis(); Store.put(context, n, touch = false); Reminders.cancel(context, n) }
            }
            n.archived -> { n.archived = false; Store.put(context, n, touch = false); host.undo.show("Back from the archive") { n.archived = true; Store.put(context, n, touch = false) } }
            else -> {
                n.archived = true
                Store.put(context, n, touch = false)
                host.undo.show("Archived") { n.archived = false; Store.put(context, n, touch = false) }
            }
        }
        // It went off the edge: it leaves the board now (never showing again where it was for a moment),
        // and is ready to come back (by the pill, or in another place) as it was.
        grid.forget(c)
        refresh()
        c.translationX = 0f
        c.alpha = 1f
        if (f == Filter.Place.REMINDERS || f == Filter.Place.LABEL || f == Filter.Place.ALL || f in Filter.SMART) refresh()
    }

    private fun syncSelection() {
        val on = selected.isNotEmpty()
        if (on) {
            title.text = if (selected.size == 1) "1 selected" else "${selected.size} selected"
            // The tools for what's chosen, made fresh each time (they depend on where you are).
            while (selectRow.childCount > 1) selectRow.removeViewAt(1)
            val chosen = selected.mapNotNull { Store.get(it) }
            val kit = Ui.hbox(context)
            kit.background = Glass(22 * d, d, null, Glass.Depth.WELL)
            kit.setPadding((4 * d).toInt(), (2 * d).toInt(), (4 * d).toInt(), (2 * d).toInt())
            fun tool(g: Glyphs.G, color: Int, name: String, run: () -> Unit) =
                kit.addView(GlyphTap(context, g, color) { run() }.apply { contentDescription = name }, LinearLayout.LayoutParams((44 * d).toInt(), (40 * d).toInt()))
            val more = ArrayList<MenuPop.Row>()
            more.add(MenuPop.Row("Select all", Glyphs.G.CHECK) { selectAll() })
            if (filter.place == Filter.Place.TRASH) {
                tool(Glyphs.G.RESTORE, Retro.TEAL, "Restore") { restoreSelected() }
                more.add(MenuPop.Row("Delete for good", Glyphs.G.TRASH, Retro.BRICK, holdMs = 800L) { deleteSelected() })
            } else {
                val allPinned = chosen.all { it.pinned }
                val allArchived = chosen.all { it.archived }
                tool(if (allPinned) Glyphs.G.PIN_FILLED else Glyphs.G.PIN, Retro.ORANGE, if (allPinned) "Unpin" else "Pin") { pinSelected(!allPinned) }
                tool(Glyphs.G.PALETTE, Retro.MUSTARD, "Colour") { colourSelected() }
                tool(Glyphs.G.LABEL, Retro.TEAL, "Labels") { labelSelected() }
                tool(if (allArchived) Glyphs.G.UNARCHIVE else Glyphs.G.ARCHIVE, Retro.AVOCADO, if (allArchived) "Unarchive" else "Archive") { archiveSelected(!allArchived) }
                // The same four as a card's hold menu; the rest under More, by name.
                if (chosen.size >= 2 && chosen.none { it.locked || it.sealed != null || Capsule.closed(it) })
                    more.add(MenuPop.Row("Merge into one", Glyphs.G.LAYERS) { mergeSelected(chosen) })
                // Capitals, spaces and spelling across every note chosen.
                if (chosen.any { !it.locked && it.sealed == null }) more.add(MenuPop.Row("Clean up", Glyphs.G.SPARKLE, Retro.MUSTARD) { cleanUp() })
                if (chosen.size == 1 && chosen[0].sealed == null) more.add(MenuPop.Row("Rename", Glyphs.G.EDIT) { val n = chosen[0]; clearSelection(); post { rename(n) } })
                if (chosen.size == 1 && chosen[0].sealed == null) more.add(MenuPop.Row("Send", Glyphs.G.SHARE) { val n = chosen[0]; clearSelection(); post { Send.choose(host, this, plus, n) } })
                if (chosen.none { it.locked || it.sealed != null }) more.add(MenuPop.Row(if (chosen.size == 1) "Make a copy" else "Make copies", Glyphs.G.COPY) {
                    val list = chosen
                    clearSelection()
                    for (n in list) copyOf(n)
                })
                more.add(MenuPop.Row("Move to the trash", Glyphs.G.TRASH, Retro.BRICK, holdMs = 600L) { trashSelected() })
            }
            lateinit var menuButton: RoundButton
            menuButton = RoundButton(context, Glyphs.G.MORE) { pop(more, menuButton) }.apply { size = 48; contentDescription = "More for what's selected" }
            selectRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            selectRow.addView(kit, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
            selectRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            selectRow.addView(menuButton, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        }
        if (on == selectShown) return
        selectShown = on
        if (on && searchOpen && filter.query.isEmpty()) closeSearch()
        // One row fades through to the other (as in Crate): the old one goes quickly, the new one rises in a
        // beat later, so the two are never both half there.
        Motion.show(if (on) normalRow else selectRow, false, quick = true)
        Motion.show(if (on) selectRow else normalRow, true, lift = 8f, after = 90L, grow = 0.04f)
    }

    /** Every note showing on the board, chosen. */
    private fun selectAll() {
        for ((id, c) in cards) if (c.parent === grid) { selected.add(id); c.chosen = true }
        syncSelection()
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
        host.undo.show(if (!on) "Back from the archive" else if (list.size == 1) "Archived" else "Archived ${list.size}") { for (n in list) { n.archived = !on; Store.put(context, n, touch = false) } }
    }

    private fun trashSelected() {
        val list = chosen()
        val now = System.currentTimeMillis()
        for (n in list) { n.trashed = now; Reminders.cancel(context, n); Store.put(context, n, touch = false) }
        clearSelection()
        host.undo.show(if (list.size == 1) "Moved to the trash" else "Moved ${list.size} to the trash") { for (n in list) { n.trashed = 0; Store.put(context, n, touch = false); Reminders.schedule(context, n) } }
    }

    private fun restoreSelected() {
        val list = chosen()
        for (n in list) { n.trashed = 0; Store.put(context, n, touch = false); Reminders.schedule(context, n) }
        clearSelection()
        host.undo.show(if (list.size == 1) "Brought back" else "${list.size} brought back") { for (n in list) { n.trashed = System.currentTimeMillis(); Store.put(context, n, touch = false) } }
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

    /**
     * Clean up for what's chosen: capitals where sentences start, a lone "i" as "I", tidy spaces ([Tidy]),
     * then spelling the phone's own spell checker is sure of. Locked notes are left as they are. With many
     * notes the pill shows how far it's got; one Undo puts every note back.
     */
    private fun cleanUp() {
        val all = chosen()
        clearSelection()
        val list = all.filter { !it.locked && it.sealed == null }
        if (list.isEmpty()) { host.undo.note("Locked notes are left as they are"); return }
        val before = list.map { it.title to it.blocks.map { b -> b.copy() } }
        val changed = BooleanArray(list.size) { Tidy.note(list[it]) }
        val flat = list.flatMapIndexed { i, n -> Tidy.pieces(n).map { i to it } }
        val texts = flat.map { (_, p) -> p.get() to p.kept() }
        val many = list.size > 2
        if (many) host.undo.progress("Cleaning up 1 of ${list.size}…", 0f)
        val sp = Tidy.Speller(context)
        sp.check(texts, { k ->
            if (many && k > 0) host.undo.progress("Cleaning up ${flat[k - 1].first + 1} of ${list.size}…", k.toFloat() / texts.size)
        }) { fixes ->
            var spelled = 0
            // Only onto words as the checker read them (a note opened and changed meanwhile is left as it is now).
            fixes.forEachIndexed { j, f -> if (f.isNotEmpty() && flat[j].second.get() == texts[j].first) { val (i, p) = flat[j]; p.set(p.get(), f); changed[i] = true; spelled += f.size } }
            val done = list.indices.filter { changed[it] }
            if (done.isEmpty()) { host.undo.note(Tidy.already(sp.answered, list.size)); return@check }
            for (i in done) Store.put(context, list[i], touch = false)
            val left = all.size - list.size
            val msg = Tidy.said(spelled, done.size) + if (left > 0) ", $left locked left alone" else ""
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            host.undo.show(msg) {
                for (i in done) { val n = list[i]; n.title = before[i].first; n.blocks = before[i].second.map { it.copy() }.toMutableList(); Store.put(context, n, touch = false) }
            }
        }
    }

    /** A new title for [n], right from the board (the pill can put the old one back). */
    private fun rename(n: Note) {
        Sheets.rename(host, this, n) { t ->
            val was = n.title
            if (t == was) return@rename
            n.title = t
            Store.put(context, n, touch = false)
            host.undo.show(if (t.isEmpty()) "Title taken off" else "Renamed") { n.title = was; Store.put(context, n, touch = false) }
        }
    }

    private fun labelSelected() {
        val list = chosen()
        Sheets.labels(host, this, list) { for (n in list) Store.put(context, n, touch = false) }
    }

    // ---- Opening notes ----

    /** Where [v] is, in this screen's own coordinates. */
    /** Where [v] shows on the board, as drawn (a card pressed small is as small as it looks), not counting the board's own step back. */
    private fun rectOf(v: View): RectF = Ui.rectIn(v, this)

    /**
     * Opens [n]: it grows out of its card if the card is on screen; otherwise it rises. A locked note
     * asks for your fingerprint (or PIN) first, every time, and opens only if it's you.
     */
    fun open(n: Note) {
        host.hideKeyboard()
        // Restored from a backup and still sealed with its password: it opens from Settings › Backups.
        if (BackupFormat.waitingForPassword(n)) { host.undo.show("This note needs your backup password", "Open", forMs = 6000L) { host.push(SettingsPageScreen(host, SettingsPage.BACKUP, "waiting")) }; return }
        if (n.sealed != null) { host.note("Its lock couldn't be opened just now. Close Notes and try again"); return }
        if (Capsule.closed(n)) { stillSealed(n); return }
        // Its day has come: the capsule opens for good, and the note with it.
        if (Capsule.ready(n)) {
            Capsule.opened(context, n)
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            host.note("A time capsule from ${Capsule.day(n.created)}, opened")
        }
        if (n.locked) { Locks.unlock(host, Locks.name(n)) { if (Store.get(n.id) === n) openNow(n) }; return }
        openNow(n)
    }

    /** A capsule tapped before its day: it shakes its head. */
    private fun stillSealed(n: Note) {
        Buzz.buzz(this, Buzz.Kind.REJECT)
        cards[n.id]?.takeIf { it.isShown }?.let { Ui.shake(it) }
        host.undo.show("Sealed until ${Capsule.day(n.opensAt)} · ${Capsule.left(n)}", "Open early", forMs = 5000L) { openEarly(n) }
    }

    /** Broken open before its day (your fingerprint first, if the phone has a screen lock). */
    private fun openEarly(n: Note) {
        val go = { if (Store.get(n.id) === n) { Capsule.opened(context, n); Buzz.buzz(this, Buzz.Kind.CONFIRM); openNow(n) } }
        if (Locks.canAsk(host)) Locks.unlock(host, "Open it early") { go() } else go()
    }

    private fun openNow(n: Note) {
        val c = cards[n.id]
        val r = c?.takeIf { it.isAttachedToWindow && it.isShown }?.let { rectOf(it) }
        val onScreen = r != null && r.bottom > 0 && r.top < height
        val ns = NoteScreen(host, n, from = if (onScreen) r else null, card = if (onScreen) c else null)
        // Found by searching: it opens on the first place the words are, with Find in note ready.
        val q = filter.query
        if (q.isNotBlank() && !n.locked) Search.match(n, q)?.first?.let { h -> if (h.field.where == Search.WORDS || h.field.where == Search.ITEM) ns.findOnOpen(q) }
        host.push(ns)
    }

    /** A line in Links, tapped: its note opens with the cursor on the address (its pill offers to open it). */
    private fun openAt(l: Search.Link) {
        val n = l.note
        host.hideKeyboard()
        val go = {
            val ns = NoteScreen(host, n)
            ns.landOn(l.field.block ?: "", l.field.item, l.start)
            host.push(ns)
        }
        if (Capsule.closed(n)) stillSealed(n)
        else if (n.locked) Locks.unlock(host, Locks.name(n)) { if (Store.get(n.id) === n) go() } else go()
    }

    /** A line in Links, held: the address opens in the browser. */
    private fun browse(l: Search.Link) {
        Buzz.buzz(this, Buzz.Kind.LONG)
        try { host.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(l.url))) }
        catch (_: android.content.ActivityNotFoundException) { host.note("Nothing on the phone opens that") }
    }

    /** A new note grows out of the + button (a list, a photo or a voice note start that way). */
    fun newNote(kind: String) = startNote(Note(isList = kind == "list"), kind)

    /** [n], not kept yet, grows out of the + button; [kind] is how it starts (writing, a list, a photo…). */
    fun startNote(n: Note, kind: String) {
        clearSelection()
        if (filter.place == Filter.Place.LABEL) filter.label?.let { l -> if (n.labels.none { it.equals(l, true) }) n.labels.add(l) }
        if (filter.place == Filter.Place.ARCHIVE) n.archived = false
        // Colourful notes: its colour is picked now, so it opens in it.
        if (n.color == 0 && !n.colourSet) n.color = NoteColor.forNew(context)
        n.colourSet = true
        // A new note goes at the top, sorted by hand too (and stays there if the board is switched to it).
        n.order = Order.top(Store.all())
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

    /** A note on top was taken away at once (a locked note, on leaving Notes): the board stands as it was, every card showing. */
    fun uncovered() {
        scaleX = 1f; scaleY = 1f
        for (c in cards.values) c.alpha = 1f
        stale = false
        refresh()
    }

    /** Scrolls so [id]'s card is in view (after a note is edited and moves to the top). */
    fun reveal(id: String) {
        val c = cards[id] ?: return
        val top = c.top + grid.top
        if (top < page.scroll.scrollY || top > page.scroll.scrollY + page.scroll.height - 200 * d) page.scroll.scrollTo(0, (top - 80 * d).toInt().coerceAtLeast(0))
    }

    override fun onBack(): Boolean {
        if (selected.isNotEmpty()) { clearSelection(); return true }
        if (searchOpen || filter.query.isNotEmpty() || filter.kinds.isNotEmpty() || filter.color != 0) {
            filter = filter.copy(query = "", kinds = emptySet(), color = 0)
            closeSearch()
            placesSig = ""
            refresh()
            return true
        }
        placesMenu?.let { if (!it.closing) { it.close(); return true } }
        if (filter.place != Filter.Place.ALL) { go(Filter()); return true }
        return false
    }

    // For screenshots (debug builds only).
    fun demoPlus(hover: Int = 1) { newMenu().let { m -> m.postDelayed({ m.demoHover(hover) }, 500) } }
    fun demoTemplates() = fromTemplate()
    /** For screenshots: a card held, its menu open beside it. */
    fun demoCardMenu() { firstCard()?.let { cardMenu(it) } }
    fun demoSearchOpen() { openSearch() }
    /** For screenshots: search open, narrowed to notes edited this week, in one colour. */
    fun demoPills() {
        openSearch()
        host.hideKeyboard()
        filter = filter.copy(kinds = setOf(Filter.Kind.WEEK), color = 5)
        syncPills()
        refresh()
    }
    /** A messy note put on the board, chosen with 3 others, and cleaned up (the pill says how it went). */
    fun demoCleanUp() {
        val n = Note(title = "trip ideas", body = "we could go to the coast  in june .i think teh weather is better then,maybe camp.\nask sam about the tent")
        Store.put(context, n)
        refresh()
        postDelayed({
            selected.clear(); selected.add(n.id)
            selected.addAll(Store.all().filter { it.id != n.id && !it.inTrash && !it.locked }.take(3).map { it.id })
            cleanUp()
        }, 400)
    }
    fun demoPlaces() { openPlaces() }
    /** For screenshots: the board's light at a given hour, with no coloured notes if [plain]. */
    fun demoLight(hour: Float, plain: Boolean) {
        scene.demoHour = hour
        demoPlain = plain
        light()
    }
    private var demoPlain = false
    fun demoSort() { openSort() }
    fun demoLabels() { firstCard()?.let { Sheets.labels(host, this, listOf(it.note)) { } } }
    /** A card carried over another's middle long enough that the other glows, ready to merge. */
    fun demoMerge() {
        demoDrag()
        val c = drag ?: return
        val t = (0 until grid.childCount).map { grid.getChildAt(it) }.filterIsInstance<NoteCard>().firstOrNull { it !== c && !it.note.pinned && !it.note.locked } ?: return
        t.getLocationOnScreen(at)
        dragTo(c, at[0] + t.width / 2f, at[1] + t.height / 2f)
        postDelayed({ setMerge(t) }, 100)
    }
    /** A card held up and carried over the next one, as if mid-move. */
    fun demoDrag() {
        val list = (0 until grid.childCount).map { grid.getChildAt(it) }.filterIsInstance<NoteCard>().filter { !it.note.pinned }
        val c = list.getOrNull(0) ?: return
        val t = list.getOrNull(1) ?: return
        c.getLocationOnScreen(at)
        lift(c, at[0] + c.width / 2f, at[1] + c.height / 2f)
        t.getLocationOnScreen(at)
        dragTo(c, at[0] + t.width * 0.5f, at[1] + t.height * 0.85f)
    }
    fun demoPlaceRing() { openPlaces()?.let { m -> m.postDelayed({ m.demoHover(2) }, 500) } }
    fun demoRecentRing() { recentMenu().let { m -> m.postDelayed({ m.demoHover(1) }, 500) } }
    fun demoSelect(count: Int) { for (c in cards.values.take(count)) toggle(c) }
    fun demoSearch(q: String) { openSearch(); searchField.setText(q); searchField.setSelection(q.length); host.hideKeyboard() }
    /** Goes to a place by its key ("trash", "label:Home"); Settings' Trash tile uses it too. */
    fun demoPlace(key: String) { go(Filter.fromKey(key, Store.labels)) }
    fun firstCard(): NoteCard? = (0 until grid.childCount).map { grid.getChildAt(it) }.firstOrNull { it is NoteCard } as? NoteCard
}

/**
 * One note poured into another: what's dropped goes in under a divider (its title as a heading, if both
 * have one), with its photos, voice notes and labels; it goes to the trash.
 */
object Merge {
    fun into(into: Note, from: Note, now: Long) {
        // A copy, so the two never share a list, a photo or a line.
        val add = Note.fromJson(from.toJson())
        val heading = if (into.title.isNotBlank() && add.title.isNotBlank()) Block.styled(Block.H1, add.title.trim()) else null
        if (into.title.isBlank()) into.title = add.title
        val nothing = into.blocks.all { it.kind == Block.TEXT && it.text.isBlank() }
        if (nothing) into.blocks.clear() else into.blocks.add(Block.rule())
        heading?.let { into.blocks.add(it) }
        for (b in add.blocks) if (!(b.kind == Block.TEXT && b.text.isBlank())) into.blocks.add(Block.fromJson(b.toJson().put("id", newId())))
        // Its page comes along under its words (onto the page where they are, once the note is opened).
        into.blocks.addAll(add.pageBlocks())
        if (into.blocks.isEmpty() || into.blocks.last().kind == Block.RULE) into.blocks.add(Block.text())
        for (a in add.attachments) if (into.attachment(a.id) == null) into.attachments.add(a)
        for (l in add.labels) if (into.labels.none { it.equals(l, true) }) into.labels.add(l)
        if (into.remindAt == 0L && add.remindAt > 0L) into.putReminder(add.reminder())
        if (into.color == 0) into.color = add.color
        into.tidyPics()
        from.trashed = now
    }
}

/** A note colour to narrow search to: a small lit dot, ringed while it's chosen. */
@SuppressLint("ViewConstructor")
class ColourDot(ctx: Context, private val color: Int, private val tap: () -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    // Its own colour (inside apply, a bare `color` would be the paint's own: black).
    private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).also { it.color = color }
    private val ring = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 2 * d; this.color = Retro.INK }
    private val k = Motion.pop(0f)
    private var run: Motion.Runner? = null
    var on = false
        set(v) {
            if (v == field) return
            field = v
            run?.cancel()
            k.to(if (v) 1f else 0f)
            run = Motion.run(this, k, { invalidate() })
        }

    init {
        isClickable = true
        Ui.pressable(this)
        setOnClickListener { tap() }
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val v = k.value.coerceIn(0f, 1.2f)
        c.drawCircle(cx, cy, 8 * d + 2 * d * v, fill)
        if (v > 0.01f) {
            ring.alpha = (255 * v.coerceAtMost(1f)).toInt()
            c.drawCircle(cx, cy, 12.5f * d, ring)
        }
    }
}

/**
 * One web address in Links: a globe, the address, and the title of the note it's in. Tap opens the note
 * at it; hold opens it in the browser.
 */
@SuppressLint("ViewConstructor")
class LinkLine(ctx: Context, private val tap: (Search.Link) -> Unit, private val hold: (Search.Link) -> Unit) : View(ctx), Lit {
    private val d = resources.displayMetrics.density
    private val glass = Glass(18 * d, d)
    override val touch get() = glass.touch
    private val addr = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 15.5f * d; color = Retro.INK }
    private val sub = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 12.5f * d; color = Retro.DIM }
    private val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.6f * d }
    private val dot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var link: Search.Link? = null
    private var shown = ""
    private var title = ""

    init {
        isClickable = true
        isLongClickable = true
        Ui.pressable(this, 0.97f)
        setOnClickListener { link?.let { Buzz.buzz(this, Buzz.Kind.TICK); tap(it) } }
        setOnLongClickListener { link?.let { hold(it) }; true }
    }

    fun bind(l: Search.Link) {
        link = l
        val t = Sort.name(l.note).ifEmpty { "Untitled" }
        if (l.shown == shown && t == title) return
        shown = l.shown
        title = t
        contentDescription = "$shown, in $title"
        invalidate()
    }

    // 64 high, with 4 of room above and below (the board puts no gap between full-width lines).
    override fun onMeasure(wSpec: Int, hSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(wSpec), (72 * d).toInt())

    override fun onDraw(c: android.graphics.Canvas) {
        glass.setBounds(0, (4 * d).toInt(), width, height - (4 * d).toInt())
        glass.draw(c)
        val cy = height / 2f
        val sky = NoteColor.ALL[5]
        dot.color = Retro.withAlpha(sky, 0.18f)
        c.drawCircle(30 * d, cy, 17 * d, dot)
        ink.color = sky
        Glyphs.draw(c, Glyphs.G.GLOBE, 30 * d, cy, 19 * d, ink)
        val x = 58 * d
        val room = width - x - 16 * d
        val a = android.text.TextUtils.ellipsize(shown, addr, room, android.text.TextUtils.TruncateAt.END)
        c.drawText(a, 0, a.length, x, cy - 3 * d, addr)
        val b = android.text.TextUtils.ellipsize(title, sub, room, android.text.TextUtils.TruncateAt.END)
        c.drawText(b, 0, b.length, x, cy + 15 * d, sub)
    }
}

/** Search's answer ([Answers]): glass lit in the answer's colour, above what's found. */
@SuppressLint("ViewConstructor")
class AnswerCard(ctx: android.content.Context, private val onTap: (Answers.Answer) -> Unit) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val label = Ui.text(ctx, "", 12.5f, Fonts.bodyMedium, Retro.DIM)
    private val words = Ui.text(ctx, "", 22f, Fonts.display).apply { fontFeatureSettings = "tnum"; setLineSpacing(0f, 1.1f) }
    private val glass = Glass(22 * d, d)
    var answer: Answers.Answer? = null
        private set

    init {
        orientation = VERTICAL
        background = glass
        setPadding((18 * d).toInt(), (13 * d).toInt(), (18 * d).toInt(), (15 * d).toInt())
        addView(label, Ui.lp())
        addView(words, Ui.lp(top = (3 * d).toInt()))
        Ui.pressable(this, 0.97f)
        setOnClickListener { answer?.let(onTap) }
    }

    fun bind(a: Answers.Answer) {
        answer = a
        if (label.text.toString() != a.label) label.text = a.label
        if (words.text.toString() != a.text) words.text = a.text
        words.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (a.text.length > 34) 18f else 22f)
        glass.glow = when (a.kind) {
            Answers.Kind.MATH -> Retro.RING[1]
            Answers.Kind.CONVERT, Answers.Kind.CLOCK -> Retro.RING[2]
            Answers.Kind.TIMER, Answers.Kind.CHANCE -> Retro.RING[0]
            Answers.Kind.DATE -> Retro.RING[4]
            Answers.Kind.WEB -> null
        }
        glass.glowX = 30 * d; glass.glowY = 26 * d
        invalidate()
        contentDescription = "${a.text}. ${a.label}"
    }

    fun clear() { answer = null }
}
