package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * A strip of frames (a GIF's, or a video's) with two handles you drag to keep only the part between
 * them: the rest dims, the kept part has a frame round it, and a thin line shows what's playing.
 * [start] and [end] are parts of the whole, 0 to 1.
 */
class RangeStrip(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    var thumbs: List<Bitmap> = emptyList()
        set(v) { field = v; invalidate() }
    var start = 0f
        private set
    var end = 1f
        private set
    /** The least and most it can keep, as parts of the whole. */
    var minSpan = 0.02f
    var maxSpan = 1f
    /** Where playing is (0 to 1), or below 0 for nowhere. */
    var playhead = -1f
        set(v) { if (field != v) { field = v; invalidate() } }
    /** The range moved: [done] once the finger lets go. */
    var onChange: ((start: Float, end: Float, done: Boolean) -> Unit)? = null

    private val img = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dim = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grip = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val strip = RectF()
    private val cell = RectF()
    private val src = Rect()
    private val box = RectF()
    private val clip = Path()
    private val hw get() = 14 * d

    fun set(s: Float, e: Float) {
        start = s.coerceIn(0f, 1f)
        end = e.coerceIn(start, 1f)
        invalidate()
    }

    private fun xOf(f: Float) = strip.left + f * strip.width()

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        strip.set(hw, 4 * d, w - hw, h - 4 * d)
        clip.reset()
        clip.addRoundRect(strip, 10 * d, 10 * d, Path.Direction.CW)
        // The handles sit near the screen's edges: dragging them doesn't count as going back.
        systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
    }

    override fun onDraw(c: Canvas) {
        if (strip.width() <= 0f) return
        c.save()
        c.clipPath(clip)
        dim.color = Retro.withAlpha(Retro.INK, 0.06f)
        c.drawRect(strip, dim)
        val n = thumbs.size
        if (n > 0) {
            val cw = strip.width() / n
            for ((i, b) in thumbs.withIndex()) {
                cell.set(strip.left + i * cw, strip.top, strip.left + (i + 1) * cw + 0.5f, strip.bottom)
                // Each frame fills its cell, cropped from the middle.
                val k = maxOf(cell.width() / b.width, cell.height() / b.height)
                val sw = (cell.width() / k).toInt().coerceIn(1, b.width)
                val sh = (cell.height() / k).toInt().coerceIn(1, b.height)
                src.set((b.width - sw) / 2, (b.height - sh) / 2, (b.width + sw) / 2, (b.height + sh) / 2)
                c.drawBitmap(b, src, cell, img)
            }
        }
        val x0 = xOf(start)
        val x1 = xOf(end)
        dim.color = Retro.withAlpha(Retro.BG, 0.68f)
        c.drawRect(strip.left, strip.top, x0, strip.bottom, dim)
        c.drawRect(x1, strip.top, strip.right, strip.bottom, dim)
        if (playhead >= 0f) {
            grip.color = Retro.withAlpha(Retro.INK, 0.9f)
            grip.strokeWidth = 2.2f * d
            val px = xOf(playhead)
            c.drawLine(px, strip.top + 3 * d, px, strip.bottom - 3 * d, grip)
        }
        c.restore()
        // The kept part: a frame in the accent, thick handles at its ends.
        edge.color = Retro.MUSTARD
        edge.style = Paint.Style.STROKE
        edge.strokeWidth = 2.5f * d
        box.set(x0 - hw / 2f, strip.top - 1 * d, x1 + hw / 2f, strip.bottom + 1 * d)
        c.drawRoundRect(box, 10 * d, 10 * d, edge)
        edge.style = Paint.Style.FILL
        for (x in floatArrayOf(x0 - hw / 2f, x1 + hw / 2f)) {
            box.set(x - hw / 2f, strip.top - 1 * d, x + hw / 2f, strip.bottom + 1 * d)
            c.drawRoundRect(box, 6 * d, 6 * d, edge)
            grip.color = Retro.withAlpha(Retro.BG, 0.7f)
            grip.strokeWidth = 2 * d
            c.drawLine(x, strip.centerY() - 8 * d, x, strip.centerY() + 8 * d, grip)
        }
    }

    // Which handle is held: 0 the start, 1 the end, -1 none.
    private var grab = -1
    private var lastX = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (strip.width() <= 0f || !isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val a = kotlin.math.abs(e.x - (xOf(start) - hw / 2f))
                val b = kotlin.math.abs(e.x - (xOf(end) + hw / 2f))
                val reach = 30 * d
                grab = when {
                    a <= b && a < reach -> 0
                    b < reach -> 1
                    // Elsewhere: the nearer end jumps there.
                    e.x < (xOf(start) + xOf(end)) / 2f -> 0
                    else -> 1
                }
                lastX = e.x
                parent?.requestDisallowInterceptTouchEvent(true)
                Buzz.buzz(this, Buzz.Kind.TICK)
                if (a >= reach && b >= reach) move(e.x)
            }
            MotionEvent.ACTION_MOVE -> if (grab >= 0) move(e.x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (grab >= 0) { grab = -1; onChange?.invoke(start, end, true) }
            }
        }
        return true
    }

    private fun move(x: Float) {
        val f = ((x - strip.left) / strip.width()).coerceIn(0f, 1f)
        if (grab == 0) {
            start = f.coerceAtMost(end - minSpan).coerceAtLeast(0f)
            // Past the most it can keep: the other end comes along.
            if (end - start > maxSpan) end = start + maxSpan
        } else {
            end = f.coerceAtLeast(start + minSpan).coerceAtMost(1f)
            if (end - start > maxSpan) start = end - maxSpan
        }
        invalidate()
        onChange?.invoke(start, end, false)
    }
}
