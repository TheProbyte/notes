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
import android.graphics.Region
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
 * A canvas in a note: photos and GIFs, drawings and words, each set wherever you like.
 *
 * Tap one to pick it: a frame with four corners comes round it, and a knob above it. Drag it to move it, drag a corner
 * (or pinch) to size it, drag the knob (or twist two fingers) to turn it; it snaps square as it passes. It snaps to the edges and the middle, to the others' edges and to the usual
 * widths (whole, half, a third), with a thin line showing what it lined up with. Tap it again to open
 * it (a photo), draw on it (a drawing) or change its words. Holding something unpicked picks it up
 * straight away. A plain drag scrolls the page.
 *
 * While [drawing], a finger draws with the [pen] in [color] into one drawing (the one you started
 * on, or a new one); or rubs strokes out, lassoes part of a drawing to lift it out, or puts words
 * down, by [tool]. Holding still at the end of a stroke tidies it into a line, an oval or a box. The
 * canvas grows as you draw near its bottom, and the bar at the bottom pulls it taller or shorter.
 */
@SuppressLint("ViewConstructor")
class CanvasView(ctx: Context, private val note: Note, val block: Block, private val readOnly: Boolean, private val events: Events,
                 /** The note's page (see [PageLayer]): over the words, as tall as what's on it; a touch where nothing is goes through. */
                 private val onPage: Boolean = false,
                 /** On the page, while drawing: how tall it is at least (pixels). */
                 private val floor: () -> Int = { 0 }) : View(ctx) {
    interface Events {
        /** Something moved, was sized or drawn: keep it (and a step for undo). */
        fun changed()
        /** A photo, drawing or words were picked (or nothing is now). */
        fun picked(v: CanvasView, thing: Any?)
        /** A picked photo was tapped again. */
        fun open(a: Attachment)
        /** A picked drawing was tapped again: draw on it. */
        fun editDrawing(v: CanvasView, k: Drawing)
        /** Words to write or change: [k] null for new words at [x], [y] (parts of the width). */
        fun editCaption(v: CanvasView, k: Caption?, x: Float, y: Float)
        /** Part of a drawing was lassoed and lifted out as a drawing of its own (null: nothing was inside). */
        fun lassoed(v: CanvasView, k: Drawing?)
        /**
         * [t] was dragged past this canvas's top or bottom: it's carried, to go anywhere in the note. [pic] is
         * how it looks, the finger [gx], [gy] into it; [pad] is the room around it in [pic].
         */
        fun carry(v: CanvasView, t: Any, pic: Bitmap, gx: Float, gy: Float, pad: Float, rawX: Float, rawY: Float)
        /** The carried thing's finger moved. */
        fun carryTo(rawX: Float, rawY: Float)
        /** The finger lifted ([drop]) or the touch was taken away. */
        fun carryEnd(drop: Boolean)
    }

    enum class Tool { PEN, ERASE, LASSO, WORDS }

    private val d = resources.displayMetrics.density
    private val w get() = width.toFloat().coerceAtLeast(1f)

    /** Drawing with a finger instead of moving things. */
    var drawing = false
        set(v) {
            if (field == v) return
            field = v
            if (v) { select(null); block.tall = if (onPage) Arrange.bottom(block, note) + 0.3f else maxOf(block.tall, Arrange.bottom(block, note) + 0.08f, 0.62f) }
            else { block.tall = Arrange.bottom(block, note); target = null; block.drawings.removeAll { it.strokes.isEmpty() } }
            requestLayout(); invalidate()
            // The drawing area's glass fades in (and out).
            washRun?.cancel()
            washK.to(if (v) 1f else 0f)
            washRun = Motion.run(this, washK, { invalidate() })
            if (!v) systemGestureExclusionRects = emptyList()
        }
    private val washK = Motion.text(0f)
    private var washRun: Motion.Runner? = null
    var pen: Ink.Pen = Ink.PENS[1]
    var color: Int = Retro.INK
    var tool = Tool.PEN
        set(v) { field = v; invalidate() }
    /**
     * The drawing new strokes go into (set to draw on a picked drawing; otherwise found or made by the first stroke).
     * A turned drawing is straightened into its strokes first (it looks the same), so new lines land where they're drawn.
     */
    var target: Drawing? = null
        set(v) { if (v != null) settle(v); field = v; invalidate() }

    /** Puts [k]'s turn into its strokes' points, leaving it unturned but looking just as it did. */
    private fun settle(k: Drawing) {
        if (k.r == 0f || k.strokes.isEmpty()) return
        val b = k.bounds()
        val cx = (b[0] + b[2]) / 2f
        val cy = (b[1] + b[3]) / 2f
        val rad = Math.toRadians(k.r.toDouble())
        val cs = kotlin.math.cos(rad).toFloat()
        val sn = kotlin.math.sin(rad).toFloat()
        for (st in k.strokes) {
            var i = 0
            while (i + 1 < st.pts.size) {
                val dx = k.x + st.pts[i] * k.s - cx
                val dy = k.y + st.pts[i + 1] * k.s - cy
                st.pts[i] = (cx + dx * cs - dy * sn - k.x) / k.s
                st.pts[i + 1] = (cy + dx * sn + dy * cs - k.y) / k.s
                i += 2
            }
        }
        k.r = 0f
    }

    var selected: Any? = null
        private set
    /** Carried away (see [Events.carry]): not drawn here until it lands. */
    private var hidden: Any? = null
    /** Drawing only this, for the picture that's carried. */
    private var only: Any? = null
    private val sel = Motion.pop(0f)
    private var selRun: Motion.Runner? = null
    /** 1 while something is held up (moving or sizing): its shadow deepens. */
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
    private val dash = android.graphics.DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f)
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.2f * d; pathEffect = dash }
    private val reachPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d; pathEffect = dash }
    private val lassoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f * d; pathEffect = dash }
    private val m = Matrix()
    private val r = RectF()
    private val r2 = RectF()
    private val clip = Path()
    private val radius = 12 * d
    private val box = FloatArray(4)

    // The stroke being drawn, in this view's pixels, with when each point came and how thick it is there.
    private var pts = FloatArray(512)
    private var times = LongArray(256)
    private var ws = FloatArray(256)
    private var n = 0
    private val live = Path()
    private var shaped = Shapes.NONE

    init {
        isClickable = !readOnly
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    // ---- Size ----

    /** How tall it shows, as a part of its width: what's on it (drawing: room to draw). */
    private fun shownTall(): Float {
        val b = Arrange.bottom(block, note)
        if (onPage) return if (drawing) maxOf(block.tall, b + 0.02f, floor() / w) else if (b > 0f) b + 0.01f else 0f
        return if (drawing) maxOf(block.tall, b + 0.02f, 0.3f) else maxOf(b + 0.01f, if (block.isBlank) 0.18f else 0.05f)
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val ww = MeasureSpec.getSize(wSpec)
        val t = if (onPage && drawing) maxOf(block.tall, Arrange.bottom(block, note) + 0.02f, floor() / ww.coerceAtLeast(1).toFloat()) else shownTall()
        setMeasuredDimension(ww, (ww * t).toInt())
    }

    // While drawing, a stroke starting near the screen's edge draws instead of going back.
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        systemGestureExclusionRects = if (drawing) listOf(android.graphics.Rect(0, 0, width, height)) else emptyList()
    }

    private fun grow() {
        if (shownTall() * w > height + 1) requestLayout()
    }

    // ---- Things: photos, drawings and words, all moved and sized by their frame ----

    private fun aspectOfPic(p: Pic) = Arrange.aspect(note.attachment(p.id))

    /** Where [t] reaches, as parts of the width. */
    private fun unitFrame(t: Any, out: RectF): RectF {
        when (t) {
            is Pic -> out.set(t.x, t.y, t.x + t.w, t.y + t.w * aspectOfPic(t))
            is Drawing -> { t.bounds(box); out.set(box[0], box[1], box[2], box[3]) }
            is Caption -> out.set(t.x, t.y, t.x + Ink.captionWidth(t), t.bottom)
            else -> out.setEmpty()
        }
        return out
    }

    /** [t]'s frame in this view's pixels. */
    private fun frameOf(t: Any, out: RectF): RectF {
        unitFrame(t, out)
        out.set(out.left * w, out.top * w, out.right * w, out.bottom * w)
        return out
    }

    /** Height over width of [t]'s frame. */
    private fun aspectOf(t: Any): Float {
        unitFrame(t, r2)
        return if (r2.width() <= 0f) 1f else r2.height() / r2.width()
    }

    /** Puts [t] with its frame's top left at [left], [top] and [width] wide (parts of the canvas width), keeping its shape. */
    private fun put(t: Any, left: Float, top: Float, width: Float) {
        when (t) {
            is Pic -> { t.x = left; t.y = top; t.w = width }
            is Drawing -> {
                t.bounds(box)
                val ll = t.inX(box[0]); val lt = t.inY(box[1]); val lr = t.inX(box[2])
                val span = (lr - ll).coerceAtLeast(0.0001f)
                t.s = (width / span).coerceIn(0.02f, 50f)
                t.x = left - ll * t.s
                t.y = top - lt * t.s
            }
            is Caption -> {
                val cw = Ink.captionWidth(t)
                if (cw > 0f) t.size = (t.size * width / cw).coerceIn(0.015f, 0.4f)
                t.x = left; t.y = top
            }
        }
    }

    private fun minWidth(t: Any) = if (t is Pic) 0.05f else 0.03f

    /** How far [t] is turned, in degrees clockwise. */
    private fun turnOf(t: Any): Float = when (t) { is Pic -> t.r; is Drawing -> t.r; is Caption -> t.r; else -> 0f }

    private fun setTurn(t: Any, deg: Float) {
        val v = Turn.norm(deg)
        when (t) { is Pic -> t.r = v; is Drawing -> t.r = v; is Caption -> t.r = v }
    }

    private val turned = FloatArray(2)
    private val fr = RectF()
    /** How far out the turning knob sits above the frame. */
    private val knobOut get() = 26 * d

    /** The point [x], [y] (pixels) as it would be if [t] weren't turned: a touch on a turned thing lands in its own frame. */
    private fun unturn(t: Any, x: Float, y: Float): FloatArray {
        turned[0] = x; turned[1] = y
        val a = turnOf(t)
        if (a == 0f) return turned
        frameOf(t, fr)
        spin(x, y, fr.centerX(), fr.centerY(), -a, turned)
        return turned
    }

    private fun things(): List<Any> = block.pics + block.drawings.filter { it.strokes.isNotEmpty() } + block.captions.filter { it.text.isNotBlank() }


    /** Where [p] shows on screen now, in window coordinates (a photo opening grows out of it). */
    fun picRect(p: Pic): RectF {
        val out = RectF()
        frameOf(p, out)
        val at = IntArray(2)
        getLocationInWindow(at)
        out.offset(at[0].toFloat(), at[1].toFloat())
        return out
    }

    // ---- Drawing it ----

    override fun onDraw(c: Canvas) {
        if (only == null && (drawing || (block.isBlank && !onPage))) {
            // The area you draw in: a well of glass, a little sunk in.
            r.set(0f, 0f, w, height.toFloat())
            wash.color = Retro.withAlpha(Retro.INK, if (drawing) 0.045f * (if (onPage) washK.value.coerceIn(0f, 1f) else 1f) else 0.03f)
            c.drawRoundRect(r, 18 * d, 18 * d, wash)
            if (drawing) {
                // The bar to pull it taller.
                wash.color = Retro.withAlpha(Retro.INK, 0.28f)
                r.set(w / 2f - 20 * d, height - 12 * d, w / 2f + 20 * d, height - 7.5f * d)
                c.drawRoundRect(r, 3 * d, 3 * d, wash)
            }
        }
        val s = selected
        val o = only
        val off = gl.value
        if (o != null || off == 0f) things(c, null) else {
            // Moving with the words under a change: what's below it glides the last of the way.
            things(c, false)
            c.save()
            c.translate(0f, off)
            things(c, true)
            c.restore()
        }
        if (o != null) return
        if (n >= 2 && tool == Tool.PEN) Ink.drawLive(c, pts, if (pen.kind == Stroke.PEN && shaped == Shapes.NONE) ws else null, n, color, pen.width * w, pen.kind, live)
        if (n >= 2 && tool == Tool.LASSO) {
            lassoPaint.color = Retro.withAlpha(Retro.MUSTARD, 0.9f)
            c.drawPath(live, lassoPaint)
        }
        // While drawing, the drawing you're adding to shows its reach, faintly.
        val t = target
        if (drawing && t != null && t.strokes.isNotEmpty()) {
            frameOf(t, r)
            r.inset(-8 * d, -8 * d)
            reachPaint.color = Retro.withAlpha(Retro.INK, 0.18f)
            c.drawRoundRect(r, 10 * d, 10 * d, reachPaint)
        }
        if (s != null && !drawing) drawFrame(c, s)
        drawGuides(c)
    }

    /** The photos, drawings and words; with [below] only those under where the words changed (or only those above). */
    private fun things(c: Canvas, below: Boolean?) {
        val s = selected
        val o = only
        fun keep(t: Any) = t !== hidden && (o == null || t === o) && (below == null || (unitFrame(t, rg).top >= glideAt) == below)
        for (p in block.pics) if (keep(p)) drawPic(c, p)
        for (k in block.drawings) if (keep(k)) { if (k === s) lifted(c, k) else Ink.draw(c, k, w) }
        if (o == null && below == null) Ink.drawCaptions(c, block, w, hidden as? Caption)
        else for (k in block.captions) if (keep(k)) { one.captions.clear(); one.captions.add(k); Ink.drawCaptions(c, one, w) }
    }

    // ---- Moving with the words ----

    private val one = Block.canvas()
    private val rg = RectF()
    private val gl = Motion.settle(0f)
    private var glRun: Motion.Runner? = null
    private var glideAt = Float.MAX_VALUE

    /**
     * Lines were added at [from] (a part of the width): what starts there or lower moves [by]; what's at
     * [glideFrom] or lower glides there, as the parts of the note under a change do.
     */
    fun shift(from: Float, by: Float, glideFrom: Float) {
        if (by == 0f) return
        block.shiftBelow(from, by)
        if (glideFrom < 1e6f) {
            glideAt = maxOf(from, glideFrom) + by
            glRun?.cancel()
            gl.snap(gl.value - by * w)
            gl.to(0f)
            glRun = Motion.run(this, gl, { invalidate() })
        }
        requestLayout()
        invalidate()
    }

    /** A picked drawing floats a little: a soft dark copy under its strokes. */
    private fun lifted(c: Canvas, k: Drawing) {
        val lk = lift.value.coerceIn(0f, 1f)
        if (lk > 0.01f) {
            c.save()
            c.translate(0f, (2 + 4 * lk) * d)
            val was = Ink.shadowOn(Retro.withAlpha(android.graphics.Color.BLACK, 0.35f * lk))
            Ink.draw(c, k, w)
            Ink.shadowOn(was)
            c.restore()
        }
        Ink.draw(c, k, w)
    }

    private fun drawPic(c: Canvas, p: Pic) {
        val a = note.attachment(p.id) ?: return
        frameOf(p, r)
        c.save()
        if (p.r != 0f) c.rotate(p.r, r.centerX(), r.centerY())
        try { drawPicIn(c, p, a) } finally { c.restore() }
    }

    /** The photo in its frame ([r]), the canvas already turned for it. */
    private fun drawPicIn(c: Canvas, p: Pic, a: Attachment) {
        if (p === selected) {
            val k = lift.value.coerceIn(0f, 1f)
            shadow.color = Retro.withAlpha(android.graphics.Color.BLACK, 0.22f + 0.2f * k)
            shadow.setShadowLayer((10 + 14 * k) * d, 0f, (4 + 8 * k) * d, Retro.withAlpha(android.graphics.Color.BLACK, 0.5f))
            c.drawRoundRect(r, radius, radius, shadow)
        }
        if (only == null && Media.animated(a)) {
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

    private fun drawFrame(c: Canvas, t: Any) {
        val k = sel.value.coerceIn(0f, 1.2f)
        if (k <= 0.01f) return
        grabFrame(t, r)
        c.save()
        val turn = turnOf(t)
        if (turn != 0f) c.rotate(turn, r.centerX(), r.centerY())
        frame.color = Retro.withAlpha(Retro.MUSTARD, 0.9f * k.coerceAtMost(1f))
        val rr = if (t is Pic) radius + 3 * d else 10 * d
        c.drawRoundRect(r, rr, rr, frame)
        // The knob to turn it, on a short stalk above the top edge's middle.
        val kx = r.centerX()
        val ky = r.top - knobOut
        c.drawLine(kx, r.top, kx, ky + 6 * d * k, frame)
        knob.color = Retro.withAlpha(Retro.BG, 0.9f)
        c.drawCircle(kx, ky, 11 * d * k, knob)
        knob.color = Retro.MUSTARD
        c.drawCircle(kx, ky, 7.5f * d * k, knob)
        knob.color = Retro.withAlpha(Retro.BG, 0.9f)
        c.drawCircle(kx, ky, 2.6f * d * k, knob)
        // The four corners you drag.
        for (i in 0..3) {
            val x = if (i % 2 == 0) r.left else r.right
            val y = if (i < 2) r.top else r.bottom
            knob.color = Retro.withAlpha(Retro.BG, 0.9f)
            c.drawCircle(x, y, 11 * d * k, knob)
            knob.color = Retro.MUSTARD
            c.drawCircle(x, y, 7.5f * d * k, knob)
        }
        c.restore()
    }

    // Lines showing what something lined up with (in parts of the width), or NaN.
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

    fun select(t: Any?) {
        if (t === selected) return
        selected = t
        selRun?.cancel()
        if (t != null) { sel.snap(0f); sel.to(1f); Buzz.buzz(this, Buzz.Kind.TICK) } else sel.snap(0f)
        selRun = Motion.run(this, sel, { invalidate() })
        events.picked(this, t)
        invalidate()
    }

    /** What's under the finger: words first, then the lines of a drawing, then a photo, then anywhere in a drawing's reach. */
    private fun thingAt(x: Float, y: Float): Any? {
        for (k in block.captions.asReversed()) if (k.text.isNotBlank()) { val q = unturn(k, x, y); val qx = q[0]; val qy = q[1]
            if (frameOf(k, r).apply { inset(-8 * d, -8 * d) }.contains(qx, qy)) return k }
        for (k in block.drawings.asReversed()) { val q = unturn(k, x, y); val qx = q[0]; val qy = q[1]
            if (k.strokes.any { Ink.hits(it, k.inX(qx / w), k.inY(qy / w), 16 * d / w / k.s) }) return k }
        for (p in block.pics.asReversed()) { val q = unturn(p, x, y); val qx = q[0]; val qy = q[1]
            if (frameOf(p, r).contains(qx, qy)) return p }
        for (k in block.drawings.asReversed()) if (k.strokes.isNotEmpty()) { val q = unturn(k, x, y); val qx = q[0]; val qy = q[1]
            if (frameOf(k, r).apply { inset(-6 * d, -6 * d) }.contains(qx, qy)) return k }
        return null
    }

    /** Is the finger (already unturned) on [t]'s turning knob? */
    private fun onKnob(t: Any, x: Float, y: Float): Boolean {
        grabFrame(t, r)
        return hypot(x - r.centerX(), y - (r.top - knobOut)) < 26 * d
    }

    /** The frame [t] is moved by and drawn with, in pixels: a photo's hugs it; a drawing's and words' leave a little room. */
    private fun grabFrame(t: Any, out: RectF): RectF {
        frameOf(t, out)
        val o = if (t is Pic) 3 * d else 9 * d
        out.inset(-o, -o)
        return out
    }

    /** Which corner of [t] is under the finger (0 top left, 1 top right, 2 bottom left, 3 bottom right), or -1. */
    private fun cornerAt(t: Any, x: Float, y: Float): Int {
        grabFrame(t, r)
        // Generous: a corner is caught from well outside it, and inside as far as leaves room to move a small thing by.
        val reach = if (r.contains(x, y)) minOf(40 * d, maxOf(16 * d, minOf(r.width(), r.height()) * 0.4f)) else 40 * d
        for (i in 0..3) {
            val cx = if (i % 2 == 0) r.left else r.right
            val cy = if (i < 2) r.top else r.bottom
            if (hypot(x - cx, y - cy) < reach) return i
        }
        return -1
    }

    // ---- Touch ----

    private enum class Act { NONE, WAIT, MOVE, SIZE, PINCH, TURN, DRAW, ERASE, LASSO, TALL, CARRY }
    private var act = Act.NONE
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var grab: Any? = null
    private var corner = -1
    private var x0 = 0f
    private var y0 = 0f
    private var w0 = 0f
    private var a0 = 1f
    private var tall0 = 0f
    private var erased = false
    // Turning: how it was turned when the gesture began, and the finger's (or two fingers') angle then.
    private var turn0 = 0f
    private var angle0 = Float.NaN
    private var snappedTurn = Float.NaN
    private val holdToMove = Runnable {
        val p = grab ?: return@Runnable
        if (act != Act.WAIT) return@Runnable
        select(p)
        Buzz.buzz(this, Buzz.Kind.LONG)
        start(Act.MOVE, p)
    }

    private fun start(a: Act, t: Any) {
        act = a
        unitFrame(t, r2)
        x0 = r2.left; y0 = r2.top; w0 = r2.width(); a0 = aspectOf(t)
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
            val t = selected ?: return false
            if (drawing || readOnly) return false
            removeCallbacks(holdToMove)
            start(Act.PINCH, t)
            return true
        }

        override fun onScale(det: ScaleGestureDetector): Boolean {
            val t = selected ?: return false
            unitFrame(t, r2)
            val a = aspectOf(t)
            val cx = r2.centerX()
            val cy = r2.centerY()
            var nw = (r2.width() * det.scaleFactor).coerceIn(minWidth(t), 1f)
            nw = snapWidth(t, nw)
            put(t, (cx - nw / 2f).coerceIn(0f, (1f - nw).coerceAtLeast(0f)), (cy - nw * a / 2f).coerceAtLeast(0f), nw)
            grow()
            invalidate()
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (onPage && readOnly && e.actionMasked == MotionEvent.ACTION_DOWN && !claims(e.x, e.y)) return false
        if (readOnly) {
            if (e.actionMasked == MotionEvent.ACTION_UP && hypot(e.x - downX, e.y - downY) < slop) (thingAt(e.x, e.y) as? Pic)?.let { p -> note.attachment(p.id)?.let { events.open(it) } }
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y }
            return true
        }
        if (onPage && e.actionMasked == MotionEvent.ACTION_DOWN && !drawing && !claims(e.x, e.y)) return false
        // Drawing on the page: a second finger scrolls the note instead (the stroke so far goes).
        if (onPage && drawing && e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && act != Act.TALL) {
            removeCallbacks(tidy)
            n = 0; live.reset(); shaped = Shapes.NONE
            act = Act.NONE
            parent?.requestDisallowInterceptTouchEvent(false)
            invalidate()
            return true
        }
        if (onPage && drawing && act == Act.NONE && e.actionMasked != MotionEvent.ACTION_DOWN) return true
        if (!drawing && selected != null) scaler.onTouchEvent(e)
        when (e.actionMasked) {
            // A finger more or fewer: the twist starts again from here.
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> angle0 = Float.NaN
            MotionEvent.ACTION_DOWN -> down(e)
            MotionEvent.ACTION_MOVE -> moved(e)
            MotionEvent.ACTION_UP -> up(e, cancelled = false)
            MotionEvent.ACTION_CANCEL -> up(e, cancelled = true)
        }
        return true
    }

    /** On the page: a finger here is for the canvas (on a thing, or the picked one's frame, corners or knob), not the words under it. */
    private fun claims(x: Float, y: Float): Boolean {
        val s = selected
        if (s != null && !readOnly) {
            val q = unturn(s, x, y)
            if (onKnob(s, q[0], q[1]) || cornerAt(s, q[0], q[1]) >= 0 || grabFrame(s, r).contains(q[0], q[1])) return true
        }
        val t = thingAt(x, y) ?: return false
        return !readOnly || t is Pic
    }

    private fun down(e: MotionEvent) {
        downX = e.x; downY = e.y
        guideX = Float.NaN; guideY = Float.NaN
        if (drawing) {
            parent?.requestDisallowInterceptTouchEvent(true)
            if (e.y > height - 30 * d && abs(e.x - w / 2f) < 60 * d) { act = Act.TALL; tall0 = block.tall; return }
            when (tool) {
                Tool.ERASE -> { act = Act.ERASE; erased = false; erase(e.x, e.y) }
                Tool.WORDS -> act = Act.WAIT
                Tool.LASSO -> { act = Act.LASSO; n = 0; add(e.x, e.y, e.eventTime) }
                Tool.PEN -> {
                    act = Act.DRAW
                    n = 0
                    shaped = Shapes.NONE
                    // A stroke that starts on a drawing joins it; one that starts in the clear begins a new one.
                    if (target == null || target !in block.drawings) {
                        target = block.drawings.lastOrNull { k -> k.strokes.isNotEmpty() && frameOf(k, r).apply { inset(-24 * d, -24 * d) }.contains(e.x, e.y) }
                    }
                    add(e.x, e.y, e.eventTime)
                    holdAt(e.x, e.y)
                }
            }
            return
        }
        angle0 = Float.NaN
        snappedTurn = Float.NaN
        val s = selected
        if (s != null) {
            val q = unturn(s, e.x, e.y)
            val qx = q[0]
            val qy = q[1]
            if (onKnob(s, qx, qy)) {
                start(Act.TURN, s)
                frameOf(s, fr)
                turn0 = turnOf(s)
                angle0 = angleOf(e.x - fr.centerX(), e.y - fr.centerY())
                return
            }
            corner = cornerAt(s, qx, qy)
            if (corner >= 0) { start(Act.SIZE, s); return }
            grabFrame(s, r)
            if (r.contains(qx, qy)) { start(Act.MOVE, s); return }
        }
        grab = thingAt(e.x, e.y)
        act = Act.WAIT
        if (grab != null) postDelayed(holdToMove, Motion.HOLD_MS)
    }

    private fun moved(e: MotionEvent) {
        when (act) {
            Act.WAIT -> if (hypot(e.x - downX, e.y - downY) > slop) { removeCallbacks(holdToMove); act = Act.NONE }
            Act.MOVE -> move(e)
            Act.CARRY -> events.carryTo(e.rawX, e.rawY)
            Act.SIZE -> size(e)
            Act.TURN -> selected?.let { t ->
                frameOf(t, fr)
                turnTo(t, turn0 + angleOf(e.x - fr.centerX(), e.y - fr.centerY()) - angle0)
            }
            // Two fingers twisting while they pinch: it turns with them.
            Act.PINCH -> if (e.pointerCount >= 2) selected?.let { t ->
                val a = angleOf(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0))
                if (angle0.isNaN()) { angle0 = a; turn0 = turnOf(t) } else turnTo(t, turn0 + a - angle0)
            }
            Act.DRAW -> {
                if (shaped == Shapes.LINE) {
                    // A line that was tidied keeps following the finger at its far end.
                    pts[2] = e.x.coerceIn(0f, w); pts[3] = e.y.coerceAtLeast(0f)
                    live.reset(); live.moveTo(pts[0], pts[1]); live.lineTo(pts[2], pts[3])
                    invalidate()
                } else if (shaped == Shapes.NONE) {
                    for (i in 0 until e.historySize) add(e.getHistoricalX(i), e.getHistoricalY(i), e.getHistoricalEventTime(i))
                    add(e.x, e.y, e.eventTime)
                    holdAt(e.x, e.y)
                }
            }
            Act.LASSO -> { for (i in 0 until e.historySize) add(e.getHistoricalX(i), e.getHistoricalY(i), e.getHistoricalEventTime(i)); add(e.x, e.y, e.eventTime) }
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
        removeCallbacks(tidy)
        val was = act
        act = Act.NONE
        when (was) {
            Act.CARRY -> events.carryEnd(!cancelled)
            Act.WAIT -> if (!cancelled) {
                if (drawing && tool == Tool.WORDS) {
                    val hit = block.captions.lastOrNull { it.text.isNotBlank() && frameOf(it, r).apply { inset(-8 * d, -8 * d) }.contains(e.x, e.y) }
                    events.editCaption(this, hit, e.x / w, e.y / w)
                } else {
                    val t = thingAt(e.x, e.y)
                    when {
                        t == null -> select(null)
                        t === selected -> when (t) {
                            is Pic -> note.attachment(t.id)?.let { events.open(it) }
                            is Drawing -> events.editDrawing(this, t)
                            is Caption -> events.editCaption(this, t, t.x, t.y)
                        }
                        else -> select(t)
                    }
                }
            }
            Act.MOVE, Act.SIZE, Act.PINCH, Act.TURN -> {
                guideX = Float.NaN; guideY = Float.NaN
                liftTo(0f)
                requestLayout()
                events.changed()
            }
            Act.DRAW -> if (cancelled) { n = 0; live.reset() } else finishStroke()
            Act.LASSO -> if (!cancelled) finishLasso() else { n = 0; live.reset() }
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

    /** The frames of everything else on the canvas (parts of the width). */
    private fun others(t: Any): List<RectF> = things().filter { it !== t }.map { unitFrame(it, RectF()) }

    private fun move(e: MotionEvent) {
        val t = selected ?: return
        val h = w0 * a0
        var x = x0 + (e.x - downX) / w
        var y = y0 + (e.y - downY) / w
        val o = others(t)
        val g = Arrange.GAP
        val lefts = (listOf(0f) + o.map { it.left } + o.map { it.right + g }).toFloatArray()
        val mids = (listOf(0.5f) + o.map { it.centerX() }).toFloatArray()
        val rights = (listOf(1f) + o.map { it.right } + o.map { it.left - g }).toFloatArray()
        val (sx, lx) = snap(x, floatArrayOf(0f, w0 / 2f, w0), listOf(lefts, mids, rights))
        x = sx
        val tops = (listOf(0f) + o.map { it.top } + o.map { it.bottom + g }).toFloatArray()
        val ymids = o.map { it.centerY() }.toFloatArray()
        val bottoms = (o.map { it.bottom } + o.map { it.top - g }).toFloatArray()
        val (sy, ly) = snap(y, floatArrayOf(0f, h / 2f, h), listOf(tops, ymids, bottoms))
        y = sy
        // Dragged well past the top or the bottom: it's lifted out, to be put anywhere in the note.
        if (!drawing && !onPage && (e.y < -36 * d || e.y > height + 36 * d)) { carryOut(t, e); return }
        // On the page it goes anywhere, the page growing under it.
        put(t, x.coerceIn(0f, (1f - w0).coerceAtLeast(0f)), if (onPage) y.coerceAtLeast(0f) else y.coerceIn(0f, (height / w - h).coerceAtLeast(0f)), w0)
        if (onPage) grow()
        lines(lx, ly)
        invalidate()
    }

    // ---- Carried out, to anywhere in the note ----

    private fun carryOut(t: Any, e: MotionEvent) {
        put(t, x0, y0, w0)
        guideX = Float.NaN; guideY = Float.NaN
        act = Act.CARRY
        lift.snap(0f)
        select(null)
        frameOf(t, r)
        // Room round it for a turned thing's corners too (half the diagonal past the frame's shorter side).
        val turnRoom = if (turnOf(t) == 0f) 0f else (hypot(r.width(), r.height()) - minOf(r.width(), r.height())) / 2f
        val pad = 10 * d + turnRoom
        val pic = picture(t, pad)
        frameOf(t, r)
        hidden = t
        invalidate()
        Buzz.buzz(this, Buzz.Kind.SOFT)
        events.carry(this, t, pic, e.x - (r.left - pad), e.y - (r.top - pad), pad, e.rawX, e.rawY)
    }

    /** How [t] looks on its own, with [pad] of room around it. */
    private fun picture(t: Any, pad: Float): Bitmap {
        val f = frameOf(t, RectF())
        val bw = (f.width() + 2 * pad).toInt().coerceIn(1, 3000)
        val bh = (f.height() + 2 * pad).toInt().coerceIn(1, 3000)
        val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.translate(pad - f.left, pad - f.top)
        only = t
        try { onDraw(c) } finally { only = null }
        return out
    }

    /** The carried thing has landed somewhere (or come back): it shows here again if it's still here. */
    fun landed() { hidden = null; requestLayout(); invalidate() }

    /** The usual widths, and the others' widths: a size snaps to them. */
    private fun snapWidth(t: Any, nw: Float): Float {
        val g = Arrange.GAP
        val widths = listOf(1f, (1f - g) / 2f, (1f - 2 * g) / 3f, 2f / 3f) + others(t).map { it.width() }
        val near = widths.minByOrNull { abs(it - nw) } ?: return nw
        return if (abs(near - nw) < reach) near else nw
    }

    private fun size(e: MotionEvent) {
        val t = selected ?: return
        if (turnOf(t) != 0f) { sizeTurned(t, e); return }
        val a = a0
        val fx = e.x / w
        val fy = e.y / w
        // The opposite corner stays put.
        val ax = if (corner % 2 == 0) x0 + w0 else x0
        val ay = if (corner < 2) y0 + w0 * a else y0
        val wx = abs(fx - ax)
        val wy = if (a > 0.001f) abs(fy - ay) / a else 0f
        var nw = maxOf(wx, wy)
        val leftward = corner % 2 == 0
        val upward = corner < 2
        val least = minWidth(t)
        val most = minOf(if (leftward) ax else 1f - ax, if (upward && a > 0.001f) ay / a else 10f, 1f).coerceAtLeast(least)
        nw = nw.coerceIn(least, most)
        // The moving edge lines up with something, or the width with a usual one.
        val o = others(t)
        val edgeCands = listOf(0f, 0.5f, 1f) + o.map { it.left } + o.map { it.right }
        val edge = if (leftward) ax - nw else ax + nw
        val nearEdge = edgeCands.minByOrNull { abs(it - edge) }
        var line = Float.NaN
        val sw = snapWidth(t, nw)
        if (nearEdge != null && abs(nearEdge - edge) < reach) { nw = abs(nearEdge - ax); line = nearEdge }
        else if (sw != nw) { nw = sw; line = if (leftward) ax - nw else ax + nw }
        nw = nw.coerceIn(least, most)
        put(t, if (leftward) ax - nw else ax, if (upward) ay - nw * a else ay, nw)
        lines(line, Float.NaN)
        grow()
        invalidate()
    }

    /**
     * Sizing something turned: the finger is read in its own unturned space (about its middle when the
     * gesture began), sized there with the opposite corner still, then moved so that corner stays put on the screen.
     */
    private fun sizeTurned(t: Any, e: MotionEvent) {
        val a = a0
        val deg = turnOf(t)
        val c0x = x0 + w0 / 2f
        val c0y = y0 + w0 * a / 2f
        spin(e.x / w, e.y / w, c0x, c0y, -deg, turned)
        val fx = turned[0]
        val fy = turned[1]
        val ax = if (corner % 2 == 0) x0 + w0 else x0
        val ay = if (corner < 2) y0 + w0 * a else y0
        val leftward = corner % 2 == 0
        val upward = corner < 2
        var nw = maxOf(abs(fx - ax), if (a > 0.001f) abs(fy - ay) / a else 0f).coerceIn(minWidth(t), 1f)
        nw = snapWidth(t, nw).coerceIn(minWidth(t), 1f)
        val left = if (leftward) ax - nw else ax
        val top = if (upward) ay - nw * a else ay
        // Its middle moved from c0 to c1: shift by (turn - 1)(c1 - c0) so the still corner doesn't wander.
        val dx = left + nw / 2f - c0x
        val dy = top + nw * a / 2f - c0y
        spin(dx, dy, 0f, 0f, deg, turned)
        put(t, left + turned[0] - dx, top + turned[1] - dy, nw)
        lines(Float.NaN, Float.NaN)
        grow()
        invalidate()
    }

    /** Turns [t] to [deg], snapping square (0, 90, 180, 270) within a few degrees, with a tick as it lands there. */
    private fun turnTo(t: Any, deg: Float) {
        val v = Turn.norm(deg)
        val square = listOf(0f, 90f, 180f, 270f, 360f).firstOrNull { abs(v - it) < 6f }
        val to = square ?: v
        val snapped = square?.let { if (it == 360f) 0f else it } ?: Float.NaN
        if (!snapped.isNaN() && snapped != snappedTurn) Buzz.buzz(this, Buzz.Kind.TICK)
        snappedTurn = snapped
        setTurn(t, to)
        grow()
        invalidate()
    }

    private fun angleOf(dx: Float, dy: Float): Float = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())).toFloat()

    /** [x], [y] turned [deg] degrees clockwise about [cx], [cy], into [out]. */
    private fun spin(x: Float, y: Float, cx: Float, cy: Float, deg: Float, out: FloatArray) {
        val rad = Math.toRadians(deg.toDouble())
        val cs = kotlin.math.cos(rad).toFloat()
        val sn = kotlin.math.sin(rad).toFloat()
        val dx = x - cx
        val dy = y - cy
        out[0] = cx + dx * cs - dy * sn
        out[1] = cy + dx * sn + dy * cs
    }

    private fun lines(x: Float, y: Float) {
        val snapped = if (!x.isNaN()) x else y
        // A light tick each time it lines up with something new.
        if (!snapped.isNaN() && snapped != snappedTo) Buzz.buzz(this, Buzz.Kind.TICK)
        snappedTo = snapped
        guideX = x
        guideY = y
    }

    // ---- Drawing ----

    private fun add(x: Float, y: Float, t: Long) {
        if (n >= 2 && hypot(x - pts[n - 2], y - pts[n - 1]) < 1.3f * d) return
        if (n + 2 > pts.size) pts = pts.copyOf(pts.size * 2)
        if (n / 2 + 1 > times.size) { times = times.copyOf(times.size * 2); ws = ws.copyOf(ws.size * 2) }
        val i = n / 2
        pts[n++] = x.coerceIn(0f, w)
        pts[n++] = y.coerceAtLeast(0f)
        times[i] = t
        // Thinner where the finger goes fast, fuller where it lingers (pens only).
        if (i == 0) ws[0] = 0.7f
        else {
            val dt = (t - times[i - 1]).coerceAtLeast(1L).toFloat()
            val speed = hypot(pts[n - 2] - pts[n - 4], pts[n - 1] - pts[n - 3]) / d / dt
            val want = (1.18f - 0.32f * speed).coerceIn(0.5f, 1.18f)
            ws[i] = ws[i - 1] + (want - ws[i - 1]) * 0.3f
        }
        Ink.smooth(pts, n, live)
        // Near the bottom, the canvas makes more room.
        if (y > height - 48 * d) { block.tall = (y + 140 * d) / w; requestLayout() }
        invalidate()
    }

    // Holding still at the end of a stroke tidies it.
    private var holdX = 0f
    private var holdY = 0f
    private val tidy = Runnable {
        if (act != Act.DRAW || shaped != Shapes.NONE) return@Runnable
        val got = Shapes.tidy(pts, n) ?: return@Runnable
        shaped = got.first
        val s = got.second
        if (s.size > pts.size) pts = pts.copyOf(s.size)
        s.copyInto(pts)
        n = s.size
        if (shaped == Shapes.LINE) { live.reset(); live.moveTo(pts[0], pts[1]); live.lineTo(pts[2], pts[3]) }
        else Ink.smooth(pts, n, live)
        Buzz.buzz(this, Buzz.Kind.SOFT)
        invalidate()
    }

    private fun holdAt(x: Float, y: Float) {
        if (n > 2 && hypot(x - holdX, y - holdY) < 3 * d) return
        holdX = x; holdY = y
        removeCallbacks(tidy)
        postDelayed(tidy, 420L)
    }

    private fun finishStroke() {
        if (n >= 2) {
            val ww = w
            val t = target?.takeIf { it in block.drawings } ?: Drawing().also { block.drawings.add(it); target = it }
            val norm = FloatArray(n) { i -> if (i % 2 == 0) t.inX(pts[i] / ww) else t.inY(pts[i] / ww) }
            val widths = if (pen.kind == Stroke.PEN && shaped == Shapes.NONE && n >= 6) Shapes.widths(pts, times, n, d) else null
            t.strokes.add(Stroke(color, pen.width / t.s, pen.kind, norm, widths))
            events.changed()
        }
        n = 0
        shaped = Shapes.NONE
        live.reset()
        invalidate()
    }

    private fun erase(x: Float, y: Float) {
        var any = false
        for (k in block.drawings) {
            val q = unturn(k, x, y)
            val qx = q[0]
            val qy = q[1]
            val it = k.strokes.iterator()
            while (it.hasNext()) if (Ink.hits(it.next(), k.inX(qx / w), k.inY(qy / w), 12 * d / w / k.s)) { it.remove(); any = true }
        }
        block.drawings.removeAll { it.strokes.isEmpty() && it !== target }
        if (any) { erased = true; Buzz.buzz(this, Buzz.Kind.TICK); invalidate() }
    }

    /** The loop drawn round part of a drawing: the strokes mostly inside it become a drawing of their own. */
    private fun finishLasso() {
        if (n < 6) { n = 0; live.reset(); events.lassoed(this, null); return }
        val loop = Path()
        loop.moveTo(pts[0], pts[1])
        var i = 2
        while (i + 1 < n) { loop.lineTo(pts[i], pts[i + 1]); i += 2 }
        loop.close()
        val bounds = RectF()
        loop.computeBounds(bounds, true)
        val region = Region()
        region.setPath(loop, Region((bounds.left - 1).toInt(), (bounds.top - 1).toInt(), (bounds.right + 1).toInt(), (bounds.bottom + 1).toInt()))
        val caught = ArrayList<Stroke>()
        for (k in block.drawings) {
            // A turned drawing's lines are lassoed where they show.
            settle(k)
            val it = k.strokes.iterator()
            while (it.hasNext()) {
                val st = it.next()
                var inside = 0
                var j = 0
                while (j + 1 < st.pts.size) {
                    val px = (k.x + st.pts[j] * k.s) * w
                    val py = (k.y + st.pts[j + 1] * k.s) * w
                    if (region.contains(px.toInt(), py.toInt())) inside++
                    j += 2
                }
                if (inside * 10 >= st.pts.size / 2 * 6) {
                    it.remove()
                    // Into the canvas's own space, so the new drawing starts where it was, at its size.
                    val p = FloatArray(st.pts.size) { q -> if (q % 2 == 0) k.x + st.pts[q] * k.s else k.y + st.pts[q] * k.s }
                    caught.add(Stroke(st.color, st.width * k.s, st.pen, p, st.ws))
                }
            }
        }
        n = 0
        live.reset()
        if (caught.isEmpty()) { events.lassoed(this, null); return }
        block.drawings.removeAll { it.strokes.isEmpty() }
        val out = Drawing(strokes = caught)
        block.drawings.add(out)
        target = null
        events.changed()
        events.lassoed(this, out)
    }

    // ---- What the dock does to the picked thing ----

    /** The picked thing goes in front of the others of its kind. */
    /** Does the picked thing lie over (or under) anything else on the canvas? Only then can it be brought to the front. */
    fun overlapsAnother(): Boolean {
        val t = selected ?: return false
        val me = unitFrame(t, RectF())
        val other = RectF()
        for (o in block.pics + block.drawings + block.captions) {
            if (o === t) continue
            unitFrame(o, other)
            if (RectF.intersects(me, other)) return true
        }
        return false
    }

    fun toFront() {
        when (val t = selected) {
            is Pic -> { block.pics.remove(t); block.pics.add(t) }
            is Drawing -> { block.drawings.remove(t); block.drawings.add(t) }
            is Caption -> { block.captions.remove(t); block.captions.add(t) }
            else -> return
        }
        invalidate(); events.changed()
    }

    /** The picked thing fills the width (or, if it already does, goes back to half). */
    fun fitWidth() {
        val t = selected ?: return
        val from = unitFrame(t, RectF())
        val full = from.width() > 0.99f
        val to = if (full) (1f - Arrange.GAP) / 2f else 1f
        val s = Motion.sheet(0f)
        s.to(1f)
        Motion.run(this, s, { k ->
            val nw = from.width() + (to - from.width()) * k
            put(t, (from.left * (1f - k)).coerceIn(0f, (1f - nw).coerceAtLeast(0f)), from.top, nw)
            grow(); invalidate()
        }, { requestLayout(); events.changed() })
    }

    /** Where [t] shows on screen (window coordinates), for a photo to open out of. */
    /** Whether a finger at [rawX], [rawY] would land on something on this canvas (a tap there picks it). */
    fun thingUnder(rawX: Float, rawY: Float): Boolean {
        val at = IntArray(2)
        getLocationInWindow(at)
        return !drawing && claims(rawX - at[0], rawY - at[1])
    }

    fun rectOnScreen(t: Any): RectF {
        val at = IntArray(2)
        getLocationInWindow(at)
        val out = frameOf(t, RectF())
        out.offset(at[0].toFloat(), at[1].toFloat())
        return out
    }

    companion object {
        /** [t]'s frame put with its top left at [left], [top] (parts of the width), its size kept. */
        fun moveTo(t: Any, left: Float, top: Float) {
            when (t) {
                is Pic -> { t.x = left; t.y = top }
                is Drawing -> { val b = FloatArray(4); t.bounds(b); t.x += left - b[0]; t.y += top - b[1] }
                is Caption -> { t.x = left; t.y = top }
            }
        }

        /** [t]'s width (a part of the canvas's). */
        fun widthOf(note: Note, t: Any): Float = when (t) {
            is Pic -> t.w
            is Drawing -> { val b = FloatArray(4); t.bounds(b); b[2] - b[0] }
            is Caption -> Ink.captionWidth(t)
            else -> 0f
        }

        fun take(b: Block, t: Any) { b.pics.remove(t); b.drawings.remove(t); b.captions.remove(t) }

        fun give(b: Block, t: Any) {
            when (t) {
                is Pic -> b.pics.add(t)
                is Drawing -> b.drawings.add(t)
                is Caption -> b.captions.add(t)
            }
        }
    }

    /** Forgets the photos it read (the note is going away). */
    fun release() {
        for (mv in movies.values) { mv.stop(); mv.callback = null }
        movies.clear()
        shaders.clear()
        bmps.clear()
    }
}
