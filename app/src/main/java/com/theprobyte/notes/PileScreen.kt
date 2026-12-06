package com.theprobyte.notes

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.hypot

/** Which notes make up the pile: old ones nothing holds on to (no label, pin, reminder or lock), oldest first. */
object Pile {
    /** Untouched for this long (30 days), a note can go on the pile. */
    const val AGE = 30L * 24 * 3600_000L

    fun fits(n: Note, kept: Set<String>, now: Long): Boolean =
        !n.inTrash && !n.archived && !n.pinned && !n.locked && n.sealed == null && n.labels.isEmpty() &&
            n.remindAt == 0L && !n.isReminder && now - n.edited > AGE && n.id !in kept && !n.isEmpty

    fun of(notes: Collection<Note>, kept: Set<String>, now: Long = System.currentTimeMillis()): List<Note> =
        notes.filter { fits(it, kept, now) }.sortedBy { it.edited }
}

/**
 * Sort the pile (the board's menu): old notes with nothing holding on to them, one at a time as a stack of
 * cards. Swipe right to keep one, left for the trash, up to archive it (or tap the buttons in the dock, which
 * light as you swipe toward them); each can be undone. Tap the card to read it whole. A kept note doesn't
 * come back to the pile.
 */
@SuppressLint("ViewConstructor")
class PileScreen(host: MainActivity) : Screen(host), NoteCard.Events {
    private val d = resources.displayMetrics.density
    private val prefs = NotesApp.prefs(context)
    /** Left to sort, the one on top first. */
    private val queue = ArrayList<Note>(Pile.of(Store.all(), prefs.pileKept))
    private val total = queue.size
    private var kept = 0
    private var archived = 0
    private var trashed = 0

    private enum class Act { KEEP, ARCHIVE, TRASH }

    private val title = Ui.title(context, "Sort the pile", 34f)
    private val sub = Ui.text(context, "", 14f, Fonts.body, Retro.DIM).apply { fontFeatureSettings = "tnum" }
    private val stage = Stage()
    private val hint = Ui.text(context, "Swipe right to keep, left for the trash, up to archive", 13f, Fonts.body, Retro.FAINT)
        .apply { gravity = Gravity.CENTER }
    private val doneBox = Ui.vbox(context).apply { gravity = Gravity.CENTER_HORIZONTAL; visibility = View.GONE }
    private val doneMark = EmptyMark(context).apply { glyph = Glyphs.G.CHECK }
    private val doneText = Ui.text(context, "", 15f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }
    private val dockRow = Ui.hbox(context)
    private val trashButton = RoundButton(context, Glyphs.G.TRASH, accent = Retro.BRICK) { act(Act.TRASH) }.apply { size = 56; contentDescription = "Move to the trash" }
    private val archiveButton = RoundButton(context, Glyphs.G.ARCHIVE, accent = Retro.AVOCADO) { act(Act.ARCHIVE) }.apply { size = 56; contentDescription = "Archive" }
    private val keepButton = RoundButton(context, Glyphs.G.CHECK, filled = true) { act(Act.KEEP) }.apply { size = 66; contentDescription = "Keep" }
    private val actions = Ui.hbox(context)

    /** The cards showing, the top one first (its view drawn over the rest). */
    private val cards = ArrayList<NoteCard>()
    private var settle: Motion.Runner? = null
    /** A card on its way off the stage, and what's done with it when it's gone. */
    private var flying: Motion.Runner? = null

    override val way: Way get() = Way.SLIDE

