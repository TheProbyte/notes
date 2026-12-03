package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A canvas in a note: photos and GIFs set wherever you like, and drawing.
 *
 * Tap a photo to pick it: a frame with four corners comes round it. Drag it to move it, drag a corner
 * (or pinch) to size it. It snaps to the edges and the middle, to the other photos' edges and to
 * the usual widths (whole, half, a third), with a thin line showing what it lined up with. Tap it
 * again to open it. Holding an unpicked photo picks it up straight away. A plain drag scrolls the page.
 *
 * While [drawing], a finger draws with the [pen] in [color] (or rubs strokes out, [erasing]); the
 * canvas grows as you draw near its bottom, and the bar at the bottom pulls it taller or shorter.
 */
@SuppressLint("ViewConstructor")
class CanvasView(ctx: Context, private val note: Note, val block: Block, private val readOnly: Boolean, private val events: Events) : View(ctx) {
    interface Events {
        /** Something moved, was sized or drawn: keep it (and a step for undo). */
        fun changed()
        /** A photo was picked (or none is now). */
        fun picked(v: CanvasView, p: Pic?)
        /** A picked photo was tapped again. */
        fun open(a: Attachment)
    }

    private val d = resources.displayMetrics.density
    private val w get() = width.toFloat().coerceAtLeast(1f)

    /** Drawing with a finger instead of moving photos. */
    var drawing = false
        set(v) {
            if (field == v) return
            field = v
            if (v) { select(null); block.tall = maxOf(block.tall, Arrange.bottom(block, note) + 0.08f, 0.62f) }
            else block.tall = Arrange.bottom(block, note)
            requestLayout(); invalidate()
            if (!v) systemGestureExclusionRects = emptyList()
        }
    var pen: Ink.Pen = Ink.PENS[1]
    var color: Int = Retro.INK
    var erasing = false

    var selected: Pic? = null
        private set
    private val sel = Motion.pop(0f)
    private var selRun: Motion.Runner? = null
    /** 1 while a photo is held up (moving or sizing): its shadow deepens. */
    private val lift = Motion.press(0f)
    private var liftRun: Motion.Runner? = null

