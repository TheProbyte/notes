package com.theprobyte.notes

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Drawing with a finger: the pens (a fine pen, a pen, a marker and a highlighter that sits under the
 * ink), and how strokes are drawn, smoothed through the middles of the points the finger passed.
 * Strokes are kept as parts of their canvas's width, so a drawing looks the same at any size.
 */
object Ink {
    class Pen(val name: String, val kind: Int, val width: Float)

    /** Widths as parts of the canvas's width (about 1, 2.5, 6 and 14 dp on a phone). */
    val PENS = listOf(
        Pen("Fine", Stroke.PEN, 0.003f),
        Pen("Pen", Stroke.PEN, 0.0072f),
        Pen("Marker", Stroke.MARKER, 0.017f),
        Pen("Highlighter", Stroke.HIGHLIGHT, 0.04f),
    )

    /** The colours to draw in: the ink of the page, then Bloom's. */
    val COLORS: IntArray get() = intArrayOf(Retro.INK, Retro.MUSTARD, Retro.ORANGE, Retro.BRICK, Retro.TEAL, 0xFF5FA8D3.toInt(), 0xFFC98BB0.toInt())

    private val paths = java.util.WeakHashMap<Stroke, Path>()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }

    /** A stroke's line, at the size of a canvas 1 wide (made once per stroke). */
    fun path(k: Stroke): Path = paths.getOrPut(k) { smooth(k.pts, k.pts.size) }

    /** The points (x, y pairs, the first [n] numbers) as one smooth line. */
    fun smooth(pts: FloatArray, n: Int, into: Path = Path()): Path {
        into.reset()
        if (n < 2) return into
        into.moveTo(pts[0], pts[1])
        if (n == 2) { into.lineTo(pts[0] + 0.0001f, pts[1]); return into }
        var i = 2
        while (i + 1 < n) {
            val px = pts[i - 2]; val py = pts[i - 1]
            val cx = pts[i]; val cy = pts[i + 1]
            into.quadTo(px, py, (px + cx) / 2f, (py + cy) / 2f)
            i += 2
        }
        into.lineTo(pts[n - 2], pts[n - 1])
        return into
    }

    fun paint(k: Stroke): Paint = style(k.color, k.width, k.pen)

    fun style(color: Int, width: Float, pen: Int): Paint {
        p.strokeWidth = width
        p.strokeCap = if (pen == Stroke.HIGHLIGHT) Paint.Cap.SQUARE else Paint.Cap.ROUND
        p.color = if (pen == Stroke.HIGHLIGHT) Retro.withAlpha(color, 0.36f) else if (pen == Stroke.MARKER) Retro.withAlpha(color, 0.92f) else color
        return p
    }

    /** Every drawing on [b], on a canvas [w] wide whose top left is where [c] is now (all but [skip]). */
    fun draw(c: Canvas, b: Block, w: Float, skip: Drawing? = null) {
        for (k in b.drawings) if (k !== skip) draw(c, k, w)
    }

    /** One drawing where it sits, at its size; its highlighter first, under its ink. */
    fun draw(c: Canvas, k: Drawing, w: Float) {
        if (k.strokes.isEmpty()) return
        c.save()
        c.translate(k.x * w, k.y * w)
        c.scale(k.s * w, k.s * w)
        for (pass in 0..1) for (st in k.strokes) {
            if ((st.pen == Stroke.HIGHLIGHT) != (pass == 0)) continue
            c.drawPath(path(st), paint(st))
        }
        c.restore()
    }

    /** Is the point (parts of the width) on [k], within [reach]? For the eraser. */
    fun hits(k: Stroke, x: Float, y: Float, reach: Float): Boolean {
        val r = reach + k.width / 2f
        var i = 0
        while (i + 1 < k.pts.size) {
            val ax = k.pts[i]; val ay = k.pts[i + 1]
            val bx = if (i + 3 < k.pts.size) k.pts[i + 2] else ax
            val by = if (i + 3 < k.pts.size) k.pts[i + 3] else ay
            if (segDist(x, y, ax, ay, bx, by) < r) return true
            i += 2
        }
        return false
    }

    private fun segDist(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax; val dy = by - ay
        val l = dx * dx + dy * dy
        val t = if (l == 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / l).coerceIn(0f, 1f)
        return kotlin.math.hypot(x - (ax + t * dx), y - (ay + t * dy))
    }
}

