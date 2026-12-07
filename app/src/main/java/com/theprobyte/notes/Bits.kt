package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup

/** Children in rows that wrap, like words: chips under a note's title, swatches, label pills. */
class Flow(ctx: Context, private val gapX: Int, private val gapY: Int) : ViewGroup(ctx) {
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val maxW = MeasureSpec.getSize(wSpec) - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var rowH = 0
        var widest = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            c.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gapY; rowH = 0 }
            x += c.measuredWidth + gapX
            widest = maxOf(widest, x - gapX)
            rowH = maxOf(rowH, c.measuredHeight)
        }
        val h = if (childCount == 0) 0 else y + rowH
        setMeasuredDimension(if (MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(wSpec) else widest + paddingLeft + paddingRight,
            h + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gapY; rowH = 0 }
            c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + gapX
            rowH = maxOf(rowH, c.measuredHeight)
        }
    }
}

/** A small glass chip: a line drawing and a few words ("Sat, 10:00 am", a label). Tappable when given [onTap]. */
@SuppressLint("ViewConstructor")
class Chip(ctx: Context, words: String, private val glyph: Glyphs.G?, private val dot: Int = 0, onTap: ((View) -> Unit)? = null) : View(ctx), Lit {
    private val d = resources.displayMetrics.density
    private val lens = Lens(d)
    override val touch get() = lens.touch
    private val text = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 13.5f * d; color = Retro.withAlpha(Retro.INK, 0.86f) }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    var words: String = words
        set(v) { field = v; requestLayout(); invalidate() }
    /** A time gone by (an overdue reminder): words and drawing in brick ([Reminders.PAST]). */
    var past = false
        set(v) { field = v; text.color = if (v) Reminders.PAST else Retro.withAlpha(Retro.INK, 0.86f); invalidate() }

    init {
        if (onTap != null) {
            Ui.pressable(this, 0.94f)
            setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onTap(it) }
        }
    }

    private fun lead() = if (glyph != null || dot != 0) 22 * d else 0f

    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension((12 * d + lead() + text.measureText(words) + 13 * d).toInt(), (32 * d).toInt())

    override fun onDraw(c: Canvas) {
        lens.setBounds(0, 0, width, height)
        lens.draw(c)
        val cy = height / 2f
        if (glyph != null) {
            ink.color = if (dot != 0) dot else if (past) Reminders.PAST else Retro.withAlpha(Retro.INK, 0.8f)
            ink.strokeWidth = 1.7f * d
            Glyphs.draw(c, glyph, 12 * d + 8 * d, cy, 15 * d, ink)
        } else if (dot != 0) {
            ink.style = Paint.Style.FILL
            ink.color = dot
            c.drawCircle(12 * d + 5 * d, cy, 4 * d, ink)
        }
        c.drawText(words, 12 * d + lead(), cy + text.textSize * 0.35f, text)
    }
}

