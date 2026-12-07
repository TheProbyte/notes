package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

/**
 * A page laid out for one thumb: what you read scrolls in the middle (and sits low when there's not
 * much of it), and everything you press lives in [dock] at the bottom, above the keyboard. Content
 * scrolls under the dock and fades into it. With [frosted] on (Settings, the default), it shows
 * through the dock softly blurred, as through frosted glass; off, the dock is solid behind its buttons.
 */
class Page(ctx: Context, bottomAlign: Boolean = true) : FrameLayout(ctx) {
    companion object {
        /** Settings › Frosted dock. */
        var frosted = true

        /** Redraws every page under [root] (after Frosted dock is switched). */
        fun refreshAll(root: View) {
            if (root is Page) { root.invalidate(); root.dock.background?.invalidateSelf() }
            if (root is ViewGroup) for (i in 0 until root.childCount) refreshAll(root.getChildAt(i))
        }
    }

    private val d = resources.displayMetrics.density
    val scroll: SpringScroll = object : SpringScroll(ctx) {
        // Only the top edge fades here. At the bottom the dock fades what scrolls under it; a second
        // fade here stopped at the dock's top edge and the rows came back under it, as a seam.
        override fun getBottomFadingEdgeStrength(): Float = 0f
    }
    private val holder = LinearLayout(ctx)
    /** Drawn behind the content, the whole height of the page (the item page's glow). */
    var backdrop: android.graphics.drawable.Drawable?
        get() = holder.background
        set(v) { holder.background = v }
    val content = Ui.vbox(ctx)
    val dock = Ui.vbox(ctx)
    /** Drawn behind everything, the dock too (a note's colour across its whole page). */
    var wash: android.graphics.drawable.Drawable? = null
        set(v) { field = v; invalidate(); dock.background?.invalidateSelf() }
    /** The colour the dock's glass sits on: the screen's own, or the wash's at the bottom. 0: the screen's. */
    var ground = 0
        set(v) { if (v != field) { field = v; invalidate(); dock.background?.invalidateSelf() } }
    private fun bg() = if (ground != 0) ground else Retro.BG

    /** How far the dock reaches under the navigation bar (or the keyboard). */
    var barBottom = 0
        private set

    /**
     * The page reaches under the status bar and the navigation bar (its colour and light run right to the
     * screen's edges); what you read starts below the status bar, and the dock's buttons sit above the bottom.
     */
    fun bars(l: Int, t: Int, r: Int, b: Int) {
        val lp = scroll.layoutParams as LayoutParams
        if (lp.topMargin != t || lp.leftMargin != l || lp.rightMargin != r) {
            lp.topMargin = t; lp.leftMargin = l; lp.rightMargin = r
            scroll.layoutParams = lp
        }
        barBottom = b
        val dp = (14 * d).toInt()
        if (dock.paddingBottom != (12 * d).toInt() + b || dock.paddingLeft != dp + l || dock.paddingRight != dp + r)
            dock.setPadding(dp + l, (26 * d).toInt(), dp + r, (12 * d).toInt() + b)
    }

    /**
     * The dock is measured first, and the content given room under it (and the fade above it) in the same
     * pass: setting it afterwards, from a layout listener, cost a second layout every time the dock changed.
     */
    override fun onMeasure(w: Int, h: Int) {
        if (dock.visibility != View.GONE) {
            measureChildWithMargins(dock, w, 0, h, 0)
            val want = dock.measuredHeight + lift.toInt()
            if (scroll.paddingBottom != want) {
                val grew = want > scroll.paddingBottom
                scroll.setPadding(0, 0, 0, want)
                // A taller dock (the formatting row, say) mustn't cover what you're typing.
                if (grew) scroll.post { scroll.revealFocus() }
            }
        }
        super.onMeasure(w, h)
    }

    /** Where the middle of [v] (somewhere in the content) sits in the backdrop's own coordinates. */
    fun centreOf(v: View): Pair<Float, Float> {
        val a = IntArray(2)
        val b = IntArray(2)
        v.getLocationInWindow(a)
        holder.getLocationInWindow(b)
        return (a[0] - b[0] + v.width / 2f) to (a[1] - b[1] + v.height / 2f)
    }