    init {
        val col = Ui.vbox(context)
        col.setPadding((20 * d).toInt(), (24 * d).toInt(), (20 * d).toInt(), 0)
        col.addView(title, Ui.lp())
        col.addView(sub, Ui.lp(top = (2 * d).toInt()))
        stage.clipChildren = false
        col.clipChildren = false
        col.addView(stage, Ui.lp(h = 0, top = (22 * d).toInt(), weight = 1f))
        doneBox.addView(doneMark, Ui.lp())
        doneBox.addView(Ui.title(context, "All sorted", 26f).apply { gravity = Gravity.CENTER }, Ui.lp(top = (10 * d).toInt()))
        doneBox.addView(doneText, Ui.lp(top = (6 * d).toInt()))
        stage.addView(doneBox, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.CENTER))
        col.addView(hint, Ui.lp(top = (12 * d).toInt(), bottom = (10 * d).toInt()))
        // The dock: back on the left; trash, keep and archive in the middle, keep the biggest.
        dockRow.gravity = Gravity.CENTER_VERTICAL
        dockRow.setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (14 * d).toInt())
        dockRow.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() }.apply { size = 48 })
        actions.gravity = Gravity.CENTER_VERTICAL
        val gap = (18 * d).toInt()
        actions.addView(trashButton)
        actions.addView(keepButton, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = gap; rightMargin = gap })
        actions.addView(archiveButton)
        val mid = FrameLayout(context)
        mid.addView(actions, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
        dockRow.addView(mid, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        // Room on the right as wide as back, so the three sit in the middle of the screen.
        dockRow.addView(View(context), LinearLayout.LayoutParams((48 * d).toInt(), 1))
        col.addView(dockRow, Ui.lp())
        addView(col, LayoutParams(Ui.MATCH, Ui.MATCH))
        fill(animate = false)
        say()
    }

    override fun dockHeight(): Int = dockRow.height

    override fun onShown() {
        // Back from reading one: a note changed there is fresh again, so it leaves the pile.
        val now = System.currentTimeMillis()
        val was = queue.firstOrNull()
        queue.removeAll { Store.get(it.id) == null || !Pile.fits(it, prefs.pileKept, now) }
        if (queue.firstOrNull() !== was) { clearCards(); fill(animate = true) }
        say()
    }

    // ---- What's said, and the cards on the stage ----

    private fun say() {
        val left = queue.size
        sub.text = when {
            total == 0 -> "Nothing old and loose to sort"
            left == 0 -> "$total sorted"
            else -> "$left of $total left · untouched for a month, no label"
        }
        val empty = left == 0
        hint.visibility = if (empty) View.INVISIBLE else View.VISIBLE
        actions.visibility = if (empty) View.INVISIBLE else View.VISIBLE
        if (empty) {
            val parts = ArrayList<String>()
            if (kept > 0) parts.add("$kept kept")
            if (archived > 0) parts.add("$archived archived")
            if (trashed > 0) parts.add("$trashed in the trash")
            doneText.text = if (total == 0) "Notes that sit a month with no label, pin or reminder gather here" else parts.joinToString(" · ")
            if (doneBox.visibility != View.VISIBLE) { doneBox.visibility = View.VISIBLE; doneMark.breathe(); if (Motion.on) Motion.enter(listOf(doneBox)) }
        } else doneBox.visibility = View.GONE
    }

    private fun makeCard(n: Note): NoteCard = NoteCard(context, n, this).apply {
        maxBodyLines = 12
        madeTitles = true
        photos = true
        bind(n)
        // The stage takes every touch: the card only shows.
        isClickable = false
        elevation = 6 * d
    }

    /** Up to 3 cards on the stage, the queue's first on top. */
    private fun fill(animate: Boolean) {
        while (cards.size < 3 && cards.size < queue.size) {
            val n = queue[cards.size]
            val c = makeCard(n)
            // A new card comes in at the back.
            // In the middle of the stage, a little above: the pile sits where the eye and thumb meet.
            stage.addView(c, 0, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.CENTER_VERTICAL).apply { bottomMargin = (60 * d).toInt() })
            cards.add(c)
            place(c, cards.size - 1 + (if (animate) 1f else 0f))
            if (animate) c.alpha = 0f
        }
        restack(animate)
    }

    private fun clearCards() {
        for (c in cards) stage.removeView(c)
        cards.clear()
    }

    /** Where the card [slot] places back sits: smaller, lower and fainter the further back. */
    private fun place(c: View, slot: Float) {
        val s = slot.coerceIn(0f, 3f)
        val k = 1f - 0.05f * s
        c.scaleX = k; c.scaleY = k
        c.translationX = 0f
        c.translationY = 16 * d * s
        c.rotation = 0f
        c.alpha = (1f - 0.32f * s).coerceIn(0f, 1f)
    }

    private fun slotOf(c: View): Float = ((1f - c.scaleX) / 0.05f).coerceIn(0f, 3f)

    /** Only the top card shows what's on it; those behind are plain edges of the same size peeking under it. */
    private fun shapeStack() {
        val top = cards.firstOrNull() ?: return
        top.blank = false
        top.heightOverride = 0
        fun behind() { val h = top.height; cards.drop(1).forEach { it.blank = true; it.heightOverride = h } }
        if (top.height > 0 && !top.isLayoutRequested) behind()
        top.post { if (cards.firstOrNull() === top) behind() }
    }

    /** Each card glides to its place in the stack. */
    private fun restack(animate: Boolean) {
        shapeStack()
        settle?.cancel()
        val from = cards.map { slotOf(it) to it.alpha }
        if (!animate || !Motion.on) { cards.forEachIndexed { i, c -> place(c, i.toFloat()) }; return }
        val s = Motion.arrive(0f)
        s.to(1f)
        settle = Motion.run(this, s, { k ->
            cards.forEachIndexed { i, c ->
                val (slot0, a0) = from.getOrElse(i) { i.toFloat() to 0f }
                val slot = slot0 + (i - slot0) * k
                place(c, slot)
                val want = (1f - 0.32f * i).coerceIn(0f, 1f)
                c.alpha = (a0 + (want - a0) * k.coerceIn(0f, 1f)).coerceIn(0f, 1f)
            }
        }) { settle = null }
    }

    // ---- Keeping, archiving, the trash ----

    /** The top card goes: flung off the way it was swiped (or the button's way), then what it means is done. */
    private fun act(a: Act, vy: Float = 0f) {
        val c = cards.firstOrNull() ?: return
        if (flying != null) return
        settle?.cancel()
        val n = c.note
        val outX = when (a) { Act.KEEP -> stage.width * 1.25f; Act.TRASH -> -stage.width * 1.25f; Act.ARCHIVE -> c.translationX }
        val outY = when (a) { Act.ARCHIVE -> -(stage.height + c.height) * 1.1f; else -> c.translationY + vy * 0.08f }
        val x0 = c.translationX; val y0 = c.translationY; val r0 = c.rotation
        val r1 = when (a) { Act.KEEP -> 14f; Act.TRASH -> -14f; Act.ARCHIVE -> r0 }
        Buzz.buzz(this, if (a == Act.TRASH) Buzz.Kind.TICK else Buzz.Kind.CONFIRM)
        lightFor(null, 0f)
        cards.removeAt(0)
        queue.remove(n)
        val finish = {
            flying = null
            stage.removeView(c)
            fill(animate = true)
        }
        carryOut(a, n)
        say()
        if (!Motion.on) { finish(); return }
        val s = Motion.leave(0f)
        s.to(1f)
        flying = Motion.run(this, s, { k ->
            c.translationX = x0 + (outX - x0) * k
            c.translationY = y0 + (outY - y0) * k
            c.rotation = r0 + (r1 - r0) * k
        }, finish)
        // The rest move up at once, while it flies.
        restack(true)
    }

    private fun carryOut(a: Act, n: Note) {
        when (a) {
            Act.KEEP -> { prefs.pileKept = prefs.pileKept + n.id; kept++ }
            Act.ARCHIVE -> { n.archived = true; Store.put(context, n, touch = false); archived++ }
            Act.TRASH -> { n.trashed = System.currentTimeMillis(); Reminders.cancel(context, n); Store.put(context, n, touch = false); trashed++ }
        }
        val words = when (a) { Act.KEEP -> "Kept"; Act.ARCHIVE -> "Archived"; Act.TRASH -> "Moved to the trash" }
        host.undo.show(words) { undo(a, n) }
    }

    /** Undo: the note is as it was and its card comes back on top. */
    private fun undo(a: Act, n: Note) {
        when (a) {
            Act.KEEP -> { prefs.pileKept = prefs.pileKept - n.id; kept-- }
            Act.ARCHIVE -> { n.archived = false; Store.put(context, n, touch = false); archived-- }
            Act.TRASH -> { n.trashed = 0; Store.put(context, n, touch = false); trashed-- }
        }
        flying?.cancel(); flying = null
        queue.remove(n)
        queue.add(0, n)
        clearCards()
        fill(animate = false)
        // It drops back onto the top of the pile.
        cards.firstOrNull()?.let { c ->
            if (Motion.on) {
                c.alpha = 0f; c.scaleX = 1.08f; c.scaleY = 1.08f
                val s = Motion.arrive(0f); s.to(1f)
                Motion.run(c, s, { k -> c.alpha = k.coerceIn(0f, 1f); val sc = 1.08f - 0.08f * k; c.scaleX = sc; c.scaleY = sc })
            }
        }
        Buzz.buzz(this, Buzz.Kind.SOFT)
        say()
    }

    // ---- The dock lights toward where the card is going ----

    private var lit: Act? = null
    private var armed = false

    private fun lightFor(a: Act?, k: Float) {
        for ((act, b) in listOf(Act.KEEP to keepButton, Act.ARCHIVE to archiveButton, Act.TRASH to trashButton)) {
            val on = if (act == a) k else 0f
            val s = 1f + 0.16f * on.coerceIn(0f, 1f)
            b.scaleX = s; b.scaleY = s
        }
        val now = a != null && k >= 1f
        if (now && (!armed || lit != a)) Buzz.buzz(this, Buzz.Kind.RISE)
        armed = now
        lit = a
    }

    // ---- NoteCard's events: the stage handles touches itself, so these never come ----

    override fun tap(c: NoteCard) {}
    override fun hold(c: NoteCard) {}
    override fun swiped(c: NoteCard) {}
    override val selecting: Boolean get() = false
    override fun canDrag(c: NoteCard) = false
    override fun lift(c: NoteCard, x: Float, y: Float) {}
    override fun dragTo(c: NoteCard, x: Float, y: Float) {}
    override fun drop(c: NoteCard) {}

    /** Where the cards sit; it takes every touch, moves the top card with the finger, and lets it go. */
    private inner class Stage : FrameLayout(context) {
        private var x0 = 0f
        private var y0 = 0f
        private var dragging = false
        private var down = false
        private var vt: VelocityTracker? = null
        private val slop = 8 * d

        override fun onInterceptTouchEvent(e: MotionEvent) = true

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val c = cards.firstOrNull()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (c == null || flying != null) return false
                    // Caught as it settles: the top card stays under the finger, the rest go to their places.
                    settle?.cancel(); settle = null
                    for (i in 1 until cards.size) place(cards[i], i.toFloat())
                    down = true; dragging = false
                    x0 = e.rawX - c.translationX; y0 = e.rawY - c.translationY
                    vt?.recycle(); vt = VelocityTracker.obtain().also { it.addMovement(e) }
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!down || c == null) return false
                    vt?.addMovement(e)
                    val dx = e.rawX - x0
                    var dy = e.rawY - y0
                    if (!dragging && hypot(dx, dy) > slop) dragging = true
                    if (!dragging) return true
                    // Down gives a little, as if the pile pushes back.
                    if (dy > 0) dy *= 0.3f
                    c.translationX = dx
                    c.translationY = dy
                    c.rotation = dx / width * 12f
                    val (a, k) = aim(dx, dy)
                    lightFor(a, k)
                    // The card behind comes forward as this one goes.
                    val pull = (maxOf(abs(dx) / (width * 0.3f), -dy / (height * 0.22f)) * 0.6f).coerceIn(0f, 0.6f)
                    for (i in 1 until cards.size) place(cards[i], i - pull)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!down) return false
                    down = false
                    vt?.addMovement(e)
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle(); vt = null
                    if (c == null) return true
                    if (!dragging) {
                        if (e.actionMasked == MotionEvent.ACTION_UP) read(c.note)
                        return true
                    }
                    val dx = c.translationX
                    val dy = c.translationY
                    val fling = 1400 * d
                    val a = when {
                        dy < -height * 0.22f || (vy < -fling && abs(vy) > abs(vx)) -> Act.ARCHIVE
                        dx > width * 0.3f || (vx > fling && abs(vx) > abs(vy)) -> Act.KEEP
                        dx < -width * 0.3f || (vx < -fling && abs(vx) > abs(vy)) -> Act.TRASH
                        else -> null
                    }
                    if (a != null && e.actionMasked == MotionEvent.ACTION_UP) act(a, vy) else back(c)
                    return true
                }
            }
            return true
        }

        /** Which way the card is headed, and how near (1: let go and it happens). */
        private fun aim(dx: Float, dy: Float): Pair<Act?, Float> {
            val kx = abs(dx) / (width * 0.3f)
            val ky = -dy / (height * 0.22f)
            return when {
                ky > kx && ky > 0.15f -> Act.ARCHIVE to ky
                kx > 0.15f -> (if (dx > 0) Act.KEEP else Act.TRASH) to kx
                else -> null to 0f
            }
        }
    }

    /** Not far enough: the card springs back onto the pile. */
    private fun back(c: NoteCard) {
        lightFor(null, 0f)
        val x0 = c.translationX; val y0 = c.translationY; val r0 = c.rotation
        val behind = cards.drop(1).map { slotOf(it) }
        if (!Motion.on) { cards.forEachIndexed { i, v -> place(v, i.toFloat()) }; return }
        settle?.cancel()
        val s = Motion.settle(0f)
        s.to(1f)
        settle = Motion.run(this, s, { k ->
            c.translationX = x0 * (1f - k); c.translationY = y0 * (1f - k); c.rotation = r0 * (1f - k)
            behind.forEachIndexed { i, s0 -> cards.getOrNull(i + 1)?.let { place(it, s0 + ((i + 1) - s0) * k) } }
        }) { settle = null }
    }

    /** For screenshots: the top card part way to Keep. */
    fun demoDrag() {
        val c = cards.firstOrNull() ?: return
        c.translationX = stage.width * 0.26f; c.translationY = -10 * d; c.rotation = 0.26f * 12f
        for (i in 1 until cards.size) place(cards[i], i - 0.5f)
        lightFor(Act.KEEP, 0.85f)
    }

    /** Tapped: the note opens to read whole (changing it there takes it off the pile). */
    private fun read(n: Note) {
        Buzz.buzz(this, Buzz.Kind.TICK)
        host.push(NoteScreen(host, n))
    }
}