/** A round tick box: a ring, or filled teal with a check that draws itself in when ticked. */
class CheckCircle(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spring = Motion.press(0f)
    private var run: Motion.Runner? = null
    var checked = false
        private set
    /** In a numbered list: "3." in place of the circle (dimmed once ticked). */
    var number: String? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    fun set(on: Boolean, animate: Boolean) {
        if (on == checked && animate && spring.value == (if (on) 1f else 0f)) return
        checked = on
        run?.cancel()
        if (!animate || !Motion.on) { spring.snap(if (on) 1f else 0f); invalidate(); return }
        spring.to(if (on) 1f else 0f)
        run = Motion.run(this, spring, { invalidate() })
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((40 * d).toInt(), (40 * d).toInt())

    override fun onDraw(c: Canvas) {
        val k = spring.value.coerceIn(0f, 1.2f)
        val cx = width / 2f
        val cy = height / 2f
        number?.let { n ->
            p.style = Paint.Style.FILL
            p.typeface = Fonts.mono
            p.textSize = 15 * d
            p.textAlign = Paint.Align.CENTER
            p.color = Retro.blend(Retro.withAlpha(Retro.INK, 0.75f), Retro.withAlpha(Retro.TEAL, 0.9f), k.coerceIn(0f, 1f))
            c.drawText(n, cx, cy + 5 * d, p)
            return
        }
        val r = 10.5f * d
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.6f * d
        p.color = Retro.withAlpha(Retro.INK, 0.45f * (1f - k.coerceAtMost(1f)))
        c.drawCircle(cx, cy, r, p)
        if (k > 0.01f) {
            p.style = Paint.Style.FILL
            p.color = Retro.TEAL
            c.drawCircle(cx, cy, r * (0.6f + 0.4f * k), p)
            p.color = Retro.BG
            p.strokeWidth = 2.4f * d
            Glyphs.drawCheck(c, cx, cy, 15 * d, p, k.coerceIn(0f, 1f))
        }
    }
}

/** A voice note's loudness as rounded bars; the played part in [color], the rest dimmer. */
class Wave(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    var bars: FloatArray = FloatArray(0)
        set(v) { field = v; invalidate() }
    var played = 0f
        set(v) { field = v; invalidate() }
    var color = Retro.ORANGE

    override fun onDraw(c: Canvas) {
        val n = if (bars.isEmpty()) 32 else bars.size
        val step = width.toFloat() / n
        p.strokeWidth = (step * 0.55f).coerceAtMost(3.2f * d)
        val mid = height / 2f
        for (i in 0 until n) {
            val v = if (bars.isEmpty()) 0.12f else bars[i]
            val h = maxOf(p.strokeWidth, v * height * 0.92f)
            val x = i * step + step / 2f
            p.color = if ((i + 0.5f) / n <= played) color else Retro.withAlpha(color, 0.42f)
            c.drawLine(x, mid - h / 2f + p.strokeWidth / 2f, x, mid + h / 2f - p.strokeWidth / 2f, p)
        }
    }
}

/** A voice note in a note: play or pause, its waveform filling as it plays, how long it is. */
@SuppressLint("ViewConstructor")
class VoiceRow(ctx: Context, val a: Attachment, onRemove: ((Attachment) -> Unit)?) : android.widget.LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val play = RoundButton(ctx, Glyphs.G.PLAY, filled = true, accent = Retro.ORANGE) { Voice.toggle(ctx, a) }.apply { size = 42 }
    /** Where its sound comes from (the rings behind the page go out from here while it plays). */
    val button: View get() = play
    private val wave = Wave(ctx).apply { bars = a.wave }
    private val time = Ui.text(ctx, Voice.duration(a.ms), 13f, Fonts.mono, Retro.DIM)
    private val listen: () -> Unit = { sync() }

    init {
        orientation = HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        background = Glass(22 * d, d, null, Glass.Depth.WELL)
        setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
        addView(play)
        addView(wave, LayoutParams(0, (30 * d).toInt(), 1f).apply { leftMargin = (12 * d).toInt(); rightMargin = (12 * d).toInt() })
        addView(time)
        if (onRemove != null) addView(GlyphTap(ctx, Glyphs.G.CLOSE) { onRemove(a) })
        else addView(View(ctx), LayoutParams((10 * d).toInt(), 1))
    }

    private fun sync() {
        val on = Voice.playing == a.file
        play.glyph = if (on) Glyphs.G.PAUSE else Glyphs.G.PLAY
        play.invalidate()
        wave.played = if (on) Voice.progress() else 0f
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Voice.listen(listen); sync() }
    override fun onDetachedFromWindow() { Voice.unlisten(listen); super.onDetachedFromWindow() }
}

/** A photo, cropped to fill a rounded tile, read in the background; a soft placeholder until it's there. */
@SuppressLint("ViewConstructor")
class PhotoTile(ctx: Context, private val a: Attachment, private val radius: Float) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val m = Matrix()
    private val r = RectF()
    private var bmp: Bitmap? = null

    private fun load() {
        if (width == 0) return
        val b = Media.thumb(context, a, width) { got -> if (got != null) { bmp = got; shaderFor(got); invalidate() } }
        if (b != null) { bmp = b; shaderFor(b) }
    }

    private fun shaderFor(b: Bitmap) {
        val sh = android.graphics.BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val k = maxOf(width.toFloat() / b.width, height.toFloat() / b.height)
        m.setScale(k, k)
        m.postTranslate((width - b.width * k) / 2f, (height - b.height * k) / 2f)
        sh.setLocalMatrix(m)
        p.shader = sh
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { load() }

    override fun onDraw(c: Canvas) {
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        if (bmp == null) {
            shade.color = Retro.withAlpha(Retro.INK, 0.06f)
            c.drawRoundRect(r, radius, radius, shade)
            return
        }
        c.drawRoundRect(r, radius, radius, p)
    }
}

/**
 * A round glass button that's held, not tapped (moving a note to the trash): a ring fills around it
 * while you hold; let go early and it drains, with a word on how to use it.
 */