    init {
        holder.orientation = LinearLayout.VERTICAL
        holder.gravity = if (bottomAlign) Gravity.BOTTOM else Gravity.TOP
        holder.addView(content, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        scroll.isVerticalScrollBarEnabled = false
        // What scrolls out at the top fades away softly instead of being cut off (the dock does the bottom).
        scroll.isVerticalFadingEdgeEnabled = true
        scroll.setFadingEdgeLength((48 * d).toInt())
        // Fills the screen (so a short page can sit low) through the holder's least height, not ScrollView's
        // own filling: that measures against the whole height, dock and all, and squeezed a page about a
        // screen tall into the room above the dock, cutting off its end with nothing to scroll.
        scroll.fills = true
        scroll.clipToPadding = false
        scroll.addView(holder, LayoutParams(Ui.MATCH, Ui.WRAP))
        addView(scroll, LayoutParams(Ui.MATCH, Ui.MATCH))
        content.setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
        dock.setPadding((14 * d).toInt(), (26 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
        // The dock's own tint comes in over its clear top padding; the fade itself starts higher (see [lift]).
        dock.background = DockFade(26 * d) { bg() }
        dock.isClickable = true
        addView(dock, LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.BOTTOM))
        // The frost is redrawn as the content moves under it.
        scroll.onScrolled { if (frosted) invalidate() }
    }

    // ---- The frosted dock ----
    // The scrolling content is drawn once into [contentNode]; the strip under the dock draws it again
    // through a blur (on the screen's own colour, so it covers the sharp copy), fading in over the
    // dock's clear top edge. Both are references to the same drawing, so nothing is drawn twice over.
    private val contentNode = android.graphics.RenderNode("page")
    private val frostNode = android.graphics.RenderNode("frost")
    private var frostFor = -1
    private val fade = 64 * d
    /**
     * How far above the dock the fade starts: it reaches the dock's buttons and rows already solid, so
     * nothing in the dock (search's pills, the formatting row) sits over the cards half showing through.
     */
    private val lift = 38 * d

    private fun frostEffect(): android.graphics.RenderEffect {
        val r = 22 * d
        var glass = android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP)
        // Liquid glass: each button bends the frost at its edges (see [LiquidGlass]).
        LiquidGlass.shader()?.let { sh ->
            for (i in 0 until LiquidGlass.MAX) {
                sh.setFloatUniform("rect$i", shapes[i * 4], shapes[i * 4 + 1], shapes[i * 4 + 2], shapes[i * 4 + 3])
                sh.setFloatUniform("w$i", shapes[LiquidGlass.MAX * 4 + i])
            }
            sh.setFloatUniform("band", 11 * d)
            sh.setFloatUniform("bend", 16 * d)
            glass = android.graphics.RenderEffect.createChainEffect(android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content"), glass)
        }
        val mask = android.graphics.RenderEffect.createShaderEffect(Ease.down(0f, fade, -0x1000000))
        return android.graphics.RenderEffect.createBlendModeEffect(glass, mask, android.graphics.BlendMode.DST_IN)
    }

    // Where the dock's glass buttons are, in the frost's own pixels (left, top, right, bottom each), then
    // how much each shows (a row fading out bends the frost less and less, rather than stopping at once).
    private val shapes = FloatArray(LiquidGlass.MAX * 5)
    private val shapesWere = FloatArray(LiquidGlass.MAX * 5)
    private val at = android.graphics.Rect()
    private var found = 0

    /** Finds the dock's glass buttons ([off] down from the frost's top); true if any moved since last time. */
    private fun findShapes(off: Int): Boolean {
        if (LiquidGlass.shader() == null) return false
        java.util.Arrays.fill(shapes, 0f)
        found = 0
        look(dock, off, 1f)
        val moved = !shapes.contentEquals(shapesWere)
        if (moved) shapes.copyInto(shapesWere)
        return moved
    }

    private fun look(v: View, off: Int, seen: Float) {
        // A button fading away (the + under the opening search field, a dock row giving way to another)
        // bends the frost as much as it shows, so its glass fades with it.
        val a = seen * v.alpha
        if (found >= LiquidGlass.MAX || v.visibility != View.VISIBLE || a < 0.02f) return
        if ((v is Lit && v !is ViewGroup) || v.background is Lens) {
            if (v.width > 0 && v.height > 0) {
                at.set(0, 0, v.width, v.height)
                if (v !== dock) dock.offsetDescendantRectToMyCoords(v, at)
                shapes[found * 4] = at.left.toFloat()
                shapes[found * 4 + 1] = (at.top + off).toFloat()
                shapes[found * 4 + 2] = at.right.toFloat()
                shapes[found * 4 + 3] = (at.bottom + off).toFloat()
                // Quantised, so a fade asks for a new effect only when the difference shows.
                shapes[LiquidGlass.MAX * 4 + found] = Math.round(a * 20f) / 20f
                found++
            }
            return
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) look(v.getChildAt(i), off, a)
    }

    /** How much of the frost under the dock shows (a glass page fades it in and out with its dock). */
    fun frostAlpha(a: Float) {
        if (frostNode.alpha == a) return
        frostNode.alpha = a
        invalidate()
    }

    /** With nothing scrolled under the dock, its glass covers only the screen's colour: no blur needed. */
    private val plain = Paint()
    private var plainTop = Int.MIN_VALUE
    private val plainM = android.graphics.Matrix()
    private var plainBg = 0

    /** Is any of what scrolls under the dock right now (rows past its top edge)? */
    private fun anythingUnder(top: Int): Boolean {
        val h = scroll.getChildAt(0) ?: return false
        val bottom = scroll.top + scroll.translationY + h.bottom + h.translationY - scroll.scrollY
        return bottom > top + 1
    }

    override fun dispatchDraw(c: Canvas) {
        wash?.let { it.setBounds(0, 0, width, height); it.draw(c) }
        val dockTop = (dock.top + dock.translationY).toInt()
        val top = dockTop - lift.toInt()
        if (!c.isHardwareAccelerated || dock.visibility != View.VISIBLE || dockTop >= height || width == 0) {
            super.dispatchDraw(c)
            return
        }
        if (!frosted || !anythingUnder(top)) {
            // The same as the frost would look over nothing: the screen's colour, coming in over the dock's top edge.
            drawChild(c, scroll, drawingTime)
            // Made once per colour, at 0; moved to the dock's edge with a matrix (no new gradient as the keyboard slides).
            if (plainBg != bg() || plain.shader == null) {
                plainBg = bg()
                plain.shader = Ease.down(0f, fade, bg())
            }
            if (plainTop != top) { plainTop = top; plainM.setTranslate(0f, top.toFloat()); plain.shader.setLocalMatrix(plainM) }
            plain.alpha = (255 * frostNode.alpha).toInt()
            c.drawRect(0f, top.toFloat(), width.toFloat(), height.toFloat(), plain)
            for (i in 0 until childCount) getChildAt(i).let { v -> if (v !== scroll && v !== dock) drawChild(c, v, drawingTime) }
            drawChild(c, dock, drawingTime)
            return
        }
        contentNode.setPosition(0, 0, width, height)
        val rc = contentNode.beginRecording()
        drawChild(rc, scroll, drawingTime)
        contentNode.endRecording()
        c.drawRenderNode(contentNode)
        // (No separate shadow above the dock: one eased fade, starting at its top edge, so there's no line.)
        val y = top.coerceAtLeast(0)
        frostNode.setPosition(0, y, width, height)
        val moved = findShapes(dockTop - y)
        // Made once (it doesn't depend on where the dock is, so the keyboard sliding never rebuilds it); again only when a button moves.
        if (frostFor < 0 || moved) { frostFor = 1; frostNode.setRenderEffect(frostEffect()) }
        val fc = frostNode.beginRecording()
        fc.drawColor(bg())
        fc.translate(0f, -y.toFloat())
        fc.drawRenderNode(contentNode)
        frostNode.endRecording()
        c.drawRenderNode(frostNode)

        for (i in 0 until childCount) getChildAt(i).let { v -> if (v !== scroll && v !== dock) drawChild(c, v, drawingTime) }
        drawChild(c, dock, drawingTime)
    }
}

/**
 * A scrolling column whose ends give like rubber: pulled past the top or bottom, what's in it follows
 * the thumb (less and less the further it goes) and springs back when let go, and a fling that hits
 * an end bounces a little. [onPull] hears how far past the top it's pulled, and when it's let go.
 */
open class SpringScroll(ctx: Context) : ScrollView(ctx) {
    /** What it holds is at least as tall as the room it shows (above its padding, so above the dock). */
    var fills = false

    override fun onMeasure(w: Int, h: Int) {
        val c = getChildAt(0)
        if (fills && c != null && MeasureSpec.getMode(h) != MeasureSpec.UNSPECIFIED) {
            val want = (MeasureSpec.getSize(h) - paddingTop - paddingBottom).coerceAtLeast(0)
            if (c.minimumHeight != want) c.minimumHeight = want
        }
        super.onMeasure(w, h)
    }

    /** Told each time it scrolls (its own, so they go with it: the window's would outlive the screen). */
    private val heard = ArrayList<() -> Unit>()
    fun onScrolled(f: () -> Unit) { heard.add(f) }
    private val d = resources.displayMetrics.density
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var pulling = false
    private var touching = false
    /** How far the thumb has gone past the end (+ past the top, - past the bottom), before the give. */
    private var raw = 0f
    /** How far what's in it sits from where it belongs. */
    var over = 0f
        private set
    private var back: Motion.Runner? = null
    private var flingV = 0f
    private var lastT = 0L
    private var lastScroll = 0
    /** Past the top: how far ([over], in pixels) and whether it was just let go. */
    var onPull: ((Float, Boolean) -> Unit)? = null

    /**
     * How far down a pull past the top can leave what's in it (everything lower, nearer the thumb); 0 where
     * it always springs back. Pulled past a little of it and let go, it stays there ([rest]) until it's pushed
     * back up, the space above it is tapped, the keyboard comes up, Back, or [unrest].
     */
    var restAt: () -> Float = { height * 0.3f }
    /** Where it sits now: 0, or lowered to [restAt]. */
    var rest = 0f
        private set
    /** Lowered (true) or back in its place (false). */
    var onRest: ((Boolean) -> Unit)? = null
    private var moved = false
    private var pastKeep = false

    init { overScrollMode = OVER_SCROLL_NEVER }

    // The room it shows is above its padding (above the dock). ScrollView counts its range that way but
    // leaves View's extent at the whole height, so canScrollVertically said "the end" a dock's height early:
    // a slow drag stopped with the last card under the dock and gave like rubber there (only flings got by).
    override fun computeVerticalScrollExtent(): Int = (height - paddingTop - paddingBottom).coerceAtLeast(0)

    // ---- The bar on the right of a long page: shows while it scrolls, and can be held and dragged ----

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barRect = RectF()
    /** Showing (0 to 1) and held (0 to 1). */
    private val barK = Motion.text(0f)
    private val grabK = Motion.pop(0f)
    private var barRun: Motion.Runner? = null
    private var grabRun: Motion.Runner? = null
    private var grabbing = false
    private var grabFrom = 0f
    private var grabTop = 0f
    private val hideBar = Runnable { if (!grabbing) bar(false) }

    /** A page worth a bar: more than 2 and a half screens of it. */
    private fun long(): Boolean { val c = getChildAt(0) ?: return false; return c.height > (height - paddingTop - paddingBottom) * 2.5f }
    private fun range(): Int { val c = getChildAt(0) ?: return 0; return (c.height - (height - paddingTop - paddingBottom)).coerceAtLeast(0) }
    private fun trackTop() = paddingTop + 18 * d
    private fun trackBottom() = height - paddingBottom - 14 * d
    private fun thumbLen(): Float {
        val c = getChildAt(0) ?: return 0f
        val track = trackBottom() - trackTop()
        return (track * (height - paddingTop - paddingBottom) / c.height.coerceAtLeast(1)).coerceIn(52 * d, track * 0.5f)
    }
    /** Where the thumb's top is, in the page's own coordinates (not scrolled). */
    private fun thumbAt(): Float {
        val r = range()
        val k = if (r > 0) (scrollY.toFloat() / r).coerceIn(0f, 1f) else 0f
        return trackTop() + (trackBottom() - trackTop() - thumbLen()) * k
    }

    /** For screenshots: the bar showing and held, as under a thumb. */
    fun demoBar() { removeCallbacks(hideBar); barRun?.cancel(); grabRun?.cancel(); barK.snap(1f); grabK.snap(1f); invalidate() }

    private fun bar(on: Boolean) {
        if ((barK.target == 1f) == on && barRun != null) return
        barRun?.cancel()
        barK.to(if (on) 1f else 0f)
        barRun = Motion.run(this, barK, { invalidate() }, { barRun = null })
    }

    private fun grab(on: Boolean) {
        grabRun?.cancel()
        grabK.to(if (on) 1f else 0f)
        grabRun = Motion.run(this, grabK, { invalidate() }, { grabRun = null })
    }

    /** A touch on the thumb (a little room around it, it's thin), while it shows. */
    private fun onThumb(x: Float, y: Float): Boolean {
        if (barK.value < 0.4f || !long() || rest > 0f) return false
        val t = thumbAt()
        return x > width - 34 * d && y > t - 18 * d && y < t + thumbLen() + 18 * d
    }

    override fun draw(c: Canvas) {
        super.draw(c)
        val k = barK.value.coerceIn(0f, 1f)
        if (k <= 0.01f || !long()) return
        val g = grabK.value.coerceAtLeast(0f)
        val w = 4 * d + 4 * d * g
        val right = width - 5 * d
        val top = scrollY + thumbAt()
        barRect.set(right - w, top, right, top + thumbLen())
        // Glass: quiet while it shows, brighter in the hand.
        barPaint.color = Retro.withAlpha(Retro.INK, (0.24f + 0.3f * g) * k)
        c.drawRoundRect(barRect, w / 2, w / 2, barPaint)
    }

    /**
     * Where the page scrolls to show something (the line you're typing on, a field you tapped): never
     * under the dock or the keyboard, with a line's room to spare below it, and never under the fade
     * at the top. Moves as little as it can.
     */
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: android.graphics.Rect): Int {
        val child = getChildAt(0) ?: return 0
        val room = (44 * d).toInt()
        val top = scrollY + (28 * d).toInt()
        val bottom = scrollY + height - paddingBottom - room
        val most = (child.height - (height - paddingTop - paddingBottom)).coerceAtLeast(0)
        val delta = when {
            rect.bottom > bottom && rect.top > top -> minOf(rect.bottom - bottom, rect.top - top)
            rect.top < top && rect.bottom < bottom -> -minOf(top - rect.top, bottom - rect.bottom)
            else -> 0
        }
        return delta.coerceIn(-scrollY, (most - scrollY).coerceAtLeast(-scrollY))
    }

    /** Brings the line being typed on into view again (after the keyboard or the dock grew). */
    fun revealFocus() {
        val f = findFocus() as? android.widget.EditText ?: return
        if (f.isLaidOut) f.bringPointIntoView(maxOf(f.selectionEnd, 0))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // The keyboard came up (or got taller): back in place if it was lowered, and the cursor in sight.
        if (oldh > 0 && h < oldh) { if (rest > 0f && findFocus() != null) unrest(); post { revealFocus() } }
    }

    private fun put(v: Float) {
        over = v
        getChildAt(0)?.translationY = v
        if (v >= 0f) onPull?.invoke(v, false)
    }

    /** The give: half the thumb's distance at first, less the further it goes. */
    private fun give(r: Float): Float {
        val h = height.coerceAtLeast(1).toFloat()
        val a = abs(r)
        return Math.signum(r) * a * 0.5f / (1f + a / h)
    }

    /** The thumb distance that gives [o] (to carry on from a page still springing back). */
    private fun ungive(o: Float): Float {
        val h = height.coerceAtLeast(1).toFloat()
        val a = abs(o).coerceAtMost(h * 0.49f)
        return Math.signum(o) * a / (0.5f - a / h)
    }

    private fun canMove() = canScrollVertically(-1) || canScrollVertically(1)

    /** Lowered, the page follows the thumb up one to one (and gives below where it rests). */
    private fun offset(r: Float): Float = if (rest > 0f) rest + (if (r <= 0f) r else give(r)) else give(r)
    private fun unoffset(o: Float): Float = if (rest > 0f) (o - rest).let { if (it <= 0f) it else ungive(it) } else ungive(o)

    /** How far a pull has to go to stay lowered. */
    private fun keepAt(r: Float) = minOf(r * 0.3f, 80 * d)

    /** Back in its place, gliding. */
    fun unrest() {
        if (rest == 0f) return
        rest = 0f
        onRest?.invoke(false)
        springBack(0f)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        // The bar held: the page is the thumb's, not the rows'.
        if (e.actionMasked == MotionEvent.ACTION_DOWN && onThumb(e.x, e.y)) return true
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y; lastY = e.y; touching = true }
        // Something that can't scroll still gives when it's dragged (and lowered, it's moved, not scrolled).
        if ((!canMove() || over != 0f) && e.actionMasked == MotionEvent.ACTION_MOVE) {
            val dy = e.y - downY
            if (abs(dy) > slop && abs(dy) > abs(e.x - downX)) { lastY = e.y; return true }
        }
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) touching = false
        return super.onInterceptTouchEvent(e)
    }

    /** The thumb follows the finger, the page with it: the whole page in one drag. */
    private fun dragBar(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                grabbing = true; grabFrom = e.y; grabTop = thumbAt()
                removeCallbacks(hideBar)
                back?.cancel(); back = null
                fling(0)
                parent?.requestDisallowInterceptTouchEvent(true)
                Buzz.buzz(this, Buzz.Kind.TICK)
                grab(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val span = trackBottom() - trackTop() - thumbLen()
                val k = if (span > 0f) ((grabTop + e.y - grabFrom - trackTop()) / span).coerceIn(0f, 1f) else 0f
                scrollTo(0, (k * range()).toInt())
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                grabbing = false
                grab(false)
                postDelayed(hideBar, 1200L)
            }
        }
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (grabbing || (e.actionMasked == MotionEvent.ACTION_DOWN && onThumb(e.x, e.y))) return dragBar(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                moved = false
                downX = e.x; downY = e.y
                lastY = e.y
                back?.cancel()
                back = null
                if (over != 0f) { pulling = true; raw = unoffset(over) }
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.y - lastY
                lastY = e.y
                if (abs(e.y - downY) > slop || abs(e.x - downX) > slop) moved = true
                // Caught (by a card, say) while lowered or springing: carry on from where it is.
                if (!pulling && over != 0f) { pulling = true; raw = unoffset(over) }
                if (pulling && rest > 0f) {
                    raw += dy
                    if (offset(raw) <= 0f) {
                        // Pushed all the way back up: in its place again, and it scrolls from here.
                        rest = 0f
                        onRest?.invoke(false)
                        pulling = false
                        put(0f)
                        val down = MotionEvent.obtain(e)
                        down.action = MotionEvent.ACTION_DOWN
                        super.onTouchEvent(down)
                        down.recycle()
                    } else put(offset(raw))
                    return true
                }
                if (pulling) {
                    val was = raw
                    raw += dy
                    if (was != 0f && Math.signum(raw) != Math.signum(was) || raw == 0f) {
                        // Back past where it belongs: it scrolls normally again from here.
                        pulling = false
                        put(0f)
                        val down = MotionEvent.obtain(e)
                        down.action = MotionEvent.ACTION_DOWN
                        super.onTouchEvent(down)
                        down.recycle()
                    } else {
                        put(give(raw))
                        // Where it can rest lower, a tick says it will stay once let go.
                        val r = restAt()
                        if (r > 0f) {
                            val past = over > keepAt(r)
                            if (past != pastKeep) { pastKeep = past; if (past) Buzz.buzz(this, Buzz.Kind.TICK) }
                        }
                    }
                    return true
                }
                if ((dy > 0f && !canScrollVertically(-1)) || (dy < 0f && !canScrollVertically(1))) {
                    pulling = true
                    raw = dy
                    put(give(raw))
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                pulling = false
                pastKeep = false
                if (over != 0f) {
                    if (over > 0f) onPull?.invoke(over, true)
                    val r = restAt()
                    val keep = when {
                        r <= 0f || e.actionMasked == MotionEvent.ACTION_CANCEL && rest == 0f -> false
                        // Lowered, a tap on the space above puts it back, and so does any real push up: a page
                        // left lowered keeps its end under the dock, so a short push mustn't spring it down again.
                        rest > 0f -> moved && over > r - minOf(r * 0.12f, 28 * d)
                        else -> over > keepAt(r)
                    }
                    if (keep != (rest > 0f)) { rest = if (keep) r else 0f; onRest?.invoke(keep); if (keep) Buzz.buzz(this, Buzz.Kind.SOFT) }
                    springBack(0f)
                }
            }
        }
        return super.onTouchEvent(e)
    }

    private fun springBack(speed: Float) {
        back?.cancel()
        val s = if (speed == 0f) Motion.sheet(over) else Motion.arrive(over)
        if (speed != 0f) s.snap(over, speed)
        s.to(rest)
        back = Motion.run(this, s, { v -> put(v) }, { back = null })
    }

    // A fling that reaches an end bounces off it a little, as fast as it was going.
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        for (f in heard) f()
        // A long page: the bar shows while it moves, and goes a moment after.
        if (t != oldt && long()) { bar(true); removeCallbacks(hideBar); if (!grabbing) postDelayed(hideBar, 1200L) }
        val now = System.nanoTime()
        val dt = (now - lastT) / 1e9f
        if (dt in 0.001f..0.1f) flingV = (t - lastScroll) / dt
        lastT = now
        lastScroll = t
        if (touching || back != null) return
        val atTop = t <= 0 && flingV < -1500 * d
        val atBottom = !canScrollVertically(1) && flingV > 1500 * d
        if (atTop || atBottom) {
            springBack(-flingV * 0.1f)
            flingV = 0f
        }
    }
}