    private val bmps = HashMap<String, Bitmap>()
    private val shaders = HashMap<String, BitmapShader>()
    private val movies = HashMap<String, AnimatedImageDrawable>()
    private val asked = HashSet<String>()
    private val img = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.2f * d; pathEffect = android.graphics.DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f) }
    private val m = Matrix()
    private val r = RectF()
    private val clip = Path()
    private val radius = 12 * d

    // The stroke being drawn, in this view's pixels.
    private var pts = FloatArray(512)
    private var n = 0
    private val live = Path()

    init {
        isClickable = !readOnly
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    // ---- Size ----

    /** How tall it shows, as a part of its width: what's on it (drawing: room to draw). */
    private fun shownTall(): Float {
        val b = Arrange.bottom(block, note)
        return if (drawing) maxOf(block.tall, b + 0.02f, 0.3f) else maxOf(b + 0.01f, if (block.isBlank) 0.18f else 0.05f)
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val ww = MeasureSpec.getSize(wSpec)
        setMeasuredDimension(ww, (ww * shownTall()).toInt())
    }

    // While drawing, a stroke starting near the screen's edge draws instead of going back.
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        systemGestureExclusionRects = if (drawing) listOf(android.graphics.Rect(0, 0, width, height)) else emptyList()
    }

    private fun grow() {
        if (shownTall() * w > height + 1) requestLayout()
    }

    private fun aspect(p: Pic) = Arrange.aspect(note.attachment(p.id))

    private fun rectOf(p: Pic, out: RectF) {
        out.set(p.x * w, p.y * w, (p.x + p.w) * w, (p.y + p.w * aspect(p)) * w)
    }

    /** Where [p] shows on screen now, in window coordinates (a photo opening grows out of it). */
    fun picRect(p: Pic): RectF {
        val out = RectF()
        rectOf(p, out)
        val at = IntArray(2)
        getLocationInWindow(at)
        out.offset(at[0].toFloat(), at[1].toFloat())
        return out
    }

    // ---- Drawing it ----

    override fun onDraw(c: Canvas) {
        if (drawing || block.isBlank) {
            // The area you draw in: a well of glass, a little sunk in.
            r.set(0f, 0f, w, height.toFloat())
            wash.color = Retro.withAlpha(Retro.INK, if (drawing) 0.045f else 0.03f)
            c.drawRoundRect(r, 18 * d, 18 * d, wash)
            if (drawing) {
                // The bar to pull it taller.
                wash.color = Retro.withAlpha(Retro.INK, 0.28f)
                r.set(w / 2f - 20 * d, height - 12 * d, w / 2f + 20 * d, height - 7.5f * d)
                c.drawRoundRect(r, 3 * d, 3 * d, wash)
            }
        }
        for (p in block.pics) drawPic(c, p)
        Ink.draw(c, block, w)
        if (n >= 2 && !erasing) c.drawPath(live, Ink.style(color, pen.width * w, pen.kind))
        val s = selected
        if (s != null && s in block.pics) drawFrame(c, s)
        drawGuides(c)
    }

    private fun drawPic(c: Canvas, p: Pic) {
        val a = note.attachment(p.id) ?: return
        rectOf(p, r)
        if (p === selected) {
            val k = lift.value.coerceIn(0f, 1f)
            shadow.color = Retro.withAlpha(android.graphics.Color.BLACK, 0.22f + 0.2f * k)
            shadow.setShadowLayer((10 + 14 * k) * d, 0f, (4 + 8 * k) * d, Retro.withAlpha(android.graphics.Color.BLACK, 0.5f))
            c.drawRoundRect(r, radius, radius, shadow)
        }
        if (Media.animated(a)) {
            val mv = movies[a.file]
            if (mv == null && asked.add(a.file + "#m")) Media.movie(context, a) { got ->
                if (got != null) { movies[a.file] = got; got.callback = this; if (isAttachedToWindow) got.start(); invalidate() }
            }
            if (mv != null) {
                c.save()
                clip.reset(); clip.addRoundRect(r, radius, radius, Path.Direction.CW)
                c.clipPath(clip)
                mv.setBounds(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())
                mv.draw(c)
                c.restore()
                return
            }
        }
        val b = bmps[a.file] ?: Media.thumb(context, a, width) { got -> if (got != null) { bmps[a.file] = got; shaders.remove(a.file); invalidate() } }?.also { bmps[a.file] = it }
        if (b == null) {
            wash.color = Retro.withAlpha(Retro.INK, 0.06f)
            c.drawRoundRect(r, radius, radius, wash)
            return
        }
        val sh = shaders.getOrPut(a.file) { BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        m.setScale(r.width() / b.width, r.height() / b.height)
        m.postTranslate(r.left, r.top)
        sh.setLocalMatrix(m)
        img.shader = sh
        c.drawRoundRect(r, radius, radius, img)
    }

    private fun drawFrame(c: Canvas, p: Pic) {
        val k = sel.value.coerceIn(0f, 1.2f)
        if (k <= 0.01f) return
        rectOf(p, r)
        val out = 3 * d
        r.inset(-out, -out)
        frame.color = Retro.withAlpha(Retro.MUSTARD, 0.9f * k.coerceAtMost(1f))
        c.drawRoundRect(r, radius + out, radius + out, frame)
        // The four corners you drag.
        for (i in 0..3) {
            val x = if (i % 2 == 0) r.left else r.right
            val y = if (i < 2) r.top else r.bottom
            knob.color = Retro.withAlpha(Retro.BG, 0.9f)
            c.drawCircle(x, y, 9 * d * k, knob)
            knob.color = Retro.MUSTARD
            c.drawCircle(x, y, 6 * d * k, knob)
        }
    }

    // Lines showing what a photo lined up with (in parts of the width), or NaN.
    private var guideX = Float.NaN
    private var guideY = Float.NaN

    private fun drawGuides(c: Canvas) {
        guide.color = Retro.withAlpha(Retro.MUSTARD, 0.75f)
        if (!guideX.isNaN()) c.drawLine(guideX * w, 0f, guideX * w, height.toFloat(), guide)
        if (!guideY.isNaN()) c.drawLine(0f, guideY * w, w, guideY * w, guide)
    }

    override fun verifyDrawable(who: Drawable): Boolean = who in movies.values || super.verifyDrawable(who)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        for (mv in movies.values) mv.start()
    }

    override fun onDetachedFromWindow() {
        for (mv in movies.values) mv.stop()
        super.onDetachedFromWindow()
    }

    // ---- Picking ----

    fun select(p: Pic?) {
        if (p === selected) return
        selected = p
        selRun?.cancel()
        if (p != null) { sel.snap(0f); sel.to(1f); Buzz.buzz(this, Buzz.Kind.TICK) } else sel.snap(0f)
        selRun = Motion.run(this, sel, { invalidate() })
        events.picked(this, p)
        invalidate()
    }

    private fun picAt(x: Float, y: Float): Pic? {
        for (p in block.pics.asReversed()) {
            rectOf(p, r)
            if (r.contains(x, y)) return p
        }
        return null
    }

    /** Which corner of [p] is under the finger (0 top left, 1 top right, 2 bottom left, 3 bottom right), or -1. */
    private fun cornerAt(p: Pic, x: Float, y: Float): Int {
        rectOf(p, r)
        val reach = 26 * d
        for (i in 0..3) {
            val cx = if (i % 2 == 0) r.left else r.right
            val cy = if (i < 2) r.top else r.bottom
            if (hypot(x - cx, y - cy) < reach) return i
        }
        return -1
    }

    // ---- Touch ----

    private enum class Act { NONE, WAIT, MOVE, SIZE, PINCH, DRAW, ERASE, TALL }
    private var act = Act.NONE
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var grab: Pic? = null
    private var corner = -1
    private var x0 = 0f
    private var y0 = 0f
    private var w0 = 0f
    private var tall0 = 0f
    private var erased = false
    private val holdToMove = Runnable {
        val p = grab ?: return@Runnable
        if (act != Act.WAIT) return@Runnable
        select(p)
        Buzz.buzz(this, Buzz.Kind.LONG)
        start(Act.MOVE, p)
    }

    private fun start(a: Act, p: Pic) {
        act = a
        x0 = p.x; y0 = p.y; w0 = p.w
        parent?.requestDisallowInterceptTouchEvent(true)
        liftTo(1f)
    }

    private fun liftTo(v: Float) {
        liftRun?.cancel()
        lift.to(v)
        liftRun = Motion.run(this, lift, { invalidate() })
    }

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(det: ScaleGestureDetector): Boolean {
            val p = selected ?: return false
            if (drawing || readOnly) return false
            removeCallbacks(holdToMove)
            start(Act.PINCH, p)
            return true
        }

        override fun onScale(det: ScaleGestureDetector): Boolean {
            val p = selected ?: return false
            val a = aspect(p)
            val cx = p.x + p.w / 2f
            val cy = p.y + p.w * a / 2f
            var nw = (p.w * det.scaleFactor).coerceIn(0.12f, 1f)
            nw = snapWidth(p, nw)
            p.w = nw
            p.x = (cx - nw / 2f).coerceIn(0f, 1f - nw)
            p.y = (cy - nw * a / 2f).coerceAtLeast(0f)
            grow()
            invalidate()
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (readOnly) {
            if (e.actionMasked == MotionEvent.ACTION_UP && hypot(e.x - downX, e.y - downY) < slop) picAt(e.x, e.y)?.let { p -> note.attachment(p.id)?.let { events.open(it) } }
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y }
            return true
        }
        if (!drawing && selected != null) scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(e)
            MotionEvent.ACTION_MOVE -> moved(e)
            MotionEvent.ACTION_UP -> up(e, cancelled = false)
            MotionEvent.ACTION_CANCEL -> up(e, cancelled = true)
        }
        return true
    }

    private fun down(e: MotionEvent) {
        downX = e.x; downY = e.y
        guideX = Float.NaN; guideY = Float.NaN
        if (drawing) {
            parent?.requestDisallowInterceptTouchEvent(true)
            if (e.y > height - 30 * d && abs(e.x - w / 2f) < 60 * d) { act = Act.TALL; tall0 = block.tall; return }
            if (erasing) { act = Act.ERASE; erased = false; erase(e.x, e.y); return }
            act = Act.DRAW
            n = 0
            add(e.x, e.y)
            return
        }
        val s = selected
        if (s != null) {
            corner = cornerAt(s, e.x, e.y)
            if (corner >= 0) { start(Act.SIZE, s); return }
            rectOf(s, r)
            if (r.contains(e.x, e.y)) { start(Act.MOVE, s); return }
        }
        grab = picAt(e.x, e.y)
        act = Act.WAIT
        if (grab != null) postDelayed(holdToMove, Motion.HOLD_MS)
    }

    private fun moved(e: MotionEvent) {
        when (act) {
            Act.WAIT -> if (hypot(e.x - downX, e.y - downY) > slop) { removeCallbacks(holdToMove); act = Act.NONE }
            Act.MOVE -> move(e)
            Act.SIZE -> size(e)
            Act.DRAW -> {
                for (i in 0 until e.historySize) add(e.getHistoricalX(i), e.getHistoricalY(i))
                add(e.x, e.y)
            }
            Act.ERASE -> erase(e.x, e.y)
            Act.TALL -> {
                block.tall = maxOf(tall0 + (e.y - downY) / w, Arrange.bottom(block, note) + 0.02f, 0.3f)
                requestLayout()
            }
            else -> {}
        }
    }

    private fun up(e: MotionEvent, cancelled: Boolean) {
        removeCallbacks(holdToMove)
        val was = act
        act = Act.NONE
        when (was) {
            Act.WAIT -> if (!cancelled) {
                val p = picAt(e.x, e.y)
                when {
                    p == null -> select(null)
                    p === selected -> note.attachment(p.id)?.let { events.open(it) }
                    else -> select(p)
                }
            }
            Act.MOVE, Act.SIZE, Act.PINCH -> {
                guideX = Float.NaN; guideY = Float.NaN
                liftTo(0f)
                requestLayout()
                events.changed()
            }
            Act.DRAW -> finishStroke()
            Act.ERASE -> if (erased) { requestLayout(); events.changed() }
            Act.TALL -> events.changed()
            else -> {}
        }
        invalidate()
    }

    // ---- Moving and sizing, with snapping ----

    private val reach get() = 10 * d / w
    private var snappedTo = Float.NaN

    /** The best of [cands] for any of [edges] (offsets from [v]) within reach: the new [v] and the line to show. */
    private fun snap(v: Float, edges: FloatArray, cands: List<FloatArray>): Pair<Float, Float> {
        var best = reach
        var out = v
        var line = Float.NaN
        for ((i, off) in edges.withIndex()) for (cv in cands[i]) {
            val dd = abs(v + off - cv)
            if (dd < best) { best = dd; out = cv - off; line = cv }
        }
        return out to line
    }

    private fun others(p: Pic) = block.pics.filter { it !== p }

    private fun move(e: MotionEvent) {
        val p = selected ?: return
        val a = aspect(p)
        val h = p.w * a
        var x = x0 + (e.x - downX) / w
        var y = y0 + (e.y - downY) / w
        val o = others(p)
        val g = Arrange.GAP
        val lefts = (listOf(0f) + o.map { it.x } + o.map { it.x + it.w + g }).toFloatArray()
        val mids = (listOf(0.5f) + o.map { it.x + it.w / 2f }).toFloatArray()
        val rights = (listOf(1f) + o.map { it.x + it.w } + o.map { it.x - g }).toFloatArray()
        val (sx, lx) = snap(x, floatArrayOf(0f, p.w / 2f, p.w), listOf(lefts, mids, rights))
        x = sx
        val oh = o.map { it.w * aspect(it) }
        val tops = (listOf(0f) + o.map { it.y } + o.mapIndexed { i, it -> it.y + oh[i] + g }).toFloatArray()
        val ymids = o.mapIndexed { i, it -> it.y + oh[i] / 2f }.toFloatArray()
        val bottoms = (o.mapIndexed { i, it -> it.y + oh[i] } + o.map { it.y - g }).toFloatArray()
        val (sy, ly) = snap(y, floatArrayOf(0f, h / 2f, h), listOf(tops, ymids, bottoms))
        y = sy
        p.x = x.coerceIn(0f, 1f - p.w)
        p.y = y.coerceAtLeast(0f)
        lines(lx, ly)
        grow()
        invalidate()
    }

    /** The usual widths, and the other photos' widths: a size snaps to them. */
    private fun snapWidth(p: Pic, nw: Float): Float {
        val g = Arrange.GAP
        val widths = listOf(1f, (1f - g) / 2f, (1f - 2 * g) / 3f, 2f / 3f) + others(p).map { it.w }
        val near = widths.minByOrNull { abs(it - nw) } ?: return nw
        return if (abs(near - nw) < reach) near else nw
    }

    private fun size(e: MotionEvent) {
        val p = selected ?: return
        val a = aspect(p)
        val fx = e.x / w
        val fy = e.y / w
        // The opposite corner stays put.
        val ax = if (corner % 2 == 0) x0 + w0 else x0
        val ay = if (corner < 2) y0 + w0 * a else y0
        val wx = abs(fx - ax)
        val wy = abs(fy - ay) / a
        var nw = maxOf(wx, wy)
        val leftward = corner % 2 == 0
        val upward = corner < 2
        val most = minOf(if (leftward) ax else 1f - ax, if (upward) ay / a else 10f, 1f)
        nw = nw.coerceIn(0.12f, most)
        // The moving edge lines up with something, or the width with a usual one.
        val o = others(p)
        val edgeCands = listOf(0f, 0.5f, 1f) + o.map { it.x } + o.map { it.x + it.w }
        val edge = if (leftward) ax - nw else ax + nw
        val nearEdge = edgeCands.minByOrNull { abs(it - edge) }
        var line = Float.NaN
        val sw = snapWidth(p, nw)
        if (nearEdge != null && abs(nearEdge - edge) < reach) { nw = abs(nearEdge - ax); line = nearEdge }
        else if (sw != nw) { nw = sw; line = if (leftward) ax - nw else ax + nw }
        nw = nw.coerceIn(0.12f, most)
        p.w = nw
        p.x = if (leftward) ax - nw else ax
        p.y = if (upward) ay - nw * a else ay
        lines(line, Float.NaN)
        grow()
        invalidate()
    }

    private fun lines(x: Float, y: Float) {
        val snapped = if (!x.isNaN()) x else y
        if (!snapped.isNaN() && snapped != snappedTo) Buzz.buzz(this, Buzz.Kind.TICK)
        snappedTo = snapped
        guideX = x
        guideY = y
    }

    // ---- Drawing ----

    private fun add(x: Float, y: Float) {
        if (n >= 2 && hypot(x - pts[n - 2], y - pts[n - 1]) < 1.3f * d) return
        if (n + 2 > pts.size) pts = pts.copyOf(pts.size * 2)
        pts[n++] = x.coerceIn(0f, w)
        pts[n++] = y.coerceAtLeast(0f)
        Ink.smooth(pts, n, live)
        // Near the bottom, the canvas makes more room.
        if (y > height - 48 * d) { block.tall = (y + 140 * d) / w; requestLayout() }
        invalidate()
    }

    /** The drawing new strokes go into while drawing (made with the first stroke). */
    private var target: Drawing? = null

    private fun finishStroke() {
        if (n >= 2) {
            val ww = w
            val t = target?.takeIf { it in block.drawings } ?: Drawing().also { block.drawings.add(it); target = it }
            val norm = FloatArray(n) { i -> if (i % 2 == 0) t.inX(pts[i] / ww) else t.inY(pts[i] / ww) }
            t.strokes.add(Stroke(color, pen.width / t.s, pen.kind, norm))
            events.changed()
        }
        n = 0
        live.reset()
        invalidate()
    }

    private fun erase(x: Float, y: Float) {
        var any = false
        for (k in block.drawings) {
            val it = k.strokes.iterator()
            while (it.hasNext()) if (Ink.hits(it.next(), k.inX(x / w), k.inY(y / w), 12 * d / w / k.s)) { it.remove(); any = true }
        }
        block.drawings.removeAll { it.strokes.isEmpty() && it !== target }
        if (any) { erased = true; Buzz.buzz(this, Buzz.Kind.TICK); invalidate() }
    }

    // ---- What the dock does to the picked photo ----

    /** The picked photo goes in front of the others. */
    fun toFront() {
        val p = selected ?: return
        block.pics.remove(p); block.pics.add(p)
        invalidate(); events.changed()
    }

    /** The picked photo fills the width (or, if it already does, goes back to half). */
    fun fitWidth() {
        val p = selected ?: return
        val from = RectF(p.x, p.y, p.x + p.w, 0f)
        val full = p.w > 0.99f
        val to = if (full) (1f - Arrange.GAP) / 2f else 1f
        val s = Motion.sheet(0f)
        s.to(1f)
        Motion.run(this, s, { k ->
            p.w = from.width() + (to - from.width()) * k
            p.x = (from.left * (1f - k)).coerceIn(0f, 1f - p.w)
            grow(); invalidate()
        }, { requestLayout(); events.changed() })
    }

    /** Forgets the photos it read (the note is going away). */
    fun release() {
        for (mv in movies.values) { mv.stop(); mv.callback = null }
        movies.clear()
        shaders.clear()
        bmps.clear()
    }
}