@SuppressLint("ViewConstructor")
class HoldRound(ctx: Context, private val glyph: Glyphs.G, private val accent: Int, private val ms: Long, private val hint: () -> Unit,
                private val onArmed: () -> Unit) : View(ctx), Lit {
    private val d = resources.displayMetrics.density
    private val lens = Lens(d)
    override val touch get() = lens.touch
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val r = RectF()
    private var k = 0f
    private var start = 0L
    private var holding = false
    private var drain: Motion.Runner? = null
    var size = 52
    private val tick = object : Runnable {
        override fun run() {
            if (!holding) return
            k = ((System.currentTimeMillis() - start - 120L).toFloat() / ms).coerceIn(0f, 1f)
            invalidate()
            if (k >= 1f) {
                holding = false
                Buzz.buzz(this@HoldRound, Buzz.Kind.LONG)
                onArmed()
                drainLater()
            } else postOnAnimation(this)
        }
    }

    init { post { if (contentDescription == null) contentDescription = Glyphs.said(glyph) } }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((size * d).toInt(), (size * d).toInt())

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Pressed again while the ring was still draining: the drain stops, so the two never fight over it.
                drain?.cancel(); drain = null
                holding = true; start = System.currentTimeMillis()
                Motion.squeeze(this, 0.9f); Press.light(this, e.x, e.y, true)
                Buzz.buzz(this, Buzz.Kind.SOFT)
                postOnAnimation(tick)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                Motion.squeeze(this, 1f); Press.light(this, e.x, e.y, false)
                if (holding) {
                    holding = false
                    if (e.actionMasked == MotionEvent.ACTION_UP && k < 0.3f) hint()
                    drainLater()
                }
            }
        }
        return true
    }

    /** The ring empties from where it got to, quick and straight (the house's leaving spring). */
    private fun drainLater() {
        drain?.cancel()
        val s = Motion.leave(k)
        s.to(0f)
        drain = Motion.run(this, s, { v -> k = v.coerceIn(0f, 1f); invalidate() }, { drain = null })
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val rad = minOf(cx, cy)
        lens.setBounds((cx - rad).toInt(), (cy - rad).toInt(), (cx + rad).toInt(), (cy + rad).toInt())
        lens.lit = k
        lens.draw(c)
        ink.color = Retro.blend(Retro.INK, Lens.on(accent), k)
        ink.strokeWidth = 2.1f * d
        Glyphs.draw(c, glyph, cx, cy, 22 * d, ink)
        if (k > 0.01f) {
            ring.strokeWidth = 2.5f * d
            ring.color = accent
            r.set(cx - rad + 2 * d, cy - rad + 2 * d, cx + rad - 2 * d, cy + rad - 2 * d)
            c.drawArc(r, -90f, 360f * k, false, ring)
        }
    }
}

/** The note's colour across its whole page, a little richer at the top (tinted glass, not a spot of light). */
class NoteGlow(private val d: Float) : android.graphics.drawable.Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var madeFor = 0
    private var madeW = 0
    private var madeH = 0
    var color = 0
        set(v) { if (v != field) { field = v; invalidateSelf() } }

    override fun draw(c: Canvas) {
        val w = bounds.width()
        if (color == 0 || w == 0) return
        if (madeFor != color || madeW != w || madeH != bounds.height()) {
            madeFor = color; madeW = w; madeH = bounds.height()
            // The whole page in the note's colour, a little richer at the top.
            val h = bounds.height().toFloat().coerceAtLeast(1f)
            p.shader = android.graphics.LinearGradient(0f, 0f, 0f, h,
                intArrayOf(Retro.withAlpha(color, 0.34f), Retro.withAlpha(color, 0.24f), Retro.withAlpha(color, BOTTOM), Retro.withAlpha(color, BOTTOM)),
                floatArrayOf(0f, 0.45f, 0.72f, 1f), Shader.TileMode.CLAMP)
        }
        c.drawRect(bounds, p)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

    companion object {
        private const val BOTTOM = 0.2f
        /** What the bottom of the page looks like over the screen's colour: the dock sits on it. 0 with no colour. */
        fun ground(color: Int) = if (color == 0) 0 else Retro.blend(Retro.BG, color, BOTTOM)
    }
}

/** A path for a rounded rectangle, made once and reused. */
fun Path.round(r: RectF, rad: Float) { reset(); addRoundRect(r, rad, rad, Path.Direction.CW) }

