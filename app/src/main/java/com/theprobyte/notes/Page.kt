package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The page over a note's words: photos, drawings and words drawn on it (one [CanvasView]), and videos and
 * voice notes ([Afloat]), each where you put it, beside or between the lines, free of them. Where nothing
 * is, a touch goes through to the words underneath. When lines are added or taken away above something,
 * it moves with the words it sat by ([shift]).
 *
 * Hold a video or voice note for its menu; hold and move to drag it anywhere. Select puts a frame round it:
 * drag it, or a corner to size it (snapping to the edges, the middle, a third, half, two thirds or all of
 * the page). A tap anywhere else lets it go.
 */
@SuppressLint("ViewConstructor")
class PageLayer(ctx: Context, private val host: MainActivity, private val note: Note, private val readOnly: Boolean,
                canvasEvents: CanvasView.Events, private val hooks: Hooks) : ViewGroup(ctx) {

    interface Hooks {
        /** Something on the page moved, was sized or taken out. */
        fun changed()
        fun removeVoice(a: Attachment)
        fun writeOut(a: Attachment)
        /** A video or voice note was held or framed: anything else picked lets go. */
        fun picking()
        /** How far down the words reach, in pixels: drawing has at least that much page. */
        fun wordsEnd(): Int
    }

    private val d = resources.displayMetrics.density
    /** Room round a video or voice note, so its corners can be caught from outside it too. */
    private val m = (24 * d).toInt()
    val canvas = CanvasView(ctx, note, note.page, readOnly, canvasEvents, onPage = true, floor = { floorPx() })
    private val afloat = LinkedHashMap<String, Afloat>()
    private var menu: MenuPop? = null

    init {
        clipChildren = false
        clipToPadding = false
        addView(canvas)
        sync()
    }

    /** While drawing, the page reaches past the words and most of the screen, so there's room to draw anywhere. */
    private fun floorPx(): Int = maxOf(hooks.wordsEnd() + (160 * d).toInt(), (resources.displayMetrics.heightPixels * 0.7f).toInt())

    /** The videos and voice notes as the note has them now (after undo, say): a view each, kept where they stay. */
    fun sync() {
        val ids = note.page.floats.map { it.id }.toHashSet()
        for (id in afloat.keys.toList()) if (id !in ids) afloat.remove(id)?.let { v -> removeView(v); v.release() }
        for (b in note.page.floats) if (b.id !in afloat) {
            val v = when (b.kind) {
                Block.VIDEO -> VideoFloat(context, b)
                Block.VOICE -> note.attachment(b.text)?.let { VoiceFloat(context, b, it) }
                else -> null
            } ?: continue
            afloat[b.id] = v
            addView(v)
        }
        requestLayout()
        canvas.requestLayout()
        canvas.invalidate()
    }

    /** How tall [b] shows at its width (pixels), to make room for it before it's on the page. */
    fun heightOf(b: Block, pageWidth: Int = width): Int {
        val pw = pageWidth.coerceAtLeast(1)
        val v: View = when (b.kind) {
            Block.VIDEO -> return (pw * b.w * 9f / 16f).toInt()
            Block.VOICE -> note.attachment(b.text)?.let { VoiceNote(context, it, null, null) } ?: return (64 * d).toInt()
            else -> return 0
        }
        v.measure(MeasureSpec.makeMeasureSpec((pw * b.w).toInt(), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        return v.measuredHeight
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        canvas.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        var h = canvas.measuredHeight
        for (v in afloat.values) {
            val b = v.block
            v.measure(MeasureSpec.makeMeasureSpec((b.w * w).toInt() + 2 * m, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            h = maxOf(h, (b.y * w).toInt() + v.measuredHeight - 2 * m)
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = width
        canvas.layout(0, 0, w, canvas.measuredHeight)
        for (v in afloat.values) {
            val k = v.block
            val left = (k.x * w).toInt() - m
            val top = (k.y * w).toInt() - m
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        }
    }

    /**
     * Lines were added (or taken away: [by] < 0) at [at] pixels down: what starts there or lower moves with
     * the words. What's at [glideFrom] or lower glides there, as the parts of the note under a change do.
     */
    fun shift(at: Float, by: Float, glideFrom: Float = Float.MAX_VALUE) {
        val w = width.toFloat()
        if (w <= 0f || by == 0f) return
        val from = at / w
        for (v in afloat.values) {
            val b = v.block
            if (b.y < from) continue
            b.y = maxOf(0f, b.y + by / w)
            if (b.y * w >= glideFrom) v.glide(by)
        }
        canvas.shift(from, by / w, glideFrom / w)
        requestLayout()
    }

    /** The one framed now, if any. */
    val framed: View? get() = afloat.values.firstOrNull { it.framed }

    fun unframe() { for (v in afloat.values) v.framed = false }

    /** Whether a finger at [rawX], [rawY] is on a video or voice note (or a framed one's corners). */
    fun claims(rawX: Float, rawY: Float): Boolean = afloat.values.any { it.claims(rawX, rawY) }

    fun closeMenu() { menu?.close() }

    /** For screenshots: the last video or voice note framed. */
    fun demoFrame() { afloat.values.lastOrNull()?.framed = true }

    fun release() {
        menu?.close()
        for (v in afloat.values) v.release()
        canvas.release()
    }

    private fun screenOf(): Screen? {
        var p = parent
        while (p != null && p !is Screen) p = p.parent
        return p as? Screen
    }

    /** A held video's or voice note's menu, beside it: its own things, Select, or (held) take it out. */
    private fun menuFor(v: Afloat) {
        val screen = screenOf() ?: return
        menu?.close()
        val b = v.block
        val rows = ArrayList<MenuPop.Row>(v.ownRows(b))
        rows.add(MenuPop.Row("Select", Glyphs.G.CHECK, Retro.MUSTARD) { hooks.picking(); unframe(); host.hideKeyboard(); v.framed = true; host.note("Drag to move it, a corner to size it. Tap off it when you're done") })
        if (b.w < 0.99f) rows.add(MenuPop.Row("Full width", Glyphs.G.WIDTH) {
            b.x = 0f; b.w = 1f
            requestLayout()
            Buzz.buzz(this, Buzz.Kind.SOFT)
            hooks.changed()
        })
        rows.add(MenuPop.Row("Take it out", Glyphs.G.TRASH, Retro.BRICK, holdMs = 500L) { v.takeOut(b) })
        lateinit var mp: MenuPop
        mp = MenuPop(context, v.content, rows, { host.note(it) }, { if (menu === mp) menu = null }, beside = true)
        menu = mp
        mp.open(screen)
    }

    /** A video taken off the page; the pill puts it back. */
    private fun removeVideo(b: Block) {
        val at = note.page.floats.indexOf(b)
        if (at < 0) return
        note.page.floats.removeAt(at)
        sync()
        hooks.changed()
        host.undo.show("Video taken out") {
            note.page.floats.add(at.coerceIn(0, note.page.floats.size), b)
            sync()
            hooks.changed()
        }
    }

    // ---- A video or a voice note on the page ----

    @SuppressLint("ViewConstructor")
    abstract inner class Afloat(ctx: Context, private val first: Block) : FrameLayout(ctx) {
        private val id = first.id
        /** Its place as the note has it now (undo puts back copies). */
        val block: Block get() = note.page.floats.firstOrNull { it.id == id } ?: first
        abstract val content: View
        /** The narrowest it can be, as a part of the page. */
        abstract val least: Float
        abstract fun ownRows(b: Block): List<MenuPop.Row>
        abstract fun takeOut(b: Block)
        /** Its height at width [w] (both parts of the page), if it keeps its shape (a video does); null if not. */
        open fun tallAt(w: Float): Float? = null
        open fun release() {}

        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var armed = false
        var framed = false
            set(v) { if (v != field) { field = v; lit(v); invalidate() } }
        // What a drag does: 1 moves it, 2–5 size it by a corner (top left, top right, bottom left, bottom right); 0 a tap.
        private var mode = 0
        private var x0 = 0f
        private var y0 = 0f
        private var w0 = 0f
        private var changedIt = false
        private var snapped = ""
        private val frameRect = RectF()
        private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; color = Retro.MUSTARD }
        private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shown = Motion.pop(0f)
        private var shownRun: Motion.Runner? = null
        private val dy = Motion.settle(0f)
        private var dyRun: Motion.Runner? = null
        private val spot = IntArray(2)
        private val hold = Runnable {
            if (readOnly) return@Runnable
            armed = true
            parent?.requestDisallowInterceptTouchEvent(true)
            Buzz.buzz(this, Buzz.Kind.LONG)
            hooks.picking()
            menuFor(this)
        }

        init {
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false
        }

        protected fun hold(v: View) = addView(v, LayoutParams(Ui.MATCH, Ui.WRAP).apply { setMargins(m, m, m, m) })

        /** The frame fades in (and out) on a spring. */
        private fun lit(on: Boolean) {
            shownRun?.cancel()
            shown.to(if (on) 1f else 0f)
            shownRun = Motion.run(this, shown, { invalidate() })
        }

        /** Moved [by] pixels with the words: it glides the last of the way, as they do. */
        fun glide(by: Float) {
            dyRun?.cancel()
            dy.snap(dy.value - by)
            dy.to(0f)
            dyRun = Motion.run(this, dy, { translationY = it })
        }

        private fun inContent(x: Float, y: Float) = x >= content.left && x <= content.right && y >= content.top && y <= content.bottom

        /** Which corner a finger at [x], [y] is on (2 top left … 5 bottom right), or 0. */
        private fun cornerAt(x: Float, y: Float): Int {
            val reach = 40 * d
            for (i in 0..3) {
                val cx = if (i % 2 == 0) content.left else content.right
                val cy = if (i < 2) content.top else content.bottom
                if (hypot(x - cx, y - cy) < reach) return 2 + i
            }
            return 0
        }

        fun claims(rawX: Float, rawY: Float): Boolean {
            getLocationOnScreen(spot)
            val x = rawX - spot[0]
            val y = rawY - spot[1]
            return if (framed) x >= 0 && y >= 0 && x <= width && y <= height else inContent(x, y)
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            // Past its edges (and while drawing), a touch goes through to the words or the page under it.
            if (e.actionMasked == MotionEvent.ACTION_DOWN && (canvas.drawing || (!framed && !inContent(e.x, e.y)))) return false
            return super.dispatchTouchEvent(e)
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (framed && !readOnly) return true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; armed = false; mode = 0; postDelayed(hold, Motion.HOLD_MS) }
                MotionEvent.ACTION_MOVE -> if (!armed && hypot(e.rawX - downX, e.rawY - downY) > slop) removeCallbacks(hold)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(hold)
            }
            return armed
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (framed) return frameTouch(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (armed) {
                    // Held, then moved: the menu goes and it follows the finger, anywhere on the page.
                    if (mode == 0 && hypot(e.rawX - downX, e.rawY - downY) > slop) {
                        menu?.close()
                        begin(1)
                        lit(true)
                    }
                    if (mode == 1) drag(e)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(hold)
                    if (mode != 0) { lit(false); finish() }
                    armed = false
                    mode = 0
                }
            }
            return true
        }

        private fun begin(how: Int) {
            val b = block
            mode = how
            x0 = b.x; y0 = b.y; w0 = b.w
            changedIt = false
            snapped = ""
            parent?.requestDisallowInterceptTouchEvent(true)
            animate().setStartDelay(0).scaleX(if (how == 1) 1.02f else 1f).scaleY(if (how == 1) 1.02f else 1f).setDuration(140).start()
        }

        private fun finish() {
            animate().setStartDelay(0).scaleX(1f).scaleY(1f).setDuration(160).start()
            if (changedIt) { Buzz.buzz(this, Buzz.Kind.SOFT); hooks.changed() }
        }

        /** Framed: dragged, sized by a corner, or (a tap off it) let go. */
        private fun frameTouch(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    val c = cornerAt(e.x, e.y)
                    begin(if (c != 0) c else if (inContent(e.x, e.y)) 1 else 0)
                }
                MotionEvent.ACTION_MOVE -> if (mode == 1) drag(e) else if (mode >= 2) size(e)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val tap = hypot(e.rawX - downX, e.rawY - downY) < slop
                    if (mode == 0 && tap) framed = false
                    finish()
                    mode = 0
                }
            }
            return true
        }

        private fun drag(e: MotionEvent) {
            val pw = this@PageLayer.width.coerceAtLeast(1).toFloat()
            val b = block
            val x = snapX(x0 + (e.rawX - downX) / pw, b.w)
            val y = (y0 + (e.rawY - downY) / pw).coerceAtLeast(0f)
            if (x != b.x || y != b.y) { b.x = x; b.y = y; changedIt = true; this@PageLayer.requestLayout() }
        }

        private fun size(e: MotionEvent) {
            val pw = this@PageLayer.width.coerceAtLeast(1).toFloat()
            val b = block
            val dx = (e.rawX - downX) / pw
            val left = mode == 2 || mode == 4
            val top = mode == 2 || mode == 3
            val w = snapW(if (left) (w0 - dx).coerceIn(least, x0 + w0) else (w0 + dx).coerceIn(least, 1f - x0))
            if (w == b.w) return
            b.w = w
            if (left) b.x = (x0 + w0 - w).coerceAtLeast(0f)
            // By a top corner, its bottom stays where it was.
            if (top) { val t0 = tallAt(w0); val t1 = tallAt(w); if (t0 != null && t1 != null) b.y = maxOf(0f, y0 + t0 - t1) }
            changedIt = true
            this@PageLayer.requestLayout()
        }

        /** Near the left edge, the middle or the right edge: there. */
        private fun snapX(x: Float, w: Float): Float {
            val free = (1f - w).coerceAtLeast(0f)
            val v = x.coerceIn(0f, free)
            val near = listOf("l" to 0f, "m" to free / 2f, "r" to free).firstOrNull { abs(v - it.second) < 0.03f }
            snap(near?.first?.let { "x$it" } ?: "")
            return near?.second ?: v
        }

        /** Near a quarter, a third, a half, two thirds or all of the page: that. */
        private fun snapW(w: Float): Float {
            val near = listOf(0.25f, 1f / 3f, 0.5f, 2f / 3f, 1f).firstOrNull { it >= least && abs(w - it) < 0.025f }
            snap(near?.let { "w$it" } ?: "")
            return near ?: w
        }

        private fun snap(s: String) {
            if (s == snapped) return
            snapped = s
            if (s.isNotEmpty()) Buzz.buzz(this, Buzz.Kind.TICK)
        }

        /** The corner of what's drawn under it. */
        open val corner: Float get() = 20 * d
        private val backing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.withAlpha(Retro.SHEET, 0.97f) }
        private val backRect = RectF()

        override fun dispatchDraw(c: Canvas) {
            // A solid dark card under it: the words it sits over never read through.
            backRect.set(content.left.toFloat(), content.top.toFloat(), content.right.toFloat(), content.bottom.toFloat())
            c.drawRoundRect(backRect, corner, corner, backing)
            super.dispatchDraw(c)
            val k = shown.value.coerceIn(0f, 1.2f)
            if (k <= 0.01f) return
            // Its frame, and a knob at each corner to size it by.
            frameRect.set(content.left - 3 * d, content.top - 3 * d, content.right + 3 * d, content.bottom + 3 * d)
            framePaint.alpha = (255 * k.coerceAtMost(1f)).toInt()
            c.drawRoundRect(frameRect, 20 * d, 20 * d, framePaint)
            if (!framed) return
            for (cx in floatArrayOf(frameRect.left, frameRect.right)) for (cy in floatArrayOf(frameRect.top, frameRect.bottom)) {
                knobPaint.color = Retro.SHEET
                c.drawCircle(cx, cy, 11 * d * k, knobPaint)
                knobPaint.color = Retro.MUSTARD
                c.drawCircle(cx, cy, 7.5f * d * k, knobPaint)
            }
        }
    }

    /** A video: its card, playing on the page. */
    @SuppressLint("ViewConstructor")
    private inner class VideoFloat(ctx: Context, first: Block) : Afloat(ctx, first) {
        override val corner: Float get() = 18 * d
        val card = VideoCard(ctx, host, YouTube.clipOf(first)).apply { upright = first.text.contains("/shorts/", ignoreCase = true) }
        override val content: View get() = card
        override val least = 0.22f
        init { hold(card) }

        override fun tallAt(w: Float): Float = w * 9f / 16f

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
        override fun release() = card.release()
    }

    /** A voice note: its player and what was said. */
    @SuppressLint("ViewConstructor")
    private inner class VoiceFloat(ctx: Context, first: Block, val a: Attachment) : Afloat(ctx, first) {
        override val corner: Float get() = 22 * d
        val player = VoiceNote(ctx, a, null, if (readOnly) null else { x -> hooks.writeOut(x) })
        override val content: View get() = player
        override val least = 0.4f
        init { hold(player) }

        override fun ownRows(b: Block): List<MenuPop.Row> =
            if (a.transcript.isBlank() && !Transcribe.busy(a)) listOf(MenuPop.Row("Write it out", Glyphs.G.TEXT, Retro.AVOCADO) { hooks.writeOut(a) }) else emptyList()

        override fun takeOut(b: Block) = hooks.removeVoice(a)
    }
}
