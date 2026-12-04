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

    /** The colours offered while drawing: the page's ink, then your wallpaper's (if you picked one in Settings), then Bloom's, 7 in all. */
    fun colors(ctx: android.content.Context): IntArray {
        val out = ArrayList<Int>()
        out.add(Retro.INK)
        WallPalette.read(ctx)?.let { wall -> for (c in wall) if (out.size < 5 && out.none { near(it, c) }) out.add(c or 0xFF000000.toInt()) }
        for (c in COLORS) if (out.size < 7 && out.none { near(it, c) }) out.add(c)
        return out.toIntArray()
    }

    private fun near(a: Int, b: Int): Boolean {
        val dr = android.graphics.Color.red(a) - android.graphics.Color.red(b)
        val dg = android.graphics.Color.green(a) - android.graphics.Color.green(b)
        val db = android.graphics.Color.blue(a) - android.graphics.Color.blue(b)
        return dr * dr + dg * dg + db * db < 40 * 40
    }

    private val paths = java.util.WeakHashMap<Stroke, Path>()
    private val pieces = java.util.WeakHashMap<Stroke, Array<Path>>()
    private val piece = Path()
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

    /** One stroke: even ones as a single line; a pen's as short pieces, each as thick as the finger's speed made it there. */
    fun drawStroke(c: Canvas, k: Stroke) {
        val ws = k.ws
        if (ws == null || ws.size * 2 != k.pts.size || k.pts.size < 6) { c.drawPath(path(k), paint(k)); return }
        val ps = pieces.getOrPut(k) { Array(ws.size) { i -> piecePath(k.pts, k.pts.size, i, Path()) } }
        val pt = paint(k)
        for (i in ps.indices) { pt.strokeWidth = k.width * ws[i]; c.drawPath(ps[i], pt) }
    }

    /**
     * The [i]th piece of the smoothed line through the first [n] numbers of [pts]: from the middle before
     * point i to the middle after it, curving through the point (the ends run straight to the end points).
     */
    fun piecePath(pts: FloatArray, n: Int, i: Int, into: Path): Path {
        into.reset()
        val m = n / 2
        fun mx(j: Int) = (pts[2 * j] + pts[2 * j + 2]) / 2f
        fun my(j: Int) = (pts[2 * j + 1] + pts[2 * j + 3]) / 2f
        when (i) {
            0 -> { into.moveTo(pts[0], pts[1]); into.lineTo(mx(0), my(0)) }
            m - 1 -> { into.moveTo(mx(m - 2), my(m - 2)); into.lineTo(pts[2 * m - 2], pts[2 * m - 1]) }
            else -> { into.moveTo(mx(i - 1), my(i - 1)); into.quadTo(pts[2 * i], pts[2 * i + 1], mx(i), my(i)) }
        }
        return into
    }

    /** A stroke still being drawn (points in pixels, [ws] per point): drawn the same way it will be kept. */
    fun drawLive(c: Canvas, pts: FloatArray, ws: FloatArray?, n: Int, color: Int, width: Float, pen: Int, live: Path) {
        val pt = style(color, width, pen)
        if (ws == null || n < 6) { c.drawPath(live, pt); return }
        for (i in 0 until n / 2) { pt.strokeWidth = width * ws[i]; c.drawPath(piecePath(pts, n, i, piece), pt) }
    }

    // ---- Words on a canvas ----

    private val words = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)

    /** The paint a caption is drawn with, at [w] pixels to the canvas's width. */
    fun captionPaint(k: Caption, w: Float): android.text.TextPaint {
        words.typeface = Fonts.bodyMedium
        words.textSize = k.size * w
        words.color = if (k.color == 0) Retro.INK else k.color
        return words
    }

    /** How wide a caption is, as a part of the canvas's width. */
    fun captionWidth(k: Caption): Float {
        val p = captionPaint(k, 1000f)
        var most = 0f
        for (line in k.text.split('\n')) most = maxOf(most, p.measureText(line))
        return (most / 1000f).coerceAtLeast(k.size)
    }

    /** Every caption on [b] where it sits, turned as it's turned (all but [skip]). */
    fun drawCaptions(c: Canvas, b: Block, w: Float, skip: Caption? = null) {
        for (k in b.captions) {
            if (k === skip || k.text.isBlank()) continue
            c.save()
            if (k.r != 0f) c.rotate(k.r, (k.x + captionWidth(k) / 2f) * w, (k.y + k.bottom) / 2f * w)
            val p = captionPaint(k, w)
            var y = k.y * w + k.size * w
            for (line in k.text.split('\n')) { c.drawText(line, k.x * w, y, p); y += k.size * w * 1.35f }
            c.restore()
        }
    }

    fun style(color: Int, width: Float, pen: Int): Paint {
        p.strokeWidth = width
        p.strokeCap = if (pen == Stroke.HIGHLIGHT) Paint.Cap.SQUARE else Paint.Cap.ROUND
        p.color = if (over != 0) over else if (pen == Stroke.HIGHLIGHT) Retro.withAlpha(color, 0.36f) else if (pen == Stroke.MARKER) Retro.withAlpha(color, 0.92f) else color
        return p
    }

    private var over = 0

    /** Draws everything in [color] instead of its own until set back (a picked drawing's shadow); 0 is off. Gives the old one. */
    fun shadowOn(color: Int): Int { val was = over; over = color; return was }

    /** Every drawing on [b], on a canvas [w] wide whose top left is where [c] is now (all but [skip]). */
    fun draw(c: Canvas, b: Block, w: Float, skip: Drawing? = null) {
        for (k in b.drawings) if (k !== skip) draw(c, k, w)
    }

    private val reach = FloatArray(4)

    /** One drawing where it sits, at its size, turned about its middle; its highlighter first, under its ink. */
    fun draw(c: Canvas, k: Drawing, w: Float) {
        if (k.strokes.isEmpty()) return
        c.save()
        if (k.r != 0f) { k.bounds(reach); c.rotate(k.r, (reach[0] + reach[2]) / 2f * w, (reach[1] + reach[3]) / 2f * w) }
        c.translate(k.x * w, k.y * w)
        c.scale(k.s * w, k.s * w)
        for (pass in 0..1) for (st in k.strokes) {
            if ((st.pen == Stroke.HIGHLIGHT) != (pass == 0)) continue
            drawStroke(c, st)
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

    /** The photo [a] filling [w] by [h] at the top left of [c], cut to fit from its middle (a card's cover). */
    fun cover(c: Canvas, a: Attachment, w: Float, h: Float) {
        r.set(0f, 0f, w, h)
        val bmp = got[a.file] ?: Media.thumb(ctx, a, w.toInt()) { x -> if (x != null) { got[a.file] = x; ready() } }?.also { got[a.file] = it }
        if (bmp == null) { c.drawRect(r, wash); return }
        val k = maxOf(w / bmp.width, h / bmp.height)
        val sw = w / k; val sh = h / k
        src.set(((bmp.width - sw) / 2f).toInt(), ((bmp.height - sh) / 2f).toInt(), ((bmp.width + sw) / 2f).toInt(), ((bmp.height + sh) / 2f).toInt())
        c.drawBitmap(bmp, src, r, img)
    }

    /** Draws [b] [w] wide at the top left of [c]; photos across the whole width have square corners (the card rounds them). */
    fun draw(c: Canvas, n: Note, b: Block, w: Float, radius: Float = 10 * d) {
        for (p in b.pics) {
            val a = n.attachment(p.id) ?: continue
            r.set(p.x * w, p.y * w, (p.x + p.w) * w, (p.y + p.w * Arrange.aspect(a)) * w)
            val bmp = got[a.file] ?: Media.thumb(ctx, a, r.width().toInt()) { x -> if (x != null) { got[a.file] = x; ready() } }?.also { got[a.file] = it }
            val full = p.x < 0.005f && p.w > 0.995f && p.r == 0f
            c.save()
            if (p.r != 0f) c.rotate(p.r, r.centerX(), r.centerY())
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
        Ink.drawCaptions(c, b, w)
    }
}

/**
 * One of the drawing tools in the dock: a pen (a stroke of its own width, in the colour you're using),
 * the eraser, the lasso or words (neither [pen] nor [colour]: its [tool] glyph, the eraser by default), or a colour (a dot). Ringed while it's the one in use.
 */
@android.annotation.SuppressLint("ViewConstructor")
class PenChip(ctx: android.content.Context, private val pen: Ink.Pen?, private val colour: Int?, private val tool: Glyphs.G? = null,
              onTap: () -> Unit) : android.view.View(ctx), Lit {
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
            Glyphs.draw(c, tool ?: Glyphs.G.ERASER, cx, cy, 20 * d, glyph)
            return
        }
        // A little wave drawn with it.
        line.reset()
        line.moveTo(cx - rad * 0.48f, cy + rad * 0.18f)
        line.cubicTo(cx - rad * 0.2f, cy - rad * 0.45f, cx + rad * 0.15f, cy + rad * 0.45f, cx + rad * 0.48f, cy - rad * 0.18f)
        c.drawPath(line, Ink.style(ink, (pen.width * 330 * d).coerceIn(1.5f * d, 11 * d), pen.kind))
    }
}
