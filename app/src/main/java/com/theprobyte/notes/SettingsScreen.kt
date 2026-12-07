package com.theprobyte.notes

import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout

/** The pages of Settings. */
enum class SettingsPage(val title: String) {
    LOOK("Look"),
    FEEL("Lists and feel"),
    LABELS("Labels"),
    BACKUP("Backups"),
    STORAGE("Storage"),
    IMPORT("Import"),
    APP("Default notes app"),
    UPDATES("Updates"),
    HELP("Help"),
}

/** Every setting, and the words it can be found by. */
object SettingsIndex {
    class Entry(val page: SettingsPage, val key: String, val title: String, val words: String)

    val all = listOf(
        Entry(SettingsPage.LOOK, "wall", "Colours", "colour color wallpaper theme palette photo accent bloom"),
        Entry(SettingsPage.LOOK, "font", "Title font", "font typeface serif retro grotesk mono thin titles"),
        Entry(SettingsPage.LOOK, "black", "Pure black", "black dark amoled oled background"),
        Entry(SettingsPage.LOOK, "columns", "Board columns", "columns grid list one two cards board"),
        Entry(SettingsPage.LOOK, "previews", "Cards show", "cards preview short full titles only lines how much board"),
        Entry(SettingsPage.LOOK, "titles", "Short titles", "titles summary summarise summarize untitled name made auto cards"),
        Entry(SettingsPage.LOOK, "frost", "Frosted dock", "frosted glass blur dock bottom bar"),
        Entry(SettingsPage.FEEL, "ticked", "Ticked items to the bottom", "checklist list ticked checked bottom move"),
        Entry(SettingsPage.FEEL, "buzz", "Vibration", "haptics vibration buzz"),
        Entry(SettingsPage.FEEL, "snooze", "Snooze", "snooze reminder later notification evening minutes hour"),
        Entry(SettingsPage.LABELS, "labels", "Labels", "labels tags rename delete new"),
        Entry(SettingsPage.BACKUP, "auto", "Daily backups", "backup automatic folder daily syncthing"),
        Entry(SettingsPage.BACKUP, "last", "Last backup", "backup last result stopped failed worked error"),
        Entry(SettingsPage.BACKUP, "markdown", "Save everything as Markdown", "markdown md export folder files text obsidian all"),
        Entry(SettingsPage.BACKUP, "password", "Backup password", "backup password lock locked encrypt seal secret key"),
        Entry(SettingsPage.BACKUP, "save", "Save a backup", "backup save export zip file"),
        Entry(SettingsPage.BACKUP, "restore", "Restore from a backup", "restore import backup zip"),
        Entry(SettingsPage.STORAGE, "room", "Storage", "storage space room size big photos gifs voice database disk full"),
        Entry(SettingsPage.STORAGE, "biggest", "Biggest notes", "biggest largest notes size storage space"),
        Entry(SettingsPage.STORAGE, "clear", "Clear old history", "clear history versions old storage space delete"),
        Entry(SettingsPage.IMPORT, "keep", "Import from Google Keep", "keep google takeout import zip bring over"),
        Entry(SettingsPage.IMPORT, "markdown", "Markdown or text files", "import markdown md text txt files folder obsidian bring in"),
        Entry(SettingsPage.IMPORT, "pdf", "PDFs", "import pdf samsung notes old phone files bring in"),
        Entry(SettingsPage.APP, "role", "Default notes app", "default notes app role lock screen stylus new note"),
        Entry(SettingsPage.UPDATES, "update", "Updates", "update check new version release download install latest"),
        Entry(SettingsPage.HELP, "gestures", "Gestures", "gestures hold swipe drag pull lower reach hidden tips how merge recent reminder"),
        Entry(SettingsPage.HELP, "crash", "Crash log", "crash log error bug claude"),
        Entry(SettingsPage.HELP, "smooth", "Show smoothness", "smoothness smooth frames fps jank slow lag meter performance"),
    )

    fun search(q: String): List<Entry> {
        val words = Search.fold(q).split(' ').filter { it.isNotBlank() }
        return all.filter { e ->
            val hay = Search.fold(e.title + " " + e.words + " " + e.page.title)
            words.all { hay.contains(it) }
        }
    }
}

/** Shared bits for Settings pages: rounded groups of rows with hairlines between, glass tiles and cards (as in Vault). */
object SettingsUi {
    fun group(ctx: Context, rows: List<View>): LinearLayout {
        val d = ctx.resources.displayMetrics.density
        val g = Ui.vbox(ctx)
        g.background = Glass(22 * d, d)
        g.setPadding((18 * d).toInt(), (2 * d).toInt(), (14 * d).toInt(), (2 * d).toInt())
        for ((i, r) in rows.withIndex()) {
            if (i > 0) g.addView(View(ctx).apply { setBackgroundColor(Retro.withAlpha(Retro.INK, 0.08f)) }, Ui.lp(h = d.toInt().coerceAtLeast(1)))
            if (r is LinearLayout && r.minimumHeight == 0) r.minimumHeight = (58 * d).toInt()
            g.addView(r, Ui.lp())
        }
        return g
    }

    /** A row that opens something: a "›" on the right. */
    fun link(ctx: Context, title: String, sub: String?, onClick: (View) -> Unit): LinearLayout =
        Ui.row(ctx, title, sub, Ui.text(ctx, "›", 22f, Fonts.body, Retro.DIM), onClick)

    /** A page of Settings as a glass tile, lit from inside in its icon's colour: the icon, the name, and how it's set. */
    fun tile(ctx: Context, glyph: Glyphs.G, color: Int, name: String, blurb: String, onClick: (View) -> Unit): View {
        val d = ctx.resources.displayMetrics.density
        val t = Ui.vbox(ctx)
        t.background = Glass(24 * d, d).apply { glow = color; glowX = 31 * d; glowY = 31 * d }
        t.setPadding((16 * d).toInt(), (16 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
        t.minimumHeight = (132 * d).toInt()
        t.addView(GlyphView(ctx, glyph, color), LinearLayout.LayoutParams((30 * d).toInt(), (30 * d).toInt()))
        // Space, not a plain View: a plain one measures to all the room offered, and the tiles could grow to the screen's height.
        t.addView(android.widget.Space(ctx), LinearLayout.LayoutParams(1, 0, 1f).apply { topMargin = (14 * d).toInt() })
        t.addView(Ui.text(ctx, name, 16f, Fonts.bodyMedium, Retro.INK).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END })
        t.addView(Ui.text(ctx, blurb, 12.5f, Fonts.body, Retro.DIM).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, Ui.lp(top = (2 * d).toInt()))
        Ui.pressable(t, 0.96f)
        t.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onClick(it) }
        return t
    }