/** A colour coming in from clear, eased (slow at both ends), so an edge it fades over never shows as a line. */
object Ease {
    private val at = floatArrayOf(0f, 0.15f, 0.3f, 0.45f, 0.6f, 0.75f, 0.9f, 1f)

    /** Clear at [from], [color] at [to] and below, going down the screen. */
    /** For the CI emulator only (set by debug builds' screenshot hooks, whose software graphics die on the eased one): a plain 2-colour fade. */
    var simple = false

    fun down(from: Float, to: Float, color: Int): android.graphics.LinearGradient {
        if (simple) return android.graphics.LinearGradient(0f, from, 0f, to, Retro.withAlpha(color, 0f), color, android.graphics.Shader.TileMode.CLAMP)
        val colors = IntArray(at.size) { i -> val t = at[i]; Retro.withAlpha(color, t * t * (3 - 2 * t)) }
        return android.graphics.LinearGradient(0f, from, 0f, to, colors, at, android.graphics.Shader.TileMode.CLAMP)
    }
}

/**
 * The dock's background: the screen's own backdrop (near-black with its film grain, see [Backdrop]),
 * clear at the dock's very top and solid [fade] pixels down, so the list melts into it with no edge.
 */
private class DockFade(private val fade: Float, private val ground: () -> Int = { Retro.BG }) : android.graphics.drawable.Drawable() {
    private val p = Paint()
    private val grain = Paint().apply { alpha = 10 }
    private var shaderFor = -1
    private var bgFor = 0
    private var frostFor: Boolean? = null
    override fun draw(c: Canvas) {
        val b = bounds
        val bg = ground()
        if (shaderFor != b.top || bgFor != bg || frostFor != Page.frosted) {
            shaderFor = b.top
            bgFor = bg
            frostFor = Page.frosted
            // Frosted, it's tinted glass the blurred list shows through; otherwise solid.
            val solid = if (Page.frosted) Retro.withAlpha(bg, 0.62f) else bg
            p.shader = Ease.down(b.top.toFloat(), b.top + fade, solid)
            // The grain comes in with the colour, so the solid part looks exactly like the screen.
            val mask = Ease.down(b.top.toFloat(), b.top + fade, -0x1)
            grain.shader = android.graphics.ComposeShader(Glass.noise(), mask, android.graphics.PorterDuff.Mode.DST_IN)
        }
        c.drawRect(b, p)
        c.drawRect(b, grain)
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { p.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/**
 * A sheet that rises from the bottom on a spring, like Bloom's picker: a handle at the top, and the
 * screen behind it softly blurred and dimmed, so the sheet reads as a pane of frosted glass. Pull it
 * down to close (past 100dp, or flicked), otherwise it springs back.
 */
@SuppressLint("ViewConstructor")
open class Sheet(ctx: Context, private val onClosed: () -> Unit = {}) : FrameLayout(ctx) {
    protected val d = resources.displayMetrics.density
    val panel = Ui.vbox(ctx)
    val body = Ui.vbox(ctx)
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    var closing = false
        private set
    /** How far up the panel is: 0 = below the screen, 1 = in place. */
    private val rise = Motion.sheet(0f)
    private var riser: Motion.Runner? = null
    private var travel = 600 * d
    private var behind: List<View> = emptyList()

    init {
        setBackgroundColor(Retro.withAlpha(Retro.BG, 0.42f))
        isClickable = true
        setOnClickListener { close() }
        panel.isClickable = true
        panel.background = Glass(28 * d, d, Retro.withAlpha(Retro.SHEET, 0.86f)).apply { flatBottom = true }
        panel.setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), (20 * d).toInt())
        val handle = View(ctx)
        handle.background = GradientDrawable().apply { cornerRadius = 2 * d; setColor(Retro.withAlpha(Retro.INK, 0.25f)) }
        panel.addView(handle, LinearLayout.LayoutParams((44 * d).toInt(), (4 * d).toInt()).apply {
            gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = (12 * d).toInt()
        })
        panel.addView(body, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        addView(panel, LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.BOTTOM))
    }

    /** Its glass runs down under the navigation bar (or to the keyboard), its words kept above it. */
    fun bars(bottom: Int) {
        val want = (20 * d).toInt() + bottom
        if (panel.paddingBottom != want) panel.setPadding(panel.paddingLeft, panel.paddingTop, panel.paddingRight, want)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Over a screen that already keeps clear of the bars, nothing to add.
        if (((parent as? View)?.paddingBottom ?: 0) == 0) bars((context as? MainActivity)?.barsNow?.bottom ?: 0)
    }

    fun open() {
        alpha = 0f
        animate().alpha(1f).setDuration(200).setStartDelay(0).start()
        panel.translationY = 600 * d
        rise.snap(0f)
        springUp()
        blurBehind(true)
    }

    /** Up into place on the sheet spring, from wherever the panel is now. */
    private fun springUp() {
        riser?.cancel()
        travel = maxOf(panel.height.toFloat(), 600 * d)
        rise.snap((1f - panel.translationY / travel).coerceIn(0f, 1f))
        rise.to(1f)
        riser = Motion.run(panel, rise, { v -> panel.translationY = (1f - v) * travel })
    }

    fun close() {
        if (closing) return
        closing = true
        riser?.cancel()
        onClosed()
        blurBehind(false)
        // Down and away on the leave spring, from wherever it is (mid-pull, say); taken out once it's gone.
        animate().cancel()
        val from = alpha
        val travelOut = panel.height.toFloat() + 40 * d
        val startY = panel.translationY
        val out = Motion.leave(0f)
        out.to(1f)
        var gone = false
        val remove = { if (!gone) { gone = true; (parent as? ViewGroup)?.removeView(this) } }
        Motion.run(this, out, { k ->
            panel.translationY = startY + (travelOut - startY) * k
            alpha = from * (1f - k)
        }, remove)
        postDelayed(remove, 600)
    }

    /** The screen under the sheet goes soft as it rises, and sharp again as it leaves. */
    private var blurRun: android.animation.ValueAnimator? = null
    private var blurNow = 0f

    private fun blurBehind(on: Boolean) {
        val p = parent as? ViewGroup ?: return
        if (on) behind = (0 until p.childCount).map { p.getChildAt(it) }.filter { it !== this && it !is Sheet && it.visibility == View.VISIBLE }
        val views = behind
        if (views.isEmpty()) return
        // Closed while still opening: the opening stops where it is (else its last frames put the blur back for good).
        blurRun?.cancel()
        val a = android.animation.ValueAnimator.ofFloat(blurNow, if (on) 1f else 0f)
        blurRun = a
        a.duration = if (on) 320L else 220L
        a.interpolator = DecelerateInterpolator(1.6f)
        a.addUpdateListener {
            blurNow = it.animatedValue as Float
            val r = 14f * d * blurNow
            val fx = if (r < 0.5f) null else android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP)
            for (v in views) v.setRenderEffect(fx)
        }
        if (!on) a.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) { for (v in views) v.setRenderEffect(null) }
        })
        a.start()
    }

    // ---- Pull down to close ----
    private var downY = 0f
    private var downX = 0f
    private var dragging = false
    private var inList = false
    private var vt: VelocityTracker? = null
    private val spot = IntArray(2)

    /** Is the finger on a list inside the sheet that's scrolled down? Then pulling down scrolls it back first. */
    private fun scrolledUnder(v: View, x: Float, y: Float): Boolean {
        if (v.visibility != View.VISIBLE) return false
        v.getLocationOnScreen(spot)
        if (x < spot[0] || x > spot[0] + v.width || y < spot[1] || y > spot[1] + v.height) return false
        if (v is ScrollView && v.canScrollVertically(-1)) return true
        if (v is ViewGroup) for (i in 0 until v.childCount) if (scrolledUnder(v.getChildAt(i), x, y)) return true
        return false
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; dragging = false; inList = scrolledUnder(panel, e.rawX, e.rawY) }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.rawY - downY
                val dx = abs(e.rawX - downX)
                if (!dragging && !inList && dy > slop + 4 * d && dy > dx * 1.4f && e.y > panel.top) {
                    dragging = true
                    vt = VelocityTracker.obtain()
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!dragging) return super.onTouchEvent(e)
        vt?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                riser?.cancel()
                val dy = (e.rawY - downY).coerceAtLeast(0f)
                panel.translationY = dy
                background?.alpha = (255 * (1f - dy / (panel.height.coerceAtLeast(1)))).toInt().coerceIn(0, 255)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.computeCurrentVelocity(1000)
                val v = (vt?.yVelocity ?: 0f) / d
                vt?.recycle(); vt = null
                dragging = false
                if (panel.translationY > 100 * d || v > 900) close()
                else {
                    springUp()
                    background?.alpha = 255
                }
            }
        }
        return true
    }
}