/** An empty place's mark: its glyph in a soft round well, breathing in once when it appears. */
class EmptyMark(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val well = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grow = Motion.bloom(1f)
    private var run: Motion.Runner? = null
    var glyph = Glyphs.G.NOTE
        set(v) { if (field != v) { field = v; invalidate() } }
    /** A mark that makes something (an empty room's): lit in the accent, a small + on it, pressed like a button. */
    var asks = false
        set(v) { field = v; if (v) Ui.pressable(this, 0.9f); isClickable = v; invalidate() }

    /** Swells into place (on the bloom spring). */
    fun breathe() {
        run?.cancel()
        if (!Motion.on) { grow.snap(1f); invalidate(); return }
        grow.snap(0.82f)
        grow.to(1f)
        run = Motion.run(this, grow, { invalidate() })
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (96 * d).toInt())

    override fun onDraw(c: Canvas) {
        val k = grow.value
        val cx = width / 2f
        val cy = height / 2f
        c.save()
        c.scale(k, k, cx, cy)
        well.style = Paint.Style.FILL
        well.color = Retro.withAlpha(Retro.INK, 0.045f)
        c.drawCircle(cx, cy, 38 * d, well)
        well.style = Paint.Style.STROKE
        well.strokeWidth = 1f * d
        well.color = Retro.withAlpha(Retro.INK, 0.08f)
        c.drawCircle(cx, cy, 38 * d, well)
        if (asks) {
            well.style = Paint.Style.FILL
            well.color = Retro.withAlpha(Retro.MUSTARD, 0.13f)
            c.drawCircle(cx, cy, 38 * d, well)
            well.style = Paint.Style.STROKE
            well.color = Retro.withAlpha(Retro.MUSTARD, 0.45f)
            c.drawCircle(cx, cy, 38 * d, well)
        }
        line.color = if (asks) Retro.INK else Retro.withAlpha(Retro.DIM, 0.9f)
        line.strokeWidth = 1.8f * d
        Glyphs.draw(c, glyph, cx, cy, 34 * d, line)
        if (asks) {
            // The small + at its lower right says a tap makes one.
            val bx = cx + 27 * d; val by = cy + 27 * d
            well.style = Paint.Style.FILL
            well.color = Retro.MUSTARD
            c.drawCircle(bx, by, 12 * d, well)
            line.color = Lens.on(Retro.MUSTARD)
            line.strokeWidth = 2f * d
            Glyphs.draw(c, Glyphs.G.PLUS, bx, by, 14 * d, line)
        }
        c.restore()
    }
}

/**
 * Something being read (a backup, a file being brought in): a few rows shaped like the ones coming, quiet glass, a soft
 * light passing over them again and again, and a line saying what's happening, so an empty page never
 * looks like an empty answer. It fades in a beat late (a quick read never shows it) and goes when told.
 */
class Waiting(ctx: Context, words: String) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val light = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.body; textSize = 13.5f * d * resources.configuration.fontScale; color = Retro.DIM
    }
    private val r = RectF()
    private val rows = 5
    private val rowH = 64 * d
    private var started = 0L
    var words = words
        set(v) { field = v; invalidate() }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (rows * rowH + 40 * d).toInt())

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        started = android.os.SystemClock.uptimeMillis()
    }

    override fun onDraw(c: Canvas) {
        val t = android.os.SystemClock.uptimeMillis() - started
        // With animations off: the rows and the words, still, once the wait is worth saying.
        val moving = Motion.on
        // Shown only once the wait is worth saying, faded in.
        val a = if (moving) ((t - 180L) / 260f).coerceIn(0f, 1f) else if (t >= 180L) 1f else 0f
        if (a > 0f) {
            text.alpha = (255 * a).toInt()
            c.drawText(words, 14 * d, 22 * d, text)
            // The light: a soft band crossing from left to right every 1.4 s.
            val sweep = if (moving) ((t % 1400L) / 1400f) * (width + 240 * d) - 120 * d else -1000 * d
            for (i in 0 until rows) {
                val top = 40 * d + i * rowH
                val fade = a * (1f - i * 0.16f)
                fun bar(x0: Float, y0: Float, x1: Float, y1: Float, rad: Float) {
                    r.set(x0, y0, x1, y1)
                    fill.color = Retro.withAlpha(Retro.INK, 0.05f * fade)
                    c.drawRoundRect(r, rad, rad, fill)
                    val k = (1f - kotlin.math.abs(r.centerX() - sweep) / (180 * d)).coerceIn(0f, 1f)
                    if (k > 0f) { light.color = Retro.withAlpha(Retro.INK, 0.06f * k * fade); c.drawRoundRect(r, rad, rad, light) }
                }
                bar(14 * d, top + 10 * d, 58 * d, top + 54 * d, 12 * d)
                bar(72 * d, top + 18 * d, 72 * d + (width - 150 * d) * (0.75f - (i % 3) * 0.12f), top + 30 * d, 6 * d)
                bar(72 * d, top + 38 * d, 72 * d + (width - 150 * d) * 0.4f, top + 46 * d, 4 * d)
            }
        }
        if (!isShown) return
        if (moving) postInvalidateOnAnimation() else if (a == 0f) postInvalidateDelayed(190L - t)
    }
}
