package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Bloom's hold-and-slide ring, as in Vault: hold something and round bubbles bloom out in an arc around
 * your thumb, fanned toward the middle of the screen so none hides under your hand. Slide onto one (a
 * tick as you reach it, the bubble lifts and wobbles), and let go to pick it. Let go back where you
 * started and the ring stays open for a tap. A caption above the ring names the bubble you're on.
 * A bubble with [Action.armMs] has to be held until its ring fills.
 */
@SuppressLint("ViewConstructor")
class ThumbRing(ctx: Context, private val title: String, private val actions: List<Action>, private val onClosed: () -> Unit) : View(ctx) {

    class Action(val label: String, val glyph: Glyphs.G, val accent: Int = Retro.MUSTARD, val armMs: Long = 0L, val run: () -> Unit)

    private val d = resources.displayMetrics.density
    private val n = actions.size
    // More bubbles sit further out and closer together, so the arc stays within about half a circle.
    private val baseRadius = (if (n >= 5) 128 else 112) * d
    private val bubble = 27 * d
    private val baseSpacing = Math.toRadians(if (n >= 5) 33.0 else 40.0).toFloat()
    // In a corner there's less room: the arc can sit closer together or further out (see layoutArc).
    private var radius = baseRadius
    private var spacing = baseSpacing
    private val angles = FloatArray(n)
    private val bloom = Array(n) { Motion.pop() }
    // Reaching a bubble lifts it with a wobble; leaving lets it down without one (a bounce back would blink it).
    private val hover = Array(n) { Motion.hover() }
    /** 1 while it's open; closing fades everything out where it is (the bubbles don't draw back in). */
    private var fade = Motion.leave(1f)
    private val landAt = LongArray(n)
    private val clock = Motion.Clock()
    private var ax = 0f
    private var ay = 0f
    private var hot = -1
    private var armStart = 0L
    private var armedDone = false
    private var travelled = 0f
    var closing = false
        private set
    private var placed = false