/**
 * A pill that needs a hold, for things that can't be taken back in one tap (Move to Trash): glass
 * tinted [accent], with [glyph] beside the words. Held, it fills from the left like coloured light,
 * a bright edge leading and the glass glowing as it goes; the action runs when it's full. Let go
 * early and it drains back where it came from, and says to hold.
 */
@SuppressLint("ViewConstructor")
class HoldPill(ctx: Context, text: String, private val accent: Int, private val ms: Long, private val note: (String) -> Unit,
               private val onArmed: () -> Unit) : TextView(ctx) {
    private val d = resources.displayMetrics.density
    private val lens = Lens(d, accent).apply { tint = 0.32f }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = android.graphics.Path()
    private val rf = RectF()
    /** How full it looks (0 to 1): the hold's progress, or draining back after an early let-go. */
    private var k = 0f
    private var drain: Motion.Runner? = null
    private var start = 0L
    private var holding = false
    private var done = false
    /** A line drawing beside the words (the bin for Trash). */
    var glyph: Glyphs.G? = null
        set(v) { field = v; pad(); invalidate() }
    private val tick = object : Runnable {
        override fun run() {
            if (!holding) return
            val held = System.currentTimeMillis() - start - 160L
            show((held.toFloat() / ms).coerceIn(0f, 1f))
            if (k >= 1f) {
                holding = false; done = true
                Buzz.buzz(this@HoldPill, Buzz.Kind.LONG)
                onArmed()
            } else postOnAnimation(this)
        }
    }

    init {
        this.text = text
        typeface = Fonts.bodyMedium
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(Lens.on(accent))
        gravity = Gravity.CENTER
        pad()
        background = lens
        edge.style = Paint.Style.STROKE
        edge.strokeWidth = 2f * d
        edge.strokeCap = Paint.Cap.ROUND
    }

    private fun pad() {
        val g = if (glyph != null) 26 * d else 0f
        setPadding((20 * d + g).toInt(), (14 * d).toInt(), (20 * d).toInt(), (14 * d).toInt())
    }

    /** For the screenshots: as if held [v] of the way. */
    fun demoHold(v: Float) = show(v)

    private fun show(v: Float) {
        k = v
        lens.lit = v
        lens.tint = 0.32f + 0.68f * v
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        shape.reset()
        rf.set(d / 2f, d / 2f, w - d / 2f, h - d / 2f)
        shape.addRoundRect(rf, h / 2f, h / 2f, android.graphics.Path.Direction.CW)
        fill.shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(),
            Retro.withAlpha(accent, 0.5f), Retro.withAlpha(accent, 0.3f), android.graphics.Shader.TileMode.CLAMP)
        edge.shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(0, Retro.withAlpha(Lens.on(accent), 0.9f), 0), null, android.graphics.Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        if (k > 0.002f) {
            val x = width * k
            c.save()
            c.clipPath(shape)
            c.drawRect(0f, 0f, x, height.toFloat(), fill)
            if (k < 0.998f) c.drawLine(x, 3 * d, x, height - 3 * d, edge)
            c.restore()
        }
        glyph?.let { g ->
            val tw = paint.measureText(text, 0, text.length)
            val left = paddingLeft + (width - paddingLeft - paddingRight - tw) / 2f
            ink.color = currentTextColor
            ink.strokeWidth = 1.9f * d
            Glyphs.draw(c, g, left - 15 * d, height / 2f, 18 * d, ink)
        }
        super.onDraw(c)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (done) return true
                drain?.cancel()
                holding = true; start = System.currentTimeMillis() - (k * ms).toLong() - 160L
                Buzz.buzz(this, Buzz.Kind.SOFT)
                Motion.squeeze(this, 0.96f)
                postOnAnimation(tick)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                Motion.squeeze(this, 1f)
                if (holding && !done) {
                    holding = false
                    if (e.actionMasked == MotionEvent.ACTION_UP && k < 0.15f) note("Hold to ${text.toString().lowercase().removePrefix("hold to ")}")
                    val s = Motion.settle(k)
                    s.to(0f)
                    drain = Motion.run(this, s, { v -> show(v.coerceAtLeast(0f)) })
                }
            }
        }
        return true
    }
}