    /** A status card at the top of Settings: something big to read ([big]), then what it is and how it's going. */
    fun card(ctx: Context, big: View, name: String, blurb: String, glow: Int? = null, onClick: (View) -> Unit): View {
        val d = ctx.resources.displayMetrics.density
        val t = Ui.vbox(ctx)
        t.background = Glass(24 * d, d, null, Glass.Depth.FLOAT).apply { this.glow = glow; glowX = 38 * d; glowY = 36 * d }
        t.setPadding((16 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
        t.addView(big)
        t.addView(Ui.text(ctx, name, 14f, Fonts.bodyMedium, Retro.INK).apply { isSingleLine = true })
        t.addView(Ui.text(ctx, blurb, 12.5f, Fonts.body, Retro.DIM).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END }, Ui.lp(top = (1 * d).toInt()))
        Ui.pressable(t, 0.96f)
        t.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onClick(it) }
        return t
    }

    /** Brings a setting to your eye after a search: it glows mustard, then fades. */
    fun pulse(v: View) {
        val d = v.resources.displayMetrics.density
        val bg = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 14 * d; setColor(Retro.withAlpha(Retro.MUSTARD, 0.28f)) }
        v.background = bg
        val a = android.animation.ValueAnimator.ofInt(255, 0)
        a.duration = 1500
        a.addUpdateListener { bg.alpha = it.animatedValue as Int }
        a.start()
        Buzz.buzz(v, Buzz.Kind.SOFT)
    }

    fun ago(t: Long): String = if (t <= 0L) "never" else Ago.say(t)
}

/** A line drawing from [Glyphs], in one colour, for a Settings tile. */
class GlyphView(ctx: Context, private val g: Glyphs.G, color: Int) : View(ctx) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        strokeWidth = 1.8f * resources.displayMetrics.density
    }

    override fun onDraw(c: android.graphics.Canvas) {
        Glyphs.draw(c, g, width / 2f, height / 2f, width.toFloat(), paint)
    }
}

/**
 * The colours in use now, as Bloom's stripe (the strongest deepened, then the strongest three), with
 * red after a gap: so they can be checked against Bloom's home screen.
 */
class InUse(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val clip = android.graphics.Path()
    private val rf = android.graphics.RectF()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((4 * 26 * d + 22 * d).toInt(), (24 * d).toInt())

    override fun onDraw(c: android.graphics.Canvas) {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(Retro.MUSTARD, hsv)
        hsv[2] *= 0.61f
        val stripe = intArrayOf(android.graphics.Color.HSVToColor(hsv), Retro.MUSTARD, Retro.TEAL, Retro.ORANGE)
        val seg = 26 * d
        val cy = height / 2f
        rf.set(d, cy - 4 * d, d + 4 * seg, cy + 4 * d)
        clip.reset()
        clip.addRoundRect(rf, 4 * d, 4 * d, android.graphics.Path.Direction.CW)
        c.save()
        c.clipPath(clip)
        for ((k, col) in stripe.withIndex()) {
            paint.color = col
            c.drawRect(d + k * seg, rf.top, d + (k + 1) * seg, rf.bottom, paint)
        }
        c.restore()
        paint.color = Retro.BRICK
        c.drawCircle(rf.right + 15 * d, cy, 5 * d, paint)
    }
}

/** Settings: two cards that say how things are, then every page as a glass tile, two by two. Search is in the dock. */
@SuppressLint("ViewConstructor")
class SettingsScreen(host: MainActivity) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)
    private val list = Ui.vbox(context)
    private val search = Ui.input(context, "Search settings")
    private var built = false

    init {
        val head = Ui.vbox(context)
        head.setPadding((4 * d).toInt(), (28 * d).toInt(), 0, (18 * d).toInt())
        head.addView(Ui.title(context, "Settings", 36f))
        head.addView(Ui.text(context, "Notes ${BuildInfo.version(context)} · only ever online for its own updates", 13f, Fonts.body, Retro.DIM), Ui.lp(top = (2 * d).toInt()))
        page.content.setPadding((14 * d).toInt(), 0, (14 * d).toInt(), (10 * d).toInt())
        page.content.addView(head, Ui.lp())
        page.content.addView(list, Ui.lp())

        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        search.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_FULLSCREEN
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = build(false)
        })
        search.setOnEditorActionListener { _, _, _ -> host.hideKeyboard(); true }
        val lead = GlyphTap(context, Glyphs.G.SEARCH, Retro.DIM) { host.showKeyboard(search) }
        val pill = Ui.pill(context, null, search)
        pill.addView(lead, 0, LinearLayout.LayoutParams((26 * d).toInt(), (40 * d).toInt()).apply { rightMargin = (6 * d).toInt() })
        pill.minimumHeight = (52 * d).toInt()
        bar.addView(pill, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() {
        // Things can change while away (an update found, the notes role given): it always rebuilds.
        build(!built)
        built = true
    }

    override fun onBack(): Boolean {
        if (search.text.isNotEmpty()) { search.setText(""); host.hideKeyboard(); return true }
        return false
    }

    /** Types into search, as you would (for screenshots). */
    fun demoSearch(q: String) = search.setText(q)

    private fun open(p: SettingsPage, focus: String? = null) { host.hideKeyboard(); host.push(SettingsPageScreen(host, p, focus)) }

    private fun build(animate: Boolean) {
        list.removeAllViews()
        val q = search.text.toString().trim()
        if (q.isNotEmpty()) {
            val hits = SettingsIndex.search(q)
            if (hits.isEmpty()) {
                list.addView(Ui.text(context, "Nothing matches “$q”", 15f, Fonts.body, Retro.DIM), Ui.lp(bottom = (12 * d).toInt()))
                return
            }
            val rows = hits.map { e -> SettingsUi.link(context, e.title, e.page.title) { open(e.page, e.key) } }
            list.addView(SettingsUi.group(context, rows), Ui.lp(bottom = (10 * d).toInt()))
            Motion.enter(rows, step = 22L)
            return
        }
        val prefs = NotesApp.prefs(context)
        val parts = ArrayList<View>()
        val notes = Store.all().filter { !it.inTrash }

        // How things are: your notes (backed up when?), and which version this is.
        val cards = Ui.hbox(context)
        cards.gravity = Gravity.TOP
        val count = Ui.text(context, "${notes.size}", 34f, Fonts.display, Retro.INK)
        count.post { Motion.count(count, (notes.size - 30).coerceAtLeast(0), notes.size) }
        val last = prefs.lastBackup
        val backedUp = prefs.backupFolder != null && System.currentTimeMillis() - last < 3 * 86_400_000L
        cards.addView(SettingsUi.card(context, count, if (notes.size == 1) "Note" else "Notes",
            if (prefs.backupFolder == null) "Not backed up yet" else if (prefs.backupProblem.isNotEmpty()) "Backups have stopped" else "Backed up " + SettingsUi.ago(last),
            if (backedUp && prefs.backupProblem.isEmpty()) Retro.TEAL else Retro.BRICK) { open(SettingsPage.BACKUP) },
            LinearLayout.LayoutParams(0, Ui.MATCH, 1f).apply { rightMargin = (10 * d).toInt() })
        val ver = Ui.text(context, BuildInfo.version(context), 22f, Fonts.display, Retro.INK).apply { setPadding(0, (8 * d).toInt(), 0, (6 * d).toInt()) }
        val f = Updater.found
        cards.addView(SettingsUi.card(context, ver, "Updates", if (f != null) "0.1.${f.build} is ready" else "Checked " + SettingsUi.ago(prefs.lastUpdateCheck),
            if (f != null) Retro.MUSTARD else null) { open(SettingsPage.UPDATES) },
            LinearLayout.LayoutParams(0, Ui.MATCH, 1f))
        list.addView(cards, Ui.lp(bottom = (10 * d).toInt()))
        parts.add(cards)

        val role = Roles.state(context)
        val tiles = listOfNotNull(
            SettingsUi.tile(context, Glyphs.G.EYE, Retro.ORANGE, "Look", if (prefs.wallColors) "Colours from your wallpaper" else "Colours, font, columns") { open(SettingsPage.LOOK) },
            SettingsUi.tile(context, Glyphs.G.CHECKLIST, Retro.AVOCADO, "Lists and feel", (if (prefs.tickedToBottom) "Ticked items go down" else "Ticked items stay") + " · vibration") { open(SettingsPage.FEEL) },
            SettingsUi.tile(context, Glyphs.G.LABEL, Retro.MUSTARD, "Labels", when (Store.labels.size) { 0 -> "None yet"; 1 -> "1 label"; else -> "${Store.labels.size} labels" }) { open(SettingsPage.LABELS) },
            SettingsUi.tile(context, Glyphs.G.RESTORE, Retro.TEAL, "Backups", if (prefs.backupFolder == null) "Off · pick a folder" else "Every day · " + (Backup.folderName(context) ?: "your folder")) { open(SettingsPage.BACKUP) },
            SettingsUi.tile(context, Glyphs.G.DOWNLOAD, Retro.AVOCADO, "Import", "Google Keep, PDFs, Markdown or text") { open(SettingsPage.IMPORT) },
            // Only where the phone offers a notes app to choose.
            if (role == Roles.State.NONE) null else SettingsUi.tile(context, Glyphs.G.NOTE, Retro.MUSTARD, "Default notes app", if (role == Roles.State.HELD) "Notes is yours" else "Tap to choose Notes") { open(SettingsPage.APP) },
            SettingsUi.tile(context, Glyphs.G.LAYERS, Retro.TEAL, "Storage", "What takes up room") { open(SettingsPage.STORAGE) },
            SettingsUi.tile(context, Glyphs.G.CODE, Retro.ORANGE, "Help", "About, crash log") { open(SettingsPage.HELP) },
        )
        for (i in tiles.indices step 2) {
            val row = Ui.hbox(context)
            row.gravity = Gravity.TOP
            row.addView(tiles[i], LinearLayout.LayoutParams(0, Ui.MATCH, 1f).apply { rightMargin = (10 * d).toInt() })
            row.addView(tiles.getOrNull(i + 1) ?: View(context), LinearLayout.LayoutParams(0, Ui.MATCH, 1f))
            list.addView(row, Ui.lp(bottom = (10 * d).toInt()))
            parts.add(row)
        }
        if (animate) Motion.enter(parts)
    }
}