    private val scrim = Paint()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d; strokeCap = Paint.Cap.ROUND }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val armPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND }
    private val big = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.display; textSize = 26 * d; color = Retro.INK; textAlign = Paint.Align.CENTER }
    private val hint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 13.5f * d; color = Retro.DIM; textAlign = Paint.Align.CENTER }
    private val rf = RectF()
    private val loc = IntArray(2)
    /** Each bubble is a button's glass, clear until the thumb reaches it, then tinted its colour. Made once at a set size and scaled. */
    private val lenses = Array(n) { i -> Lens(d, actions[i].accent).apply { tint = 0f; setBounds(-bubble.toInt(), -bubble.toInt(), bubble.toInt(), bubble.toInt()) } }

    // The caption crossfade: the old words drift up and fade as the new ones settle.
    private var words = title
    private var oldWords: String? = null
    private val swap = Motion.text(1f)

    private companion object {
        /** Tilts to try, smallest first, in degrees. */
        val TILTS = (0..90 step 6).flatMap { if (it == 0) listOf(0) else listOf(-it, it) }
    }

    init {
        isClickable = true
        layoutParams = ViewGroup.LayoutParams(Ui.MATCH, Ui.MATCH)
    }

    /** Opens around a finger at screen coordinates. */
    fun openAt(rawX: Float, rawY: Float) {
        post {
            getLocationOnScreen(loc)
            ax = rawX - loc[0]
            ay = rawY - loc[1]
            layoutArc()
            placed = true
            val now = System.nanoTime() / 1_000_000
            for (i in 0 until n) bloom[i].to(1f, delayMs = 16L * i, now = now)
            Motion.ripple(this, n, 18)
            clock.rest()
            invalidate()
        }
    }

    /**
     * Fans the bubbles toward the middle of the screen so every one is on screen, even from a corner
     * (a corner of the dock). It tries the usual arc tilted a little, then the bubbles a little closer
     * together, then a little further from the thumb; if nothing fits, the arc that spills the least.
     */
    private fun layoutArc() {
        val tx = width / 2f
        val ty = height * 0.42f
        val base = if (hypot(tx - ax, ty - ay) < baseRadius) (-Math.PI / 2).toFloat() else atan2(ty - ay, tx - ax)
        val margin = bubble + 10 * d
        val top = 120 * d
        var bestSpill = Float.MAX_VALUE
        var bestR = baseRadius
        var bestS = baseSpacing
        var bestT = 0f
        search@ for (grow in 0..3) {
            val r = baseRadius + grow * 18 * d
            // Closest the bubbles may sit: a small gap between neighbours.
            val minS = 2f * asin(((bubble + 5 * d) / r).coerceAtMost(1f))
            for (squeeze in 0..3) {
                val sp = maxOf(minS, baseSpacing - squeeze * (baseSpacing - minS) / 3f)
                for (t in TILTS) {
                    val tilt = Math.toRadians(t.toDouble()).toFloat()
                    var spill = 0f
                    for (i in 0 until n) {
                        val a = base + tilt + (i - (n - 1) / 2f) * sp
                        val x = ax + cos(a) * r
                        val y = ay + sin(a) * r
                        spill += maxOf(0f, margin - x) + maxOf(0f, x - (width - margin)) + maxOf(0f, top - y) + maxOf(0f, y - (height - margin))
                    }
                    if (spill < bestSpill - 0.5f) { bestSpill = spill; bestR = r; bestS = sp; bestT = tilt }
                    if (spill == 0f) break@search
                }
            }
        }
        radius = bestR
        spacing = bestS
        for (i in 0 until n) angles[i] = base + bestT + (i - (n - 1) / 2f) * spacing
    }

    private fun pos(i: Int, out: FloatArray) {
        val f = bloom[i].value
        val lift = 14 * d * hover[i].value.coerceIn(0f, 1.3f)
        out[0] = ax + cos(angles[i]) * (radius * f + lift)
        out[1] = ay + sin(angles[i]) * (radius * f + lift)
    }

    private val p2 = FloatArray(2)

    /** Which bubble the finger is on: by direction from the thumb, once it has moved out a little. */
    private fun under(x: Float, y: Float): Int {
        val dist = hypot(x - ax, y - ay)
        if (dist < radius * 0.42f) return -1
        val a = atan2(y - ay, x - ax)
        var best = -1
        var bestDiff = Float.MAX_VALUE
        for (i in 0 until n) {
            var diff = abs(a - angles[i])
            while (diff > Math.PI) diff = abs(diff - (2 * Math.PI).toFloat())
            if (diff < bestDiff) { bestDiff = diff; best = i }
        }
        val tolerance = spacing / 2f + Math.toRadians(8.0).toFloat()
        return if (bestDiff <= tolerance && dist < radius + bubble * 2.6f) best else -1
    }

    private fun setHot(i: Int) {
        if (i == hot) return
        val now = System.nanoTime() / 1_000_000
        if (hot >= 0) hover[hot] = Motion.leave(hover[hot].value).also { it.to(0f) }
        hot = i
        armStart = now
        armedDone = false
        if (i >= 0) {
            hover[i] = Motion.hover(hover[i].value).also { it.to(1f) }
            landAt[i] = now
            Buzz.buzz(this, Buzz.Kind.TICK)
        }
        changeWords(if (i >= 0) actions[i].label else title)
        clock.rest()
        invalidate()
    }

    private fun changeWords(w: String) {
        if (w == words) return
        oldWords = words
        words = w
        swap.snap(0f)
        swap.to(1f)
    }

    /** For the screenshots: the thumb resting on bubble [i]. */
    fun demoHover(i: Int) {
        if (i !in 0 until n) return
        getLocationOnScreen(loc)
        track(loc[0] + ax + cos(angles[i]) * radius, loc[1] + ay + sin(angles[i]) * radius, false)
    }

    /** The finger from the hold, still down: track it, and pick on release. Screen coordinates. */
    fun track(rawX: Float, rawY: Float, up: Boolean) {
        if (!placed || closing) return
        getLocationOnScreen(loc)
        val x = rawX - loc[0]
        val y = rawY - loc[1]
        travelled = maxOf(travelled, hypot(x - ax, y - ay))
        setHot(under(x, y))
        if (up) release()
    }

    private fun release() {
        val i = hot
        when {
            i >= 0 && actions[i].armMs == 0L -> pick(i)
            i >= 0 -> { setHot(-1); changeWords("Keep holding to ${actions[i].label.lowercase()}") }
            // Let go on nothing: it fades away.
            else -> close()
        }
    }

    private fun pick(i: Int) {
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        val a = actions[i]
        close()
        a.run()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!placed || closing) return true
        when (e.actionMasked) {
            // Tapping off the bubbles closes it straight away, not when the finger lifts.
            MotionEvent.ACTION_DOWN -> { val i = nearest(e.x, e.y); if (i < 0) close() else setHot(i) }
            MotionEvent.ACTION_MOVE -> setHot(nearest(e.x, e.y))
            MotionEvent.ACTION_UP -> {
                val i = nearest(e.x, e.y)
                if (i < 0) close() else if (actions[i].armMs == 0L) pick(i) else { setHot(-1); changeWords("Keep holding to ${actions[i].label.lowercase()}") }
            }
            MotionEvent.ACTION_CANCEL -> setHot(-1)
        }
        return true
    }

    /** For taps once the ring is open: the bubble under the finger, by distance. */
    private fun nearest(x: Float, y: Float): Int {
        for (i in 0 until n) {
            pos(i, p2)
            if (hypot(x - p2[0], y - p2[1]) < bubble * 1.5f) return i
        }
        return -1
    }

    /**
     * Closes quickly: the bubbles draw back in, and whatever is behind sharpens at the same time
     * ([onClosed] runs now, not once they've gone). The ring takes itself away when they're in.
     */
    fun close() {
        if (closing) return
        closing = true
        fade = Motion.leave(fade.value).also { it.to(0f) }
        for (i in 0 until n) hover[i] = Motion.leave(hover[i].value).also { it.to(0f) }
        clock.rest()
        invalidate()
        onClosed()
        postDelayed({ remove() }, 320L)
    }

    private fun remove() { (parent as? ViewGroup)?.removeView(this) }

    override fun onDraw(c: Canvas) {
        if (!placed) return
        val dt = clock.dt()
        val now = System.nanoTime() / 1_000_000
        var moving = swap.step(dt, now)
        moving = fade.step(dt, now) || moving
        val fk = fade.value.coerceIn(0f, 1f)
        var open = 0f
        for (i in 0 until n) {
            moving = bloom[i].step(dt, now) || moving
            moving = hover[i].step(dt, now) || moving
            open = maxOf(open, bloom[i].value)
        }
        val o = open.coerceIn(0f, 1f) * fk
        scrim.color = Retro.withAlpha(Retro.BG, 0.55f * o)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrim)

        // The thumb's spot, and a faint arc through the bubbles.
        fill.color = Retro.withAlpha(Retro.INK, 0.22f * o)
        c.drawCircle(ax, ay, 10 * d * o, fill)
        if (n > 1) {
            rf.set(ax - radius, ay - radius, ax + radius, ay + radius)
            guide.color = Retro.withAlpha(Retro.INK, 0.08f * o)
            val start = Math.toDegrees(angles.first().toDouble()).toFloat()
            val sweep = Math.toDegrees((angles.last() - angles.first()).toDouble()).toFloat()
            c.drawArc(rf, start, sweep, false, guide)
        }

        var topMost = ay
        for (i in 0 until n) {
            val f = bloom[i].value
            if (f <= 0.01f || fk <= 0.01f) continue
            pos(i, p2)
            val x = p2[0]; val y = p2[1]
            topMost = minOf(topMost, y)
            val h = hover[i].value.coerceIn(0f, 1.3f)
            // Landing on a bubble squashes it a little, then it settles.
            val t = (now - landAt[i]) / 1000f
            val wobble = if (i == hot && t < 0.7f) (exp(-6.5f * t) * sin(30f * t) * 0.13f) else 0f
            val r = bubble * (0.55f + 0.45f * f.coerceIn(0f, 1.2f)) * (1f + 0.22f * h) * (1f + wobble) * (0.9f + 0.1f * fk)
            if (wobble != 0f) moving = true
            val a = actions[i]
            if (h > 0.02f) {
                fill.color = Retro.withAlpha(a.accent, 0.18f * h.coerceAtMost(1f))
                c.drawCircle(x, y, r * 1.9f, fill)
            }
            val fa = f.coerceIn(0f, 1f) * fk
            // Dark glass under the clear lens, so it reads over anything; the lens tints as you reach it.
            fill.color = Retro.CHIP
            fill.alpha = (255 * fa * 0.82f).toInt()
            c.drawCircle(x, y, r, fill)
            val lens = lenses[i]
            lens.tint = h.coerceIn(0f, 1f)
            lens.lit = h.coerceIn(0f, 1f)
            val faded = fa < 0.996f
            if (faded) c.saveLayerAlpha(x - r - d, y - r - d, x + r + d, y + r + d, (255 * fa).toInt())
            c.save()
            c.translate(x, y)
            c.scale(r / bubble, r / bubble)
            lens.draw(c)
            c.restore()
            if (faded) c.restore()
            ink.color = Retro.withAlpha(Retro.blend(Retro.INK, Lens.on(a.accent), h.coerceIn(0f, 1f)), fa)
            ink.strokeWidth = 2.1f * d
            Glyphs.draw(c, a.glyph, x, y, r * 0.85f, ink)

            // Hold-to-arm: after a short grace the ring fills, and the action runs when it's full.
            if (i == hot && a.armMs > 0 && !armedDone) {
                val held = now - armStart - 260L
                if (held > 0) {
                    val k = (held.toFloat() / a.armMs).coerceIn(0f, 1f)
                    armPaint.color = a.accent
                    rf.set(x - r - 6 * d, y - r - 6 * d, x + r + 6 * d, y + r + 6 * d)
                    c.drawArc(rf, -90f, 360f * k, false, armPaint)
                    if (k >= 1f) { armedDone = true; Buzz.buzz(this, Buzz.Kind.LONG); post { pick(i) } }
                }
                moving = true
            }
        }

        // The caption above the ring.
        val cy = (topMost - bubble * 1.6f - 34 * d).coerceAtLeast(96 * d)
        val k = swap.value.coerceIn(0f, 1f)
        val avail = width - 48 * d
        oldWords?.let { w ->
            if (k < 1f) {
                big.alpha = (255 * (1f - k) * o).toInt()
                val s = TextUtils.ellipsize(w, big, avail, TextUtils.TruncateAt.END).toString()
                c.drawText(s, width / 2f, cy - 7 * d * k, big)
            }
        }
        big.alpha = (255 * k * o).toInt()
        val s = TextUtils.ellipsize(words, big, avail, TextUtils.TruncateAt.END).toString()
        c.drawText(s, width / 2f, cy + 7 * d * (1f - k), big)
        hint.alpha = (255 * o).toInt()
        val sub = when {
            hot >= 0 && actions[hot].armMs > 0 -> "Keep holding"
            hot >= 0 -> "Let go to ${actions[hot].label.lowercase()}"
            else -> "Slide to one and let go"
        }
        c.drawText(sub, width / 2f, cy + 26 * d, hint)

        if (closing && fk < 0.02f) { post { remove() }; return }
        if (moving) postInvalidateOnAnimation() else clock.rest()
    }
}

