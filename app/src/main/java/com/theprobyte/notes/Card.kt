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
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * A note on the board: a pane of glass lit from inside in the note's colour (none: plain glass),
 * with its first photo across the top, its title, a few lines or list items, a voice note's
 * waveform, and its reminder and labels. Drawn on Canvas; everything is laid out once per change.
 *
 * Tap opens it. Hold selects it. Slide it sideways to archive it (or, in the archive, bring it back).
 */
@SuppressLint("ViewConstructor")
class NoteCard(ctx: Context, var note: Note, private val events: Events) : View(ctx), Lit {
    interface Events {
        fun tap(c: NoteCard)
        fun hold(c: NoteCard)
        fun swiped(c: NoteCard)
        /** While something is selected, a tap selects instead of opening. */
        val selecting: Boolean
    }

    private val d = resources.displayMetrics.density
    private val glass = Glass(22 * d, d)
    override val touch get() = glass.touch
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.display; textSize = 17.5f * d; color = Retro.INK }
    private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 14f * d; color = Retro.blend(Retro.INK, Retro.DIM, 0.3f) }
    private val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 12.5f * d; color = Retro.DIM }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val img = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = Path()
    private val rf = RectF()
    private val m = Matrix()
    private val pad = 14 * d

    private var title: StaticLayout? = null
    private var body: StaticLayout? = null
    private class Row(val layout: StaticLayout, val checked: Boolean, val indent: Int)
    private val rows = ArrayList<Row>()
    private var moreLine: String? = null
    private var photoH = 0
    private var photo: Bitmap? = null
    private var extraPhotos = 0
    private var meta = ArrayList<Pair<Glyphs.G?, String>>()
    private var metaDots = ArrayList<Int>()
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var laidFor = -1

    /** Chosen while selecting. */
    var chosen = false
        set(v) { if (v != field) { field = v; paintGlass(); invalidate() } }

    /** How many lines of text a card shows (fewer in one column, where cards are wider). */
    var maxBodyLines = 9

    init {
        paintGlass()
        isClickable = true
        contentDescription = note.title.ifBlank { "Note" }
    }

    fun bind(n: Note) {
        note = n
        laidFor = -1
        photo = null
        paintGlass()
        contentDescription = n.title.ifBlank { n.body.take(40).ifBlank { "Note" } }
        requestLayout()
        invalidate()
    }

    private fun paintGlass() {
        val col = NoteColor.ALL[note.color]
        glass.glow = if (col != 0) col else null
        glass.glowX = 0f
        glass.glowY = 0f
        if (chosen) glass.rimColor = Retro.MUSTARD else glass.rimReset()
        glass.fill = if (col != 0) Retro.withAlpha(Retro.blend(Retro.SHEET, col, 0.08f), 0.94f) else Retro.withAlpha(Retro.SHEET, 0.94f)
    }

    private fun sl(s: CharSequence, p: TextPaint, w: Int, lines: Int, spacing: Float = 1.12f): StaticLayout =
        StaticLayout.Builder.obtain(s, 0, s.length, p, w.coerceAtLeast(1))
            .setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(0f, spacing)
            .setIncludePad(false).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()

    private fun lay(w: Int) {
        laidFor = w
        val inner = (w - 2 * pad).toInt()
        val n = note
        val first = n.images.firstOrNull()
        photoH = if (first != null && first.w > 0) {
            (w * (first.h.toFloat() / first.w).coerceIn(0.5f, 1.3f)).toInt()
        } else if (first != null) (w * 0.75f).toInt() else 0
        extraPhotos = (n.images.size - 1).coerceAtLeast(0)
        title = n.title.takeIf { it.isNotBlank() }?.let { sl(it.trim(), titlePaint, inner, 3, 1.05f) }
        rows.clear()
        moreLine = null
        body = null
        if (n.isList) {
            val ticked = NotesApp.prefs(context).tickedToBottom
            val open = if (ticked) n.items.filter { !it.checked } else n.items
            val show = open.take(7)
            for (it in show) rows.add(Row(sl(it.text.ifBlank { " " }, bodyPaint, (inner - 24 * d - it.indent * 14 * d).toInt(), 2), it.checked, it.indent))
            val left = open.size - show.size
            val done = n.items.count { it.checked }
            moreLine = listOfNotNull(if (left > 0) "+ $left more" else null, if (ticked && done > 0) "$done ticked" else null).joinToString(" · ").ifEmpty { null }
        } else if (n.body.isNotBlank()) {
            body = sl(Format.styled(n), bodyPaint, inner, maxBodyLines, 1.18f)
        }
        meta.clear()
        metaDots.clear()
        if (n.remindAt > 0) meta.add(Glyphs.G.BELL to Reminders.describe(n.remindAt, n.repeat).substringBefore(" ·"))
        for (l in n.labels.take(2)) meta.add(null to l)
        if (n.labels.size > 2) meta.add(null to "+${n.labels.size - 2}")
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        if (laidFor != w) lay(w)
        var h = 0f
        val bodyish = title != null || body != null || rows.isNotEmpty() || note.voices.isNotEmpty() || meta.isNotEmpty()
        h += photoH
        if (bodyish) h += pad - (if (photoH > 0) 2 * d else 0f)
        title?.let { h += it.height + (if (body != null || rows.isNotEmpty()) 7 * d else 0f) }
        body?.let { h += it.height }
        for (r in rows) h += maxOf(r.layout.height.toFloat(), 18 * d) + 6 * d
        moreLine?.let { h += 18 * d }
        if (note.voices.isNotEmpty()) h += 10 * d + 30 * d
        if (meta.isNotEmpty()) h += 10 * d + 26 * d
        if (bodyish) h += pad
        if (photoH > 0 && !bodyish) h = photoH.toFloat()
        // A note that's empty but for colour still shows as a small card.
        setMeasuredDimension(w, maxOf(h.toInt(), (54 * d).toInt()))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        rf.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.round(rf, 22 * d)
    }

    private fun photoReady() {
        val a = note.images.firstOrNull() ?: return
        if (photo != null || width == 0) return
        val b = Media.thumb(context, a, width) { got -> if (got != null && note.images.firstOrNull()?.file == a.file) { photo = got; invalidate() } }
        if (b != null) photo = b
    }

    private var shaderFor: android.graphics.Bitmap? = null
    private var shaderW = 0
    private var shaderH = 0

    override fun onDraw(c: Canvas) {
        glass.setBounds(0, 0, width, height)
        glass.draw(c)
        var y = 0f
        if (photoH > 0) {
            photoReady()
            c.save()
            c.clipPath(clip)
            val b = photo
            if (b != null) {
                // The photo's shader is made once per photo and size, not every frame.
                if (shaderFor !== b || shaderW != width || shaderH != photoH) {
                    val sh = android.graphics.BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    val k = maxOf(width.toFloat() / b.width, photoH.toFloat() / b.height)
                    m.setScale(k, k)
                    m.postTranslate((width - b.width * k) / 2f, (photoH - b.height * k) / 2f)
                    sh.setLocalMatrix(m)
                    img.shader = sh
                    shaderFor = b; shaderW = width; shaderH = photoH
                }
                c.drawRect(0f, 0f, width.toFloat(), photoH.toFloat(), img)
            } else {
                ink.style = Paint.Style.FILL
                ink.color = Retro.withAlpha(Retro.INK, 0.05f)
                c.drawRect(0f, 0f, width.toFloat(), photoH.toFloat(), ink)
            }
            c.restore()
            if (extraPhotos > 0) {
                val s = "+$extraPhotos"
                val tw = metaPaint.measureText(s)
                rf.set(width - tw - 26 * d, photoH - 34 * d, width - 8 * d, photoH - 8 * d)
                ink.color = Retro.withAlpha(Retro.BG, 0.7f)
                c.drawRoundRect(rf, 13 * d, 13 * d, ink)
                metaPaint.color = Retro.INK
                c.drawText(s, rf.left + 9 * d, rf.centerY() + 4.5f * d, metaPaint)
                metaPaint.color = Retro.DIM
            }
            y = photoH.toFloat() - 2 * d
        }
        val bodyish = title != null || body != null || rows.isNotEmpty() || note.voices.isNotEmpty() || meta.isNotEmpty()
        if (!bodyish) return
        y += pad
        title?.let {
            c.save(); c.translate(pad, y); it.draw(c); c.restore()
            y += it.height + (if (body != null || rows.isNotEmpty()) 7 * d else 0f)
        }
        body?.let { c.save(); c.translate(pad, y); it.draw(c); c.restore(); y += it.height }
        for (r in rows) {
            val x0 = pad + r.indent * 14 * d
            val rh = maxOf(r.layout.height.toFloat(), 18 * d)
            val cy = y + minOf(rh, 18 * d) / 2f + 1 * d
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = 1.5f * d
            ink.color = Retro.withAlpha(Retro.INK, 0.4f)
            if (r.checked) {
                ink.style = Paint.Style.FILL; ink.color = Retro.TEAL
                c.drawCircle(x0 + 7.5f * d, cy, 7.5f * d, ink)
            } else c.drawCircle(x0 + 7.5f * d, cy, 7f * d, ink)
            c.save(); c.translate(x0 + 24 * d, y + (rh - r.layout.height) / 2f)
            if (r.checked) bodyPaint.color = Retro.DIM
            r.layout.draw(c)
            bodyPaint.color = Retro.blend(Retro.INK, Retro.DIM, 0.3f)
            c.restore()
            y += rh + 6 * d
        }
        moreLine?.let { c.drawText(it, pad, y + 13 * d, metaPaint); y += 18 * d }
        note.voices.firstOrNull()?.let { a ->
            y += 10 * d
            val cy = y + 15 * d
            ink.style = Paint.Style.FILL
            ink.color = Retro.withAlpha(Retro.ORANGE, 0.42f)
            c.drawCircle(pad + 15 * d, cy, 15 * d, ink)
            ink.color = Lens.on(Retro.ORANGE)
            ink.strokeWidth = 1.6f * d
            Glyphs.draw(c, Glyphs.G.PLAY, pad + 15.5f * d, cy, 13 * d, ink)
            val dur = Voice.duration(a.ms)
            val tw = metaPaint.measureText(dur)
            val x0 = pad + 38 * d
            val x1 = width - pad - tw - 8 * d
            val bars = if (a.wave.isNotEmpty()) a.wave else FloatArray(24) { 0.15f }
            val n = minOf(bars.size, ((x1 - x0) / (4.5f * d)).toInt().coerceAtLeast(4))
            val step = (x1 - x0) / n
            wave.strokeWidth = minOf(step * 0.55f, 2.6f * d)
            wave.color = Retro.ORANGE
            for (i in 0 until n) {
                val v = bars[i * bars.size / n]
                val h = maxOf(wave.strokeWidth, v * 22 * d)
                val x = x0 + i * step + step / 2f
                c.drawLine(x, cy - h / 2f, x, cy + h / 2f, wave)
            }
            c.drawText(dur, width - pad - tw, cy + 4.5f * d, metaPaint)
            y += 30 * d
        }
        if (meta.isNotEmpty()) {
            y += 10 * d
            var x = pad
            for ((g, s) in meta) {
                val tw = metaPaint.measureText(s)
                val w = tw + 18 * d + (if (g != null) 18 * d else 0f)
                if (x + w > width - pad && x > pad) break
                rf.set(x, y, x + w, y + 26 * d)
                ink.style = Paint.Style.FILL
                ink.color = Retro.withAlpha(Retro.INK, 0.07f)
                c.drawRoundRect(rf, 13 * d, 13 * d, ink)
                var tx = x + 9 * d
                if (g != null) {
                    ink.color = Retro.DIM
                    ink.strokeWidth = 1.5f * d
                    Glyphs.draw(c, g, tx + 6 * d, rf.centerY(), 13 * d, ink)
                    tx += 18 * d
                }
                c.drawText(s, tx, rf.centerY() + 4.3f * d, metaPaint)
                x += w + 6 * d
            }
        }
    }

    // ---- Touch: tap, hold, or slide sideways ----

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var sliding = false
    private var held = false
    private var vt: android.view.VelocityTracker? = null
    private val holdLater = Runnable {
        held = true
        Motion.squeeze(this, 1f)
        Press.light(this, downX, downY, false)
        events.hold(this)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; sliding = false; held = false
                vt?.recycle(); vt = android.view.VelocityTracker.obtain(); vt?.addMovement(e)
                Motion.squeeze(this, 0.965f)
                Press.light(this, e.x, e.y, true)
                postDelayed(holdLater, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dx = e.x - downX
                val dy = e.y - downY
                if (!sliding && !held && !events.selecting && abs(dx) > slop * 1.5f && abs(dx) > abs(dy) * 1.6f) {
                    sliding = true
                    removeCallbacks(holdLater)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    Press.light(this, e.x, e.y, false)
                    Motion.squeeze(this, 1f)
                }
                if (sliding) {
                    translationX = dx
                    alpha = (1f - abs(dx) / width * 0.9f).coerceIn(0.1f, 1f)
                } else if (abs(dx) > slop || abs(dy) > slop) {
                    removeCallbacks(holdLater)
                    Press.follow(this, e.x, e.y)
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(holdLater)
                Motion.squeeze(this, 1f)
                Press.light(this, e.x, e.y, false)
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                if (sliding) {
                    val dx = translationX
                    if (abs(dx) > width * 0.36f || (abs(vx) > 1400 * d && vx * dx > 0)) flyOff(dx) else settle()
                } else if (!held && abs(e.x - downX) < slop && abs(e.y - downY) < slop) {
                    Buzz.buzz(this, Buzz.Kind.TICK)
                    events.tap(this)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(holdLater)
                Motion.squeeze(this, 1f)
                Press.light(this, e.x, e.y, false)
                if (sliding) settle()
            }
        }
        return true
    }

    private fun settle() {
        val s = Motion.settle(1f)
        val fromX = translationX
        val fromA = alpha
        s.snap(0f); s.to(1f)
        Motion.run(this, s, { k -> translationX = fromX * (1f - k); alpha = fromA + (1f - fromA) * k })
    }

    private fun flyOff(dx: Float) {
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        val s = Motion.leave(0f)
        s.to(1f)
        val fromX = translationX
        val to = (if (dx > 0) 1f else -1f) * width * 1.3f
        val fromA = alpha
        Motion.run(this, s, { k -> translationX = fromX + (to - fromX) * k; alpha = fromA * (1f - k) }, { events.swiped(this) })
    }
}