/** Something opened by holding (see [Hold]) that follows the same finger until it lifts. */
interface Held {
    fun track(rawX: Float, rawY: Float, up: Boolean)
    /** The touch was taken away (the list scrolled, say): stop without choosing anything. */
    fun cancel() {}
}

/**
 * A hold on a view that opens a menu ([MenuPop]) and keeps following the same finger, so you can slide
 * onto a choice and let go there without lifting. A quick tap still works as a tap.
 */
object Hold {
    @SuppressLint("ClickableViewAccessibility")
    /** [tap]: a tap opens it too (things whose details are all there is to them). */
    fun attach(v: View, tap: Boolean = false, open: (Float, Float) -> Held?) {
        val slop = ViewConfiguration.get(v.context).scaledTouchSlop
        var held: Held? = null
        var fired = false
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        val fire = Runnable {
            v.parent?.requestDisallowInterceptTouchEvent(true)
            Motion.squeeze(v, 1f)
            Press.light(v, 0f, 0f, false)
            fired = true
            held = open(lastX, lastY)
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    held = null; fired = false
                    downX = e.rawX; downY = e.rawY; lastX = e.rawX; lastY = e.rawY
                    Press.down(v, e.x, e.y, 0.9f)
                    v.postDelayed(fire, Motion.HOLD_MS)
                }
                MotionEvent.ACTION_MOVE -> {
                    lastX = e.rawX; lastY = e.rawY
                    val h = held
                    if (h != null) h.track(e.rawX, e.rawY, false)
                    else if (!fired && kotlin.math.hypot(e.rawX - downX, e.rawY - downY) > slop) { v.removeCallbacks(fire); Press.up(v, e.x, e.y, false) }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(fire)
                    val h = held
                    Press.up(v, e.x, e.y, h == null && !fired && kotlin.math.hypot(e.rawX - downX, e.rawY - downY) <= slop)
                    if (h != null) h.track(e.rawX, e.rawY, true)
                    else if (!fired) {
                        if (kotlin.math.hypot(e.rawX - downX, e.rawY - downY) <= slop) {
                            if (tap) { Buzz.buzz(v, Buzz.Kind.TICK); open(e.rawX, e.rawY) } else v.performClick()
                        }
                    }
                    held = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(fire)
                    Press.up(v, e.x, e.y, false)
                    held = null
                }
            }
            true
        }
    }
}