/**
 * A hold on a view that opens a [ThumbRing] and keeps following the same finger, so you can slide
 * onto a bubble without lifting. A quick tap still works as a tap.
 */
object Hold {
    @SuppressLint("ClickableViewAccessibility")
    fun attach(v: View, open: (Float, Float) -> ThumbRing) {
        val slop = ViewConfiguration.get(v.context).scaledTouchSlop
        var ring: ThumbRing? = null
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        val fire = Runnable {
            v.parent?.requestDisallowInterceptTouchEvent(true)
            Motion.squeeze(v, 1f)
            Press.light(v, 0f, 0f, false)
            ring = open(lastX, lastY)
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ring = null
                    downX = e.rawX; downY = e.rawY; lastX = e.rawX; lastY = e.rawY
                    Motion.squeeze(v, 0.9f)
                    Press.light(v, e.x, e.y, true)
                    v.postDelayed(fire, Motion.HOLD_MS)
                }
                MotionEvent.ACTION_MOVE -> {
                    lastX = e.rawX; lastY = e.rawY
                    val r = ring
                    if (r != null) r.track(e.rawX, e.rawY, false)
                    else if (hypot(e.rawX - downX, e.rawY - downY) > slop) { v.removeCallbacks(fire); Motion.squeeze(v, 1f) }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(fire)
                    Press.light(v, e.x, e.y, false)
                    val r = ring
                    if (r != null) r.track(e.rawX, e.rawY, true)
                    else {
                        Motion.squeeze(v, 1f)
                        if (hypot(e.rawX - downX, e.rawY - downY) <= slop) v.performClick()
                    }
                    ring = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(fire)
                    Press.light(v, e.x, e.y, false)
                    Motion.squeeze(v, 1f)
                    ring = null
                }
            }
            true
        }
    }
}