/** Whether Android offers the notes-app role here, and whether Notes has it. */
object Roles {
    const val NOTES = "android.app.role.NOTES"
    enum class State { HELD, AVAILABLE, NONE }

    fun state(ctx: Context): State {
        val rm = ctx.getSystemService(RoleManager::class.java) ?: return State.NONE
        return try {
            when {
                !rm.isRoleAvailable(NOTES) -> State.NONE
                rm.isRoleHeld(NOTES) -> State.HELD
                else -> State.AVAILABLE
            }
        } catch (e: Exception) { State.NONE }
    }
}

/** One page of Settings. [focus] is a setting to scroll to and pulse (from search). */
@SuppressLint("ViewConstructor")
class SettingsPageScreen(host: MainActivity, private val which: SettingsPage, private val focus: String? = null) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)
    private val list = Ui.vbox(context)
    private val keyed = HashMap<String, View>()
    private val prefs = NotesApp.prefs(context)
    private val main = Handler(Looper.getMainLooper())
    private var built = false

    // Updates: what it says, and the button (Check, then Update, then its progress).
    private val updateWords = Ui.text(context, "", 13.5f, Fonts.body, Retro.DIM).apply { fontFeatureSettings = "tnum" }
    private val updateRing = RingView(context)
    private val updateButton = Ui.button(context, "Check for updates", filled = true, glyph = Glyphs.G.DOWNLOAD) { updateTapped() }.apply { fontFeatureSettings = "tnum" }

    init {
        val head = Ui.vbox(context)
        head.setPadding((4 * d).toInt(), (28 * d).toInt(), 0, (18 * d).toInt())
        head.addView(Ui.title(context, which.title, 30f))
        page.content.setPadding((14 * d).toInt(), 0, (14 * d).toInt(), (10 * d).toInt())
        page.content.addView(head, Ui.lp())
        page.content.addView(list, Ui.lp())
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        bar.addView(Ui.text(context, "Settings", 14f, Fonts.body, Retro.DIM), LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (14 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() {
        build()
        if (!built) {
            built = true
            Motion.enter((0 until list.childCount).map { list.getChildAt(it) })
            focus?.let { k -> keyed[k]?.let { v -> postDelayed({
                var y = 0
                var p: View? = v
                while (p != null && p !== page.scroll) { y += p.top; p = p.parent as? View }
                page.scroll.smoothScrollTo(0, (y - 140 * d).toInt().coerceAtLeast(0))
                SettingsUi.pulse(v)
            }, 360) } }
            if (which == SettingsPage.UPDATES && Updater.found == null && !Updater.busy && focus == "check") updateTapped()
        }
    }

    private fun keep(key: String, v: View): View { keyed[key] = v; return v }

    /** A small glass pill at the end of a row, for something done to it (Turn off, Pick again). */
    private fun smallPill(word: String, color: Int = Retro.INK, run: () -> Unit): View {
        val t = Ui.text(context, word, 13.5f, Fonts.bodyMedium, color)
        t.gravity = Gravity.CENTER
        t.setPadding((14 * d).toInt(), (7 * d).toInt(), (14 * d).toInt(), (7 * d).toInt())
        t.background = Lens(d)
        Ui.pressable(t)
        t.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); run() }
        return t
    }

    private fun note(text: String): View = Ui.text(context, text, 13f, Fonts.body, Retro.DIM).apply {
        setPadding((6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt(), (14 * d).toInt())
    }

    private fun gap() = list.addView(View(context), Ui.lp(h = (12 * d).toInt()))
    private fun group(vararg rows: View) = list.addView(SettingsUi.group(context, rows.toList()), Ui.lp())
    private fun padded(v: View, bottom: Float = 14f) = v.apply { setPadding(0, (14 * d).toInt(), 0, (bottom * d).toInt()) }

    private fun build() {
        list.removeAllViews()
        keyed.clear()
        when (which) {
            SettingsPage.LOOK -> look()
            SettingsPage.FEEL -> feel()
            SettingsPage.LABELS -> labels()
            SettingsPage.BACKUP -> backups()
            SettingsPage.STORAGE -> storage()
            SettingsPage.IMPORT -> import()
            SettingsPage.APP -> role()
            SettingsPage.UPDATES -> updates()
            SettingsPage.HELP -> help()
        }
    }

    // ---- Look ----

    /** Colourful notes turned on: every note with no colour gets one, neighbours on the board unlike; the pill takes them off again. */
    private fun colourAll() {
        val plain = Store.all().filter { it.color == 0 && it.sealed == null }.sortedWith(compareByDescending<Note> { it.pinned }.thenByDescending { it.edited })
        if (plain.isEmpty()) { host.note("Every note has a colour already"); return }
        val recent = ArrayDeque<Int>()
        for (n in plain) {
            n.color = NoteColor.pick(recent)
            recent.addLast(n.color); if (recent.size > 2) recent.removeFirst()
            Store.put(context, n, touch = false)
        }
        host.undo.show(if (plain.size == 1) "Coloured 1 note" else "Coloured ${plain.size} notes", forMs = 8000L) {
            for (n in plain) { n.color = 0; Store.put(context, n, touch = false) }
        }
    }

    private fun look() {
        group(keep("wall", padded(Ui.pillsRow(context, "Colours", listOf("Bloom's", "Wallpaper"), if (prefs.wallColors) 1 else 0) { v ->
            val on = v == 1
            if (on == prefs.wallColors) return@pillsRow
            val photo = prefs.wallPhotoColors
            when {
                !on -> { prefs.wallColors = false; Retro.applyRing(null); host.recreateToSettings(SettingsPage.LOOK) }
                photo != null -> { prefs.wallColors = true; Retro.applyRing(photo); host.recreateToSettings(SettingsPage.LOOK) }
                else -> pickWall()
            }
        }, 8f)),
            Ui.row(context, "In use now", null, InUse(context)),
            *(if (prefs.wallColors) arrayOf(keep("photo", SettingsUi.link(context, "Wallpaper photo", "Pick it again after changing your wallpaper") { pickWall() })) else emptyArray()))
        list.addView(note("Wallpaper asks for the photo on your home screen, then takes its colours the way Bloom does, background included. Only the colours are kept, never the photo. Red still means danger."), Ui.lp())
        group(keep("font", padded(Ui.pillsRow(context, "Title font", Fonts.NAMES, prefs.appFont.coerceIn(0, Fonts.NAMES.size - 1), { Fonts.face(it) }) { v ->
            if (v == prefs.appFont) return@pillsRow
            prefs.appFont = v
            host.recreateToSettings(SettingsPage.LOOK)
        })))
        list.addView(note("For titles and headings, as in Bloom. What you write stays in Outfit."), Ui.lp())
        group(
            keep("columns", padded(Ui.pillsRow(context, "Board", listOf("2 across", "1 across", "Lines"), if (prefs.compact) 2 else if (prefs.columns == 1) 1 else 0) { i ->
                if (i == 2) prefs.compact = true else { prefs.compact = false; prefs.columns = if (i == 1) 1 else 2 }
            })),
            keep("previews", padded(Ui.pillsRow(context, "Cards show", Preview.NAMES, prefs.cardPreview) { i -> prefs.cardPreview = i })),
            keep("titles", Ui.row(context, "Short titles", "A note with no title gets a short one on its card, from its first words",
                Toggle(context, prefs.madeTitles) { v -> prefs.madeTitles = v })),
            keep("colourful", Ui.row(context, "Colourful notes", "Each new note gets a colour of its own. Turning it on colours every note that has none",
                Toggle(context, prefs.colourful) { v -> prefs.colourful = v; if (v) colourAll() })),
            keep("black", Ui.row(context, "Pure black", "The darkest look. Notes redraws itself to switch",
                Toggle(context, prefs.pureBlack) { v -> prefs.pureBlack = v; Retro.pureBlack(v); host.recreateToSettings(SettingsPage.LOOK) })),
            keep("frost", Ui.row(context, "Frosted dock", "Notes scroll under the bottom bar, softly blurred",
                Toggle(context, prefs.frostedDock) { v -> prefs.frostedDock = v; Page.frosted = v; Page.refreshAll(host.window.decorView) })),
        )
    }

    private fun pickWall() {
        host.pickPhoto { uri ->
            if (uri == null) { build(); return@pickPhoto }
            host.note("Reading its colours…")
            Thread {
                val colors = try { WallPalette.fromPhoto(context, uri) } catch (e: Exception) { null }
                main.post {
                    if (colors == null) {
                        host.note("That photo is mostly greys, so Notes keeps Bloom's colours")
                        build()
                        return@post
                    }
                    prefs.wallPhotoColors = colors
                    prefs.wallColors = true
                    Retro.applyRing(colors)
                    host.recreateToSettings(SettingsPage.LOOK)
                }
            }.start()
        }
    }

    // ---- Lists and feel ----

    private fun feel() {
        group(
            keep("ticked", Ui.row(context, "Ticked items to the bottom", "They gather under “3 ticked”, which folds away",
                Toggle(context, prefs.tickedToBottom) { v -> prefs.tickedToBottom = v })),
            keep("buzz", padded(Ui.pillsRow(context, "Vibration", listOf("Off", "One buzz", "Stronger"), prefs.haptics.coerceIn(0, 2)) { i ->
                prefs.haptics = i
                Buzz.buzz(list, Buzz.Kind.CONFIRM)
            })),
            // How long a reminder's Snooze puts it off (its button in the shade says so).
            keep("snooze", padded(Ui.pillsRow(context, "Snooze", Reminders.SNOOZES, prefs.snooze) { i -> prefs.snooze = i })),
        )
        list.addView(note("In a list, hold an item's circle to move it, or slide it sideways to tuck it under the one above. Enter starts the next item."), Ui.lp())
    }

    // ---- Labels ----

    private fun labels() {
        val rows = ArrayList<View>()
        for (l in Store.labels) {
            val n = Store.all().count { !it.inTrash && it.labels.any { x -> x.equals(l, true) } }
            val col = Store.labelColor(l)
            rows.add(SettingsUi.link(context, l, (if (n == 1) "1 note" else "$n notes") + (if (col != 0) " · " + NoteColor.NAMES[col] else "")) { editLabel(l) })
        }
        if (rows.isNotEmpty()) list.addView(keep("labels", SettingsUi.group(context, rows)), Ui.lp())
        else list.addView(keep("labels", note("No labels yet. Make one here, or from a note's labels.")), Ui.lp())
        gap()
        list.addView(Ui.button(context, "New label", filled = true, glyph = Glyphs.G.PLUS) { newLabel() }, Ui.lp(h = (52 * d).toInt()))
        list.addView(note("Renaming a label renames it on every note. Deleting one takes it off them, and can be undone. A label can have a colour: its chips are lit in it."), Ui.lp())
    }

    private fun sheet(): Sheet {
        val s = Sheet(context)
        addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        return s
    }

    private fun newLabel() {
        val s = sheet()
        s.body.addView(Ui.title(context, "New label", 24f), Ui.lp(bottom = (12 * d).toInt()))
        val name = Ui.input(context, "Name")
        s.body.addView(Ui.pill(context, null, name).apply { setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt()) }, Ui.lp(bottom = (14 * d).toInt()))
        s.body.addView(Ui.button(context, "Make it", filled = true, glyph = Glyphs.G.LABEL) {
            val t = name.text.toString().trim()
            if (t.isEmpty()) { Ui.shake(name); return@button }
            if (Store.addLabel(t) == null) { host.note("There's already a label called $t"); return@button }
            s.close(); host.hideKeyboard(); build()
        }, Ui.lp(h = (52 * d).toInt()))
        s.open()
        host.showKeyboard(name)
    }

    private fun editLabel(label: String) {
        val s = sheet()
        s.body.addView(Ui.title(context, label, 24f), Ui.lp(bottom = (12 * d).toInt()))
        val name = Ui.input(context, "Name")
        name.setText(label)
        s.body.addView(Ui.pill(context, "Name", name), Ui.lp(bottom = (14 * d).toInt()))
        // Its colour: its chips on cards are lit in it, and notes with no colour of their own take a little of it.
        s.body.addView(Ui.label(context, "Colour"), Ui.lp(bottom = (8 * d).toInt()))
        s.body.addView(Sheets.swatches(context, Store.labelColor(label)) { c -> Store.setLabelColor(label, c); build() }, Ui.lp(bottom = (16 * d).toInt()))
        val row = Ui.hbox(context)
        row.addView(HoldPill(context, "Hold to delete", Retro.BRICK, 600L, { host.note(it) }) {
            val at = Store.labels.indexOf(label)
            val had = Store.all().filter { n -> n.labels.any { it.equals(label, true) } }.map { it.id }
            Store.deleteLabel(context, label)
            s.close(); host.hideKeyboard(); build()
            host.undo.show("Deleted $label") { Store.restoreLabel(context, label, at, had); build() }
        }.apply { glyph = Glyphs.G.TRASH }, LinearLayout.LayoutParams(0, (52 * d).toInt(), 1f).apply { rightMargin = (10 * d).toInt() })
        row.addView(Ui.button(context, "Rename", filled = true) {
            val t = name.text.toString().trim()
            if (t.isEmpty() || t == label) { s.close(); return@button }
            Store.renameLabel(context, label, t)
            s.close(); host.hideKeyboard(); build()
        }, LinearLayout.LayoutParams(0, (52 * d).toInt(), 1f))
        s.body.addView(row, Ui.lp())
        s.open()
    }

    // ---- Backups ----

    private fun backups() {
        val folder = Backup.folderName(context)
        val last = prefs.lastBackup
        if (folder == null && prefs.backupFolder != null) {
            // The folder is set but can't be reached any more (deleted, or the permission taken back).
            group(
                keep("auto", SettingsUi.link(context, "Daily backups: the folder is gone", "Pick a folder again, and backups carry on") { pickFolder() }),
                keep("last", Ui.row(context, "Last backup", Backup.lastResult(context) + if (last > 0) " · last worked " + SettingsUi.ago(last) else "")),
            )
        } else if (folder == null) {
            group(keep("auto", SettingsUi.link(context, "Daily backups: off", "Pick a folder once (Syncthing's, say); Notes saves every note there each day and keeps 7, with each photo kept once beside them") { pickFolder() }))
        } else {
            val problem = prefs.backupProblem
            group(
                keep("auto", Ui.row(context, "Daily backups: on", "To $folder",
                    smallPill("Turn off") { prefs.backupFolder = null; prefs.backupProblem = ""; host.note("Daily backups are off"); build() })),
                // How the last one went, in plain words (and the way to fix it, if it didn't work).
                keep("last", if (problem.isEmpty()) Ui.row(context, "Last backup", Backup.lastResult(context))
                else Ui.row(context, "Last backup didn't work", Backup.lastResult(context) + " · tried " + SettingsUi.ago(prefs.backupTried),
                    smallPill("Pick again", Retro.BRICK) { pickFolder() })),
                SettingsUi.link(context, "Back up now", null) {
                    host.note("Backing up…")
                    Backup.auto(context, force = true) { ok -> host.note(if (ok == true) "Backed up" else if (ok == null) "A backup is being written already" else BackupStatus.words(prefs.backupProblem)); build() }
                },
                SettingsUi.link(context, "Change folder", null) { pickFolder() },
            )
        }
        list.addView(note("Pick a folder a sync app keeps off the phone, so the backup survives losing it."), Ui.lp())
        // The backup password: locked notes go into backups sealed with it.
        val has = Backup.hasPassword(context)
        val waiting = Backup.waiting().size
        val rows = ArrayList<View>()
        rows.add(keep("password", if (!has) SettingsUi.link(context, "Backup password", "Set one, and locked notes go into backups sealed with it") { setPassword() }
            else Ui.row(context, "Backup password: set", "Locked notes go into backups sealed with it", Ui.link(context, "Change", Retro.DIM) { setPassword() })))
        if (has) rows.add(SettingsUi.link(context, "Stop using it", "Locked notes go into backups readable again") {
            val was = Backup.clearPassword(context)
            build()
            host.undo.show("Backup password taken off") { Backup.putPassword(context, was); build() }
        })
        if (waiting > 0) rows.add(keep("waiting", SettingsUi.link(context, if (waiting == 1) "1 locked note waits for its password" else "$waiting locked notes wait for their password",
            "Restored from a backup: type that backup's password to open them") { openWaiting() }))
        group(*rows.toTypedArray())
        list.addView(note(if (!has) "Locked notes are readable in backups until you set a password."
            else "Keep it somewhere safe: Notes can't get it back, and without it locked notes in backups stay sealed. Each backup keeps the password it was made with."), Ui.lp())
        group(
            keep("save", SettingsUi.link(context, "Save a backup…", "One zip with every note, photo, setting and the last 7 days of history, wherever you pick") { saveCopy() }),
            keep("restore", SettingsUi.link(context, "Restore from a backup…", "Adds what's missing; a note in both keeps the newer copy. Your settings come back too") { restore() }),
        )
        gap()
        group(keep("markdown", SettingsUi.link(context, "Save everything as Markdown…", "One .md file per note in a folder you pick, photos and voice notes beside them") { Export.saveAll(host) }))
        list.addView(note("Readable by any notes app, for keeping or moving elsewhere. Locked notes go too only if you unlock with your fingerprint as it starts."), Ui.lp())
        // A copy of every note kept as each update first opens (Safety): any note missing since can come back.
        val safe = Store.safetyAt(context)
        if (safe > 0L) {
            gap()
            group(keep("safety", SettingsUi.link(context, "Notes from before an update", "Each update first keeps a copy of every note (the last 3). Bring back any missing since the newest, " + SettingsUi.ago(safe)) {
                Store.bringBack(context) { back ->
                    if (back.isEmpty()) host.note("Nothing's missing: every note from then is here")
                    else host.undo.show(if (back.size == 1) "Brought back 1 note" else "Brought back ${back.size} notes") { for (n in back) Store.deleteForever(context, n) }
                }
            }))
        }
    }

    /** A sheet for a password: its words, the field (and a second to type it again), and the button. */
    private fun passwordSheet(title: String, words: String, twice: Boolean, button: String, onClosed: () -> Unit = {},
                              go: (Sheet, android.widget.EditText, android.widget.EditText?) -> Unit): Sheet {
        val s = Sheet(context, onClosed)
        addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        s.body.addView(Ui.title(context, title, 24f), Ui.lp(bottom = (8 * d).toInt()))
        s.body.addView(Ui.text(context, words, 14f, Fonts.body, Retro.DIM), Ui.lp(bottom = (14 * d).toInt()))
        val one = Ui.input(context, "Password", secret = true)
        s.body.addView(Ui.pill(context, null, one).apply { setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt()) }, Ui.lp(bottom = (10 * d).toInt()))
        val two = if (twice) Ui.input(context, "Once more", secret = true).also {
            s.body.addView(Ui.pill(context, null, it).apply { setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt()) }, Ui.lp(bottom = (10 * d).toInt()))
        } else null
        s.body.addView(Ui.button(context, button, filled = true, glyph = Glyphs.G.LOCK) { go(s, one, two) }, Ui.lp(h = (52 * d).toInt(), top = (4 * d).toInt()))
        s.open()
        host.showKeyboard(one)
        return s
    }

    /** The password's characters, taken out of the field and wiped from it. */
    private fun take(e: android.widget.EditText): CharArray {
        val t = e.text
        val out = CharArray(t.length) { t[it] }
        t.clear()
        return out
    }

    private fun setPassword() {
        passwordSheet("Backup password", "Locked notes go into backups sealed with it, so a backup opened on a new phone asks for it. " +
            "Notes keeps only a key made from it, never the password, and can't get it back for you.", true, "Use it") { s, one, two ->
            if (one.text.length < 8) { Ui.shake(one); host.note("At least 8 characters"); return@passwordSheet }
            if (two != null && two.text.toString() != one.text.toString()) { Ui.shake(two); host.note("The two don't match"); return@passwordSheet }
            val pw = take(one)
            two?.text?.clear()
            host.hideKeyboard()
            s.close()
            host.note("Making its key…")
            Thread {
                val ok = try { Backup.setPassword(context, pw) } catch (e: Exception) { false }
                main.post {
                    host.note(if (ok) "Set. Locked notes are sealed from the next backup on" else "Couldn't keep it on this phone")
                    build()
                    // The next backup seals them now, rather than tomorrow.
                    if (ok && prefs.backupFolder != null) Backup.auto(context, force = true) { build() }
                }
            }.start()
        }
    }

    private fun openWaiting() {
        val n = Backup.waiting().size
        passwordSheet("Locked notes", (if (n == 1) "1 locked note" else "$n locked notes") + " came from a backup sealed with its password. Type it to open them here.",
            false, "Open them") { s, one, _ ->
            if (one.text.isEmpty()) { Ui.shake(one); return@passwordSheet }
            val pw = take(one)
            host.note("Opening…")
            Backup.openWaiting(context, pw) { opened, left ->
                if (opened == 0) { Ui.shake(one); host.note("That isn't the password"); return@openWaiting }
                host.hideKeyboard()
                s.close()
                host.note("Opened $opened" + if (left > 0) ", $left still wait for another password" else "")
                build()
            }
        }
    }

    private fun pickFolder() {
        host.openFolder { uri ->
            if (uri == null) return@openFolder
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (e: Exception) { }
            prefs.backupFolder = uri.toString()
            prefs.backupSince = System.currentTimeMillis()
            prefs.backupProblem = ""
            build()
            host.note("Backing up…")
            Backup.auto(context, force = true) { ok -> host.note(if (ok == true) "Backed up. It happens every day from now on" else BackupStatus.words(prefs.backupProblem)); build() }
        }
    }

    private fun saveCopy() {
        host.createFile(Backup.fileName(), "application/zip") { uri ->
            if (uri == null) return@createFile
            host.note("Saving…")
            Backup.saveCopy(context, uri) { n -> host.note(if (n != null) "Saved $n notes" else "Couldn't save there") }
        }
    }

    private fun restore() {
        host.openFile("application/zip") { uri ->
            if (uri == null) return@openFile
            host.note("Reading the backup…")
            val folder = prefs.backupFolder?.let { Uri.parse(it) }
            Thread {
                val got = try { Backup.read(context, uri) } catch (e: Exception) { null }
                // A daily backup's photos are in the folder beside it: the backup folder here, if it's that one.
                if (got != null && folder != null) Backup.fetchMedia(context, folder, got)
                main.post {
                    if (got == null || got.notes.isEmpty()) { host.note("That isn't a Notes backup"); return@post }
                    if (got.missing.isEmpty()) { unseal(got); return@post }
                    // Its photos and voice notes are elsewhere: the folder it came from is asked for once.
                    host.undo.note("Now pick the folder the backup is in, so its photos come too", 4000L)
                    host.openFolder { tree ->
                        if (tree == null || tree == Uri.EMPTY) { unseal(got); return@openFolder }
                        Thread {
                            Backup.fetchMedia(context, tree, got)
                            main.post { unseal(got) }
                        }.start()
                    }
                }
            }.start()
        }
    }

    /**
     * Locked notes sealed with the backup's password: asked for in a sheet. Without it (or with the wrong
     * one) they come in still sealed, kept until it's typed in Settings › Backups, never dropped.
     */
    private fun unseal(got: Backup.Read) {
        val n = got.sealed
        if (n == 0) { restored(got); return }
        var done = false
        passwordSheet("Locked notes in it", (if (n == 1) "1 locked note is" else "$n locked notes are") + " sealed with the backup's password. " +
            "Type it to open them here, or pull this down to keep them sealed and open them later in Settings › Backups.", false, "Open them",
            onClosed = { if (!done) { done = true; restored(got) } }) { s, one, _ ->
            if (one.text.isEmpty()) { Ui.shake(one); return@passwordSheet }
            val pw = take(one)
            host.note("Opening…")
            Thread {
                val ok = try { Backup.openRead(context, got, pw) } catch (e: Exception) { false }
                main.post {
                    if (!ok) { Ui.shake(one); host.note("That isn't the password"); return@post }
                    host.hideKeyboard()
                    done = true
                    s.close()
                    restored(got)
                }
            }.start()
        }
    }

    /** A backup that's been read goes in; the pill says what came. */
    private fun restored(got: Backup.Read) {
        val r = Backup.merge(context, got)
        Reminders.scheduleAll(context)
        val lost = if (got.missing.isEmpty()) "" else " (${got.missing.size} photos or voice notes weren't found)"
        val sealed = got.sealed
        if (sealed > 0) {
            host.undo.show("Added ${r.added}, brought ${r.updated} up to date; $sealed locked notes wait for their password", "Open", forMs = 7000L) { openWaiting() }
            build()
            if (Backup.restoreSettings(context, got)) postDelayed({ host.recreateToSettings(SettingsPage.BACKUP) }, 7400)
            return
        }
        host.undo.note((if (r.added == 0 && r.updated == 0) "Everything in it is here already" else "Added ${r.added}, brought ${r.updated} up to date") + lost, 4000L)
        build()
        // Its settings come back too; a new look needs Notes to redraw itself, once the pill's been read.
        if (Backup.restoreSettings(context, got)) postDelayed({ host.recreateToSettings(SettingsPage.BACKUP) }, 2400)
    }

    // ---- Storage ----

    /** What the Storage page last counted (counted again each time it's opened). */
    private var room: Storage.Room? = null
    private var counting = false

    private fun storage() {
        val r = room
        if (r == null) {
            // Rows shaped like the ones coming, a light passing over them, while everything is counted.
            list.addView(keep("room", Waiting(context, "Counting…")), Ui.lp())
            if (!counting) {
                counting = true
                Storage.count(context) { got -> counting = false; room = got; if (isAttachedToWindow) build() }
            }
            return
        }
        fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"
        val total = r.photos + r.gifs + r.voice + r.leftovers + r.db
        list.addView(Ui.text(context, Storage.words(total), 34f, Fonts.display, Retro.INK).apply { setPadding((6 * d).toInt(), 0, 0, 0) }, Ui.lp())
        list.addView(note("Notes takes this much of the phone, all told."), Ui.lp())
        val rows = arrayListOf<View>(
            Ui.row(context, "Photos", count(r.photoCount, "photo", "photos") + " · " + Storage.words(r.photos)),
            Ui.row(context, "GIFs", count(r.gifCount, "GIF", "GIFs") + " · " + Storage.words(r.gifs)),
            Ui.row(context, "Voice notes", count(r.voiceCount, "voice note", "voice notes") + " · " + Storage.words(r.voice)),
            Ui.row(context, "The notes themselves", "Words, lists and drawings, with their history · " + Storage.words(r.db)),
            Ui.row(context, "History", count(r.versions, "earlier version", "earlier versions") + " · " + Storage.words(r.history) + " of the above"),
        )
        if (r.leftovers > 0) rows.add(Ui.row(context, "Kept for history", "Photos only earlier versions show, and ones about to go · " + Storage.words(r.leftovers)))
        list.addView(keep("room", SettingsUi.group(context, rows)), Ui.lp())
        gap()
        val big = r.biggest.mapNotNull { (id, size) -> Store.get(id)?.let { it to size } }.filter { it.second > 0 }
        if (big.isNotEmpty()) {
            list.addView(Ui.label(context, "Biggest notes").apply { setPadding((6 * d).toInt(), 0, 0, (8 * d).toInt()) }, Ui.lp())
            val notes = big.map { (n, size) ->
                val name = if (n.locked) Locks.name(n) else Sort.name(n).ifBlank { "Note" }
                val what = listOfNotNull(
                    n.images.size.takeIf { it > 0 }?.let { count(it, "photo", "photos") },
                    n.voices.size.takeIf { it > 0 }?.let { count(it, "voice note", "voice notes") },
                    if (n.inTrash) "in the trash" else if (n.archived) "archived" else null,
                ).joinToString(" · ")
                SettingsUi.link(context, name, Storage.words(size) + if (what.isNotEmpty()) " · $what" else "") {
                    // Opened on the board (a locked one asks for your fingerprint first).
                    host.openNote(n.id)
                }
            }
            list.addView(keep("biggest", SettingsUi.group(context, notes)), Ui.lp())
            gap()
        }
        val clear = HoldPill(context, "Hold to clear history older than a day", Retro.BRICK, 900L, { host.note(it) }) {
            Store.clearHistory(System.currentTimeMillis() - 24 * 3600_000L) { gone ->
                room = null
                build()
                if (gone.isEmpty()) { host.note("There was none older than a day"); return@clearHistory }
                host.undo.show("Cleared ${count(gone.size, "earlier version", "earlier versions")}") { Store.putBackHistory(gone); room = null; build() }
            }
        }.apply { glyph = Glyphs.G.HISTORY }
        list.addView(keep("clear", clear), Ui.lp(h = (52 * d).toInt()))
        list.addView(note("Each note keeps its earlier versions for 7 days, then they go by themselves. Clearing keeps today's."), Ui.lp())
    }

    // ---- Google Keep ----

    private fun import() {
        group(keep("keep", SettingsUi.link(context, "Import from Google Takeout…", "Pick the Takeout zip with Keep in it") { importKeep() }))
        list.addView(note("At takeout.google.com, untick everything but Keep, choose “Export once”, and download the zip it emails you. Labels, colours, pins, lists, photos and voice notes come over. Importing again skips what's already here."), Ui.lp())
        group(
            keep("markdown", SettingsUi.link(context, "Markdown or text files…", "Pick one or several; each becomes a note") { importMarkdown() }),
            SettingsUi.link(context, "A folder of them…", "Every .md and .txt in it, with the photos they show") { importMarkdownFolder() },
        )
        list.addView(note("Headings, lists with ticks, quotes, dividers, bold and italic come over as they were. Photos come from a folder only, where they sit beside the files. Notes saved as Markdown from Settings › Backups come back whole."), Ui.lp())
        group(keep("pdf", SettingsUi.link(context, "PDFs…", "Saved from Samsung Notes or anywhere; each becomes a note") { importPdfs() }))
        list.addView(note("Words, headings, bold, highlights, lists and photos come over where they were, with the page's colour. A Samsung Notes file's name gives the title and the date. A scanned page, or one with drawing on it, comes as a picture of the page. You can also share a PDF to Notes."), Ui.lp())
    }

    private fun importPdfs() {
        // They come in one by one, the pill counting; it carries on wherever you go.
        host.openFiles(arrayOf("application/pdf")) { uris -> PdfImport.bringIn(host, uris) }
    }

    private fun importMarkdown() {
        host.openFiles(arrayOf("text/markdown", "text/x-markdown", "text/plain", "text/*", "application/octet-stream")) { uris ->
            if (uris.isEmpty()) return@openFiles
            host.note("Reading…")
            Thread {
                val r = try { MarkdownFiles.read(context, uris) } catch (e: Exception) { null }
                main.post { broughtIn(r) }
            }.start()
        }
    }

    private fun importMarkdownFolder() {
        host.openFolder { tree ->
            if (tree == null || tree == Uri.EMPTY) return@openFolder
            host.note("Reading the folder…")
            Thread {
                val r = try { MarkdownFiles.readFolder(context, tree) } catch (e: Exception) { null }
                main.post { broughtIn(r) }
            }.start()
        }
    }

    /** Notes read from Markdown or text go on the board; the pill can take them all back. */
    private fun broughtIn(r: MarkdownFiles.Result?) {
        if (r == null) { host.note("Couldn't read that"); return }
        if (r.notes.isEmpty()) {
            host.note(when {
                r.skipped > 0 -> if (r.skipped == 1) "That one is here already" else "All ${r.skipped} are here already"
                r.unreadable > 0 -> "Couldn't read those files"
                else -> "Nothing in them to make a note of"
            })
            return
        }
        Store.putAll(context, r.notes)
        val n = r.notes.size
        host.undo.show("Brought in $n ${if (n == 1) "note" else "notes"}" + if (r.skipped > 0) " (${r.skipped} were here already)" else "", forMs = 7000L) {
            for (x in r.notes) Store.deleteForever(context, x)
        }
        build()
    }

    private fun importKeep() {
        host.openFile("application/zip") { uri ->
            if (uri == null) return@openFile
            host.note("Reading Takeout…")
            Thread {
                val r = try { KeepImport.read(context, uri) } catch (e: Exception) { null }
                main.post {
                    if (r == null) { host.note("Couldn't read that zip"); return@post }
                    if (r.notes.isEmpty()) { host.note(if (r.skipped > 0) "All ${r.skipped} are here already" else "No Keep notes in that zip"); return@post }
                    Store.putAll(context, r.notes)
                    Reminders.scheduleAll(context)
                    host.undo.show("Brought over ${r.notes.size} notes" + if (r.skipped > 0) " (${r.skipped} were here already)" else "", forMs = 7000L) {
                        for (n in r.notes) Store.deleteForever(context, n)
                    }
                    build()
                }
            }.start()
        }
    }

    // ---- The notes-app role ----

    private fun role() {
        when (Roles.state(context)) {
            Roles.State.HELD -> group(keep("role", Ui.row(context, "Notes is your notes app", "Android's “new note” opens here: from the lock screen, a stylus button or a shortcut")))
            Roles.State.AVAILABLE -> group(keep("role", SettingsUi.link(context, "Make Notes your notes app", "Android's “new note” then opens here") {
                val rm = context.getSystemService(RoleManager::class.java) ?: return@link
                host.launchForResult(rm.createRequestRoleIntent(Roles.NOTES)) { ok -> if (ok) host.note("Notes is your notes app"); build() }
            }))
            Roles.State.NONE -> group(keep("role", Ui.row(context, "Not offered on this phone", "Android only offers a choice of notes app on some phones (mostly ones with a stylus)")))
        }
        list.addView(note("Either way, a new note is never far: the quick settings tile (“New note”), the home screen widget, holding Notes' icon, or sharing to Notes from any app."), Ui.lp())
    }

    // ---- Updates ----

    private fun updates() {
        Ui.detach(updateWords); Ui.detach(updateButton); Ui.detach(updateRing)
        val box = Ui.vbox(context)
        box.setPadding(0, (14 * d).toInt(), 0, (14 * d).toInt())
        val top = Ui.hbox(context)
        top.gravity = Gravity.CENTER_VERTICAL
        top.addView(Ui.text(context, "Version ${BuildInfo.version(context)}", 16f, Fonts.bodyMedium), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        updateRing.visibility = if (Updater.busy) View.VISIBLE else View.GONE
        top.addView(updateRing, LinearLayout.LayoutParams((22 * d).toInt(), (22 * d).toInt()))
        box.addView(top)
        box.addView(updateWords, Ui.lp(top = (2 * d).toInt(), bottom = (12 * d).toInt()))
        box.addView(updateButton, Ui.lp(h = (52 * d).toInt()))
        sayUpdate()
        group(keep("update", box),
            Ui.row(context, "Check by itself", "Every few hours, while Notes is open", Toggle(context, prefs.autoCheckUpdates) { prefs.autoCheckUpdates = it }),
            SettingsUi.link(context, "Every version", "On GitHub, with what changed") { host.launchOutside(Intent(Intent.ACTION_VIEW, Uri.parse(Updater.PAGE))) },
        )
        list.addView(note("Updates come from Notes' own GitHub releases and must carry Notes' signature, so only your builds install. Your notes stay as they are."), Ui.lp())
    }

    private fun sayUpdate() {
        val f = Updater.found
        when {
            Updater.busy -> {}
            f != null -> {
                updateWords.text = "Version 0.1.${f.build} is ready." + (whatsNew(f.notes)?.let { " $it" } ?: "")
                updateButton.swap("Update to 0.1.${f.build}", Glyphs.G.DOWNLOAD)
            }
            else -> updateWords.text = "Last checked " + SettingsUi.ago(prefs.lastUpdateCheck)
        }
    }

    private fun whatsNew(body: String): String? {
        val lines = body.lineSequence().map { it.trim().removePrefix("- ").removePrefix("* ") }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("Tap ") }.take(3).toList()
        return if (lines.isEmpty()) null else "New: " + lines.joinToString("; ")
    }

    private fun busy(on: Boolean) {
        updateRing.visibility = if (on) View.VISIBLE else View.GONE
        updateRing.spinning = on
        updateRing.invalidate()
    }

    private fun updateTapped() {
        val f = Updater.found
        if (f == null) {
            busy(true)
            Updater.check(context, force = true, said = { s -> updateWords.text = s; if (s != "Checking…") busy(false) }) { busy(false); sayUpdate() }
            return
        }
        busy(true)
        Updater.update(context, f, said = { s -> updateWords.text = s }) { k ->
            updateRing.spinning = false
            updateRing.progress = k
            updateRing.invalidate()
            updateButton.text = if (k >= 1f) "Installing…" else "Downloading ${(k * 100).toInt()}%"
        }
    }

    // ---- Help ----

    private fun help() {
        group(Ui.row(context, "Notes ${BuildInfo.version(context)}", "Made for one phone, in Bloom's and Vault's family. Your notes live only on this phone and in the backups you choose"))
        gap()
        // What's done by holding, swiping or dragging, which nothing on the screen shows.
        list.addView(Ui.label(context, "Gestures"), Ui.lp(top = (6 * d).toInt(), bottom = (8 * d).toInt()))
        group(*listOf(
            "Hold a card" to "Its menu beside it. Hold and move it to put it somewhere else",
            "Swipe a card sideways" to "Into the archive (the pill brings it back)",
            "Drag a card onto another" to "Hold it there a moment to merge the two",
            "Pull a page down" to "It stays lower, the top in reach. Push it up, or Back, to put it back",
            "Hold the +" to "Kinds of note, a reminder, Today, and templates",
            "Tap a reminder's circle" to "It's done: a one-off goes to the trash, a repeating one to its next time",
            "Hold search" to "The 5 notes you opened last",
            "Pull up the panel button" to "A note's panel, from the right of its dock",
            "Hold a list item's circle" to "Move it, or slide it sideways to tuck it under the one above",
            "Swipe a list item" to "Right to tick it, left to take it out",
            "Hold a video or voice note" to "Its menu. Hold and move it to drag it anywhere on the page",
        ).mapIndexed { i, (a, b) -> if (i == 0) keep("gestures", Ui.row(context, a, b)) else Ui.row(context, a, b) }.toTypedArray())
        gap()
        val crash = CrashLog.read(context)
        if (crash.isNotBlank()) {
            group(
                keep("crash", SettingsUi.link(context, "Copy the crash log", "What went wrong and where, nothing from your notes. Paste it to Claude") {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("Notes crash log", crash))
                    host.note("Copied")
                }),
                SettingsUi.link(context, "Clear it", null) { CrashLog.clear(context); build() },
            )
        } else group(keep("crash", Ui.row(context, "No crashes", "If Notes ever crashes, what went wrong shows here to copy")))
        gap()
        group(keep("smooth", Ui.row(context, "Show smoothness", "A small meter at the top: how many frames were slow in the last 5 seconds",
            Toggle(context, prefs.showSmoothness) { v -> Smoothness.set(host, v) })))
    }
}