/**
 * A small frosted menu that grows out of the button that opened it (a note's options), with rows you
 * tap, and [tiles] across its top for the things used most (round buttons with a word under each).
 * A row with a hold time is held instead (it fills as you hold), for Trash. A tap outside, Back, or
 * picking something closes it. Opened by a hold, the same finger can slide onto a choice and let go
 * there (the one under it lights up); letting go anywhere else leaves it open to tap.
 * [beside]: it opens next to the anchor (a card on the board), under it in the top half of the screen
 * and over it in the bottom half, rather than over a button in the dock.
 */
class MenuPop(ctx: Context, private val anchor: View, rows: List<Row>, private val note: (String) -> Unit,
              private val onClosed: () -> Unit = {}, tiles: List<Row> = emptyList(),
              private val beside: Boolean = false, private val grid: Boolean = false,
              header: View? = null) : FrameLayout(ctx), Held {
    /** [detail] is said quietly on the right (a count); [on] is where you are now; [gap] draws a rule above it. */
    class Row(val label: String, val glyph: Glyphs.G, val color: Int = Retro.INK, val holdMs: Long = 0L,
              val detail: String? = null, val on: Boolean = false, val gap: Boolean = false, val run: () -> Unit)

    private val d = resources.displayMetrics.density
    private val card = Ui.vbox(ctx)
    private val lines = ArrayList<View>()
    /** What a sliding finger can land on: each tile and each row that's tapped (not held). */
    private val targets = ArrayList<Pair<View, Row>>()
    private var hovered: View? = null
    private val spot = IntArray(2)
    private val grow = Motion.pop(0f)
    private var runner: Motion.Runner? = null
    var closing = false
        private set

    init {
        isClickable = true
        setOnClickListener { close() }
        card.isClickable = true
        // A choice swells under a sliding finger: it can grow past its row.
        card.clipChildren = false
        card.clipToPadding = false
        // Nearly solid: whatever is under it (cards, words) mustn't read through the rows.
        card.background = Glass(24 * d, d, Retro.withAlpha(Retro.SHEET, 0.985f), Glass.Depth.FLOAT)
        card.setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
        // Held for details: what there is to know about it at the top, what can be done under it.
        if (header != null) {
            card.addView(header, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
            lines.add(header)
            if (rows.isNotEmpty() || tiles.isNotEmpty()) card.addView(View(ctx).apply { setBackgroundColor(Retro.withAlpha(Retro.INK, 0.08f)) }, LinearLayout.LayoutParams(Ui.MATCH, d.toInt().coerceAtLeast(1)).apply {
                topMargin = (2 * d).toInt(); bottomMargin = (4 * d).toInt(); leftMargin = (14 * d).toInt(); rightMargin = (14 * d).toInt()
            })
        }
        if (tiles.isNotEmpty()) {
            val strip = Ui.hbox(ctx)
            strip.clipChildren = false
            strip.clipToPadding = false
            strip.setPadding(0, (6 * d).toInt(), 0, (4 * d).toInt())
            for (t in tiles) {
                val v = Tile(ctx, t) { close(); t.run() }
                strip.addView(v, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
                targets.add(v to t)
            }
            card.addView(strip, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
            lines.add(strip)
            // A rule under the tiles only when rows follow.
            if (rows.isNotEmpty()) card.addView(View(ctx).apply { setBackgroundColor(Retro.withAlpha(Retro.INK, 0.08f)) }, LinearLayout.LayoutParams(Ui.MATCH, d.toInt().coerceAtLeast(1)).apply {
                topMargin = (4 * d).toInt(); bottomMargin = (4 * d).toInt(); leftMargin = (14 * d).toInt(); rightMargin = (14 * d).toInt()
            })
        }
        // A long list (many labels) scrolls inside the card instead of running off the top: as many rows
        // show as the screen has room for above the dock.
        val room = ((resources.displayMetrics.heightPixels / d - 240f) / 50f).toInt().coerceAtLeast(9)
        val many = (if (grid) (rows.size + 1) / 2 else rows.size) > room
        val into = if (many) Ui.vbox(ctx) else card
        // [grid]: two to a line, half as tall (the places).
        // In a grid, a row with [Row.gap] starts a new group under a hairline (labels apart from places, say).
        val groups = if (!grid) emptyList() else rows.fold(ArrayList<ArrayList<Row>>()) { acc, r ->
            if (acc.isEmpty() || r.gap) acc.add(ArrayList()); acc.last().add(r); acc
        }
        if (grid) for ((g, group) in groups.withIndex()) for ((p, pair) in group.chunked(2).withIndex()) {
            if (g > 0 && p == 0) into.addView(View(ctx).apply { setBackgroundColor(Retro.withAlpha(Retro.INK, 0.08f)) },
                LinearLayout.LayoutParams(Ui.MATCH, d.toInt().coerceAtLeast(1)).apply {
                    topMargin = (4 * d).toInt(); bottomMargin = (4 * d).toInt(); leftMargin = (14 * d).toInt(); rightMargin = (14 * d).toInt()
                })
            val line = Ui.hbox(ctx)
            for (r in pair) {
                val v = MenuRow(ctx, r, note, compact = true) { close(); r.run() }
                line.addView(v, LinearLayout.LayoutParams(0, (44 * d).toInt(), 1f))
                if (r.holdMs == 0L) targets.add(v to r)
            }
            if (pair.size == 1) line.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            into.addView(line, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
            if (!many) lines.add(line)
        }
        else for ((i, r) in rows.withIndex()) {
            // Never a second rule straight under the tiles' own.
            val underTiles = i == 0 && into === card && tiles.isNotEmpty()
            if ((r.holdMs > 0 || r.gap) && into.childCount > 0 && !underTiles) {
                val rule = View(ctx).apply { setBackgroundColor(Retro.withAlpha(Retro.INK, 0.08f)) }
                into.addView(rule, LinearLayout.LayoutParams(Ui.MATCH, d.toInt().coerceAtLeast(1)).apply {
                    topMargin = (4 * d).toInt(); bottomMargin = (4 * d).toInt(); leftMargin = (14 * d).toInt(); rightMargin = (14 * d).toInt()
                })
            }
            val v = MenuRow(ctx, r, note, false) { close(); r.run() }
            into.addView(v, LinearLayout.LayoutParams(Ui.MATCH, ((if (tiles.isEmpty()) 50 else 46) * d).toInt()))
            if (!many) lines.add(v)
            if (r.holdMs == 0L) targets.add(v to r)
        }
        if (many) {
            val sv = ScrollView(ctx)
            sv.isVerticalScrollBarEnabled = false
            sv.overScrollMode = View.OVER_SCROLL_NEVER
            sv.addView(into)
            card.addView(sv, LinearLayout.LayoutParams(Ui.MATCH, (room * (if (grid) 44 else 50) * d).toInt()))
            lines.add(sv)
        }
        card.alpha = 0f
        addView(card, LayoutParams(((if (grid) 320 else if (header != null) 300 else if (tiles.isEmpty()) 232 else 292) * d).toInt(), Ui.WRAP))
    }

    /** Opens over [parent] (a full-screen layer), springing out of the anchor. */
    fun open(parent: ViewGroup) {
        parent.addView(this, ViewGroup.LayoutParams(Ui.MATCH, Ui.MATCH))
        Buzz.buzz(anchor, Buzz.Kind.TICK)
        post {
            place()
            runner = Motion.run(card, grow.also { it.to(1f) }, { v -> frame(v) })
        }
    }

    private fun place() {
        val me = IntArray(2)
        val at = IntArray(2)
        getLocationInWindow(me)
        anchor.getLocationInWindow(at)
        val right = (at[0] - me[0] + anchor.width).toFloat()
        val top = (at[1] - me[1]).toFloat()
        // Never under the phone's own bar at the bottom.
        val floor = height - (rootWindowInsets?.getInsets(android.view.WindowInsets.Type.systemBars())?.bottom ?: 0) - 12 * d
        if (beside) {
            // Centred on the card; under it if it's high on the screen, over it if it's low.
            val mid = at[0] - me[0] + anchor.width / 2f
            card.x = (mid - card.width / 2f).coerceIn(12 * d, width - card.width - 12 * d)
            val below = top + anchor.height * anchor.scaleY + 10 * d
            card.y = if (top + anchor.height / 2f < height / 2f) below.coerceAtMost(floor - card.height)
                else (top - 10 * d - card.height).coerceAtLeast(12 * d)
            card.pivotX = mid - card.x
            card.pivotY = if (card.y > top) 0f else card.height.toFloat()
            return
        }
        // Centred over the button (kept on the screen near its edges).
        val mid = right - anchor.width / 2f
        card.x = (mid - card.width / 2f).coerceIn(12 * d, width - card.width - 12 * d)
        card.y = (top - 10 * d - card.height).coerceAtLeast(12 * d)
        // It grows from the button's middle.
        card.pivotX = mid - card.x
        card.pivotY = top + anchor.height / 2f - card.y
    }

    /** How dark the screen behind goes while it's open (it softens what's under it, so the menu reads first). */
    private var shade = 0f
        set(v) { field = v; setBackgroundColor(Retro.withAlpha(0xFF000000.toInt(), 0.38f * v.coerceIn(0f, 1f))) }

    private fun frame(v: Float) {
        val k = v.coerceAtLeast(0f)
        shade = k
        card.scaleX = 0.35f + 0.65f * v
        card.scaleY = 0.35f + 0.65f * v
        card.alpha = (k * 2.5f).coerceAtMost(1f)
        // The rows come in from the bottom up, nearest the thumb first.
        for ((i, row) in lines.asReversed().withIndex()) {
            val r = ((k - 0.12f - i * 0.07f) / 0.5f).coerceIn(0f, 1f)
            row.alpha = r
            row.translationY = 8 * d * (1f - r)
        }
    }

    /** The same finger that held the button, sliding: the choice under it lights; let go on one to pick it. */
    override fun track(rawX: Float, rawY: Float, up: Boolean) {
        if (closing) return
        val over = targets.firstOrNull { (v, _) ->
            v.getLocationOnScreen(spot)
            rawX >= spot[0] && rawX < spot[0] + v.width && rawY >= spot[1] && rawY < spot[1] + v.height
        }
        hover(over?.first)
        if (!up) return
        hover(null)
        over?.let { (_, r) ->
            Buzz.buzz(this, Buzz.Kind.TICK)
            close()
            r.run()
        }
    }

    private fun hover(v: View?) {
        if (v === hovered) return
        hovered?.let { lit(it, false) }
        hovered = v
        v?.let { lit(it, true); Buzz.buzz(it, Buzz.Kind.SOFT) }
    }

    private fun lit(v: View, on: Boolean) {
        when (v) {
            is Tile -> Motion.squeeze(v, if (on) 1.12f else 1f)
            is MenuRow -> v.hover(on)
        }
    }

    /** For the screenshots: the [i]th choice lit, as if a finger had slid onto it. */
    fun demoHover(i: Int) { hover(targets.getOrNull(i)?.first) }

    /** For the screenshots: the held row as if held [v] of the way. */
    fun demoHold(v: Float) { lines.filterIsInstance<MenuRow>().lastOrNull { it.held }?.demo(v) }

    fun close() {
        if (closing) return
        closing = true
        runner?.cancel()
        onClosed()
        card.animate().scaleX(0.9f).scaleY(0.9f).alpha(0f).setDuration(140).setStartDelay(0)
            .setUpdateListener { shade = card.alpha }
            .withEndAction { (parent as? ViewGroup)?.removeView(this) }.start()
    }

    /** One of the tiles across the top: a round glass button in the row's colour, and its word under it. */
    private class Tile(ctx: Context, private val row: Row, private val picked: () -> Unit) : LinearLayout(ctx) {
        private val d = resources.displayMetrics.density
        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val b = RoundButton(ctx, row.glyph, filled = row.color != Retro.INK, accent = row.color) { picked() }.apply { size = 46 }
            addView(b, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
            addView(Ui.text(ctx, row.label, 11.5f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER; isSingleLine = true },
                LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { topMargin = (5 * d).toInt() })
        }
    }

    /** One row: a coloured line drawing and words; held rows fill with their colour as you hold. */
    private class MenuRow(ctx: Context, private val row: Row, private val note: (String) -> Unit, private val compact: Boolean = false,
                          private val picked: () -> Unit) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val text = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Fonts.body; textSize = (if (compact) 14.5f else 15.5f) * d; color = Retro.INK
        }
        // Half-width rows: the drawing, words and count closer together.
        private val glyphX get() = (if (compact) 20 else 26) * d
        private val textX get() = (if (compact) 40 else 50) * d
        private val endPad get() = (if (compact) 12 else 18) * d
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = row.color; strokeWidth = 1.9f * d }
        private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rf = RectF()
        private var press = 0f
        private var k = 0f
        private var start = 0L
        private var holding = false
        private var done = false
        private var drain: Motion.Runner? = null
        val held get() = row.holdMs > 0
        fun demo(v: Float) { k = v; invalidate() }
        /** A sliding finger is over it. */
        fun hover(on: Boolean) { press = if (on) 1f else 0f; invalidate() }
        private val tick = object : Runnable {
            override fun run() {
                if (!holding) return
                k = ((System.currentTimeMillis() - start - 120L).toFloat() / row.holdMs).coerceIn(0f, 1f)
                invalidate()
                if (k >= 1f) {
                    holding = false; done = true
                    Buzz.buzz(this@MenuRow, Buzz.Kind.LONG)
                    picked()
                } else postOnAnimation(this)
            }
        }

        override fun onDraw(c: Canvas) {
            rf.set(0f, 0f, width.toFloat(), height.toFloat())
            val r = 18 * d
            if (press > 0f || row.on) {
                wash.color = Retro.withAlpha(if (row.on) row.color else Retro.INK, if (row.on) 0.16f + 0.06f * press else 0.07f * press)
                c.drawRoundRect(rf, r, r, wash)
            }
            if (k > 0.002f) {
                c.save()
                c.clipRect(0f, 0f, width * k, height.toFloat())
                wash.color = Retro.withAlpha(row.color, 0.34f)
                c.drawRoundRect(rf, r, r, wash)
                c.restore()
            }
            val cy = height / 2f
            Glyphs.draw(c, row.glyph, glyphX, cy, (if (compact) 16 else 18) * d, ink)
            text.color = if (row.holdMs > 0) Retro.blend(Retro.INK, row.color, 0.35f) else Retro.INK
            val said = if (row.holdMs > 0 && k > 0.02f && !done) "Keep holding" else row.label
            // A count keeps its room; a long name ends in "…" before it.
            val count = row.detail?.let { text.measureText(it) + 8 * d } ?: 0f
            val words = android.text.TextUtils.ellipsize(said, text, (width - endPad - textX - count).coerceAtLeast(0f), android.text.TextUtils.TruncateAt.END).toString()
            c.drawText(words, textX, cy + 5.5f * d, text)
            row.detail?.let { full ->
                // Never over the words: what doesn't fit ends in "…".
                val room = width - endPad - (textX + text.measureText(words) + 8 * d)
                if (room < 14 * d) return@let
                val t = android.text.TextUtils.ellipsize(full, text, room, android.text.TextUtils.TruncateAt.END).toString()
                val was = text.color
                text.color = Retro.DIM
                c.drawText(t, width - endPad - text.measureText(t), cy + 5.5f * d, text)
                text.color = was
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (done) return true
                    press = 1f; invalidate()
                    if (row.holdMs > 0) {
                        drain?.cancel()
                        holding = true
                        start = System.currentTimeMillis() - (k * row.holdMs).toLong() - 120L
                        Buzz.buzz(this, Buzz.Kind.SOFT)
                        postOnAnimation(tick)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    press = 0f
                    val inside = e.x in 0f..width.toFloat() && e.y in 0f..height.toFloat()
                    if (row.holdMs > 0) {
                        if (holding && !done) {
                            holding = false
                            if (e.actionMasked == MotionEvent.ACTION_UP && k < 0.15f) note("Hold to ${row.label.lowercase()}")
                            val s = Motion.settle(k)
                            s.to(0f)
                            drain = Motion.run(this, s, { v -> k = v.coerceAtLeast(0f); invalidate() })
                        }
                    } else if (e.actionMasked == MotionEvent.ACTION_UP && inside && !done) {
                        done = true
                        Buzz.buzz(this, Buzz.Kind.TICK)
                        picked()
                    }
                    invalidate()
                }
            }
            return true
        }
    }
}

/**
 * The dock's liquid glass: within a few dp of each button's edge, what's under it is bent, pulled in
 * from just outside the edge (most right at the edge), with its colours parted a little and a touch of
 * light, as a curved pane of glass would. A shader on the phone's GPU, made once; if the phone can't
 * make it, the dock is simply frosted as before.
 */
object LiquidGlass {
    const val MAX = 6
    private var made = false
    private var shader: android.graphics.RuntimeShader? = null
    /** Off only for a measurement in CI (a build's debug hooks), to compare with it on. */
    var enabled = true

    fun shader(): android.graphics.RuntimeShader? {
        if (!enabled) return null
        if (!made) {
            made = true
            shader = try { android.graphics.RuntimeShader(AGSL) } catch (e: RuntimeException) {
                android.util.Log.w("VaultGlass", "No liquid glass: ${e.message}")
                null
            }
        }
        return shader
    }

    private val AGSL = """
        uniform shader content;
        uniform float4 rect0;
        uniform float4 rect1;
        uniform float4 rect2;
        uniform float4 rect3;
        uniform float4 rect4;
        uniform float4 rect5;
        uniform float w0;
        uniform float w1;
        uniform float w2;
        uniform float w3;
        uniform float w4;
        uniform float w5;
        uniform float band;
        uniform float bend;

        // How far, and which way, light is pulled from at p by one button (a rounded rect).
        float2 pull(float2 p, float4 r) {
            if (r.z <= r.x) return float2(0.0);
            float2 c = (r.xy + r.zw) * 0.5;
            float2 h = (r.zw - r.xy) * 0.5;
            float rad = min(h.x, h.y);
            float2 q = abs(p - c) - h + rad;
            float d = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - rad;
            if (d >= 0.0 || d <= -band) return float2(0.0);
            float2 s = sign(p - c);
            float2 n = float2(0.0, s.y);
            if (q.x > 0.0 && q.y > 0.0) {
                n = normalize(q) * s;
            } else if (q.x > q.y) {
                n = float2(s.x, 0.0);
            }
            float t = 1.0 + d / band;
            return n * (bend * t * t);
        }

        half4 main(float2 p) {
            float2 off = pull(p, rect0) * w0 + pull(p, rect1) * w1 + pull(p, rect2) * w2 + pull(p, rect3) * w3 + pull(p, rect4) * w4 + pull(p, rect5) * w5;
            if (off.x == 0.0 && off.y == 0.0) return content.eval(p);
            half4 g = content.eval(p + off);
            half r = content.eval(p + off * 1.35).r;
            half b = content.eval(p + off * 0.65).b;
            float k = length(off) / bend;
            half3 lit = half3(r, g.g, b) * half(1.0 + 0.5 * k) + half3(0.13 * k * k);
            return half4(min(lit, half3(g.a)), g.a);
        }
    """.trimIndent()
}