/**
 * A canvas drawn small and still (a card's top): its photos where they sit, each with rounded
 * corners, then the drawing over them. Photos are read in the background; [ready] redraws.
 */
class CanvasArt(private val ctx: android.content.Context, private val ready: () -> Unit) {
    private val d = ctx.resources.displayMetrics.density
    private val got = HashMap<String, Bitmap>()
    private val img = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.withAlpha(Retro.INK, 0.05f) }
    private val clip = Path()
    private val r = RectF()
    private val src = android.graphics.Rect()

    fun forget() = got.clear()

    /** Draws [b] [w] wide at the top left of [c]; photos across the whole width have square corners (the card rounds them). */
    fun draw(c: Canvas, n: Note, b: Block, w: Float, radius: Float = 10 * d) {
        for (p in b.pics) {
            val a = n.attachment(p.id) ?: continue
            r.set(p.x * w, p.y * w, (p.x + p.w) * w, (p.y + p.w * Arrange.aspect(a)) * w)
            val bmp = got[a.file] ?: Media.thumb(ctx, a, r.width().toInt()) { x -> if (x != null) { got[a.file] = x; ready() } }?.also { got[a.file] = it }
            val full = p.x < 0.005f && p.w > 0.995f
            c.save()
            if (!full) { clip.reset(); clip.addRoundRect(r, radius, radius, Path.Direction.CW); c.clipPath(clip) }
            if (bmp == null) c.drawRect(r, wash)
            else {
                // Fills its place, cut to fit if its shape differs a little.
                val k = maxOf(r.width() / bmp.width, r.height() / bmp.height)
                val sw = r.width() / k; val sh = r.height() / k
                src.set(((bmp.width - sw) / 2f).toInt(), ((bmp.height - sh) / 2f).toInt(), ((bmp.width + sw) / 2f).toInt(), ((bmp.height + sh) / 2f).toInt())
                c.drawBitmap(bmp, src, r, img)
            }
            c.restore()
        }
        Ink.draw(c, b, w)
    }
}

/**
 * One of the drawing tools in the dock: a pen (a stroke of its own width, in the colour you're using),
 * the eraser (neither [pen] nor [colour]), or a colour (a dot). Ringed while it's the one in use.
 */
@android.annotation.SuppressLint("ViewConstructor")
class PenChip(ctx: android.content.Context, private val pen: Ink.Pen?, private val colour: Int?, onTap: () -> Unit) : android.view.View(ctx), Lit {
    private val d = resources.displayMetrics.density
    private val lens = Lens(d)
    override val touch get() = lens.touch
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Path()
    var on = false
        set(v) { if (v != field) { field = v; invalidate() } }
    var ink = Retro.INK
        set(v) { if (v != field) { field = v; invalidate() } }

    init {
        Ui.pressable(this, 0.88f)
        setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onTap() }
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val rad = minOf(cx, cy)
        if (colour != null) {
            dot.color = colour
            c.drawCircle(cx, cy, rad * 0.62f, dot)
            if (on) { ring.color = Retro.INK; c.drawCircle(cx, cy, rad * 0.9f, ring) }
            return
        }
        lens.setBounds((cx - rad).toInt(), (cy - rad).toInt(), (cx + rad).toInt(), (cy + rad).toInt())
        lens.draw(c)
        if (on) { ring.color = Retro.MUSTARD; c.drawCircle(cx, cy, rad - 1.5f * d, ring) }
        if (pen == null) {
            glyph.color = Retro.INK
            glyph.strokeWidth = 1.8f * d
            Glyphs.draw(c, Glyphs.G.ERASER, cx, cy, 20 * d, glyph)
            return
        }
        // A little wave drawn with it.
        line.reset()
        line.moveTo(cx - rad * 0.48f, cy + rad * 0.18f)
        line.cubicTo(cx - rad * 0.2f, cy - rad * 0.45f, cx + rad * 0.15f, cy + rad * 0.45f, cx + rad * 0.48f, cy - rad * 0.18f)
        c.drawPath(line, Ink.style(ink, (pen.width * 330 * d).coerceIn(1.5f * d, 11 * d), pen.kind))
    }
}
