package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.sin

/**
 * The things a quiet, living background is drawn with, after Chime's skies: a wash of light from the top,
 * soft pools of light, stars, the sun and the moon, rings going out from something. Nothing here knows
 * what page it's on, so the house's other apps can use the same file. Paints, paths and gradients are
 * made once and kept; where a thing is comes from the time and a steady [hash], so nothing is stored
 * and nothing is made while it draws.
 */
class Sky(private val d: Float) {
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    // Two washes kept, so two lights crossing each other make nothing new each frame.
    private val topFor = IntArray(2)
    private val topH = FloatArray(2)
    private val top = arrayOf(Paint(), Paint())
    private var topNext = 0

    /** A wash of [color] from the top of a [w] by [h] page, gone by [reach] of the way down. */
    fun wash(c: Canvas, w: Float, h: Float, color: Int, a: Float, reach: Float = 0.62f) {
        if (a <= 0.003f) return
        val end = h * reach
        var i = if (topFor[0] == color && topH[0] == end) 0 else if (topFor[1] == color && topH[1] == end) 1 else -1
        if (i < 0) {
            i = topNext; topNext = 1 - topNext
            topFor[i] = color; topH[i] = end
            top[i].shader = LinearGradient(0f, 0f, 0f, end, color or 0xFF000000.toInt(), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
        top[i].alpha = (255 * a.coerceIn(0f, 1f)).toInt()
        c.drawRect(0f, 0f, w, end, top[i])
    }

    private val softGlow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val softShaders = HashMap<Int, RadialGradient>()
    private val softAt = Matrix()

    /** A glow fading smoothly out from [x], [y] to nothing at [r] (a gradient per colour, made once and placed). */
    fun soft(c: Canvas, x: Float, y: Float, r: Float, color: Int, a: Float) {
        if (a <= 0.003f || r <= 0f) return
        val solid = color or 0xFF000000.toInt()
        var sh = softShaders[solid]
        if (sh == null) {
            if (softShaders.size > 24) softShaders.clear()
            sh = RadialGradient(0f, 0f, 1f, intArrayOf(solid, Retro.withAlpha(solid, 0.45f), Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            softShaders[solid] = sh
        }
        softAt.setScale(r, r)
        softAt.postTranslate(x, y)
        sh.setLocalMatrix(softAt)
        softGlow.shader = sh
        softGlow.alpha = (255 * (a * 1.3f).coerceIn(0f, 1f)).toInt()
        c.drawCircle(x, y, r, softGlow)
    }

    /** [n] stars over the top [reach] of the page, each twinkling at its own pace as [t] goes by. */
    fun stars(c: Canvas, w: Float, h: Float, t: Float, a: Float, n: Int, reach: Float) {
        if (a <= 0.003f) return
        for (i in 0 until n) {
            val x = hash(i, 1) * w
            val y = hash(i, 2) * h * reach
            val tw = 0.5f + 0.5f * sin(t * (0.6f + 1.8f * hash(i, 3)) + hash(i, 4) * 6.28f)
            val far = 1f - y / (h * reach) * 0.6f
            dot.color = Retro.withAlpha(Retro.INK, a * far * (0.18f + 0.62f * tw))
            c.drawCircle(x, y, (0.7f + 1.1f * hash(i, 5)) * d, dot)
        }
    }

    private val moonLit = Path()
    private val moonBite = Path()
    private var moonAt = Float.NaN

    /** The moon at [x], [y], [k] times its usual size: a lit crescent, its dark side only just there. */
    fun moon(c: Canvas, x: Float, y: Float, a: Float, k: Float = 1f) {
        if (a <= 0.003f) return
        val r = 17 * d * k
        soft(c, x, y, 90 * d * k, MOONLIGHT, 0.1f * a)
        // The dark side as earthshine, so what's behind shows through it: never a hole.
        dot.color = Retro.withAlpha(MOON, 0.06f * a)
        c.drawCircle(x, y, r, dot)
        // The lit crescent: the disc with its shadow cut away (made again only when the moon moves).
        val at = x * 31f + y * 7f + r
        if (at != moonAt) {
            moonAt = at
            moonLit.reset(); moonBite.reset()
            moonLit.addCircle(x, y, r, Path.Direction.CW)
            moonBite.addCircle(x + r * 0.47f, y - r * 0.3f, r * 0.86f, Path.Direction.CW)
            moonLit.op(moonBite, Path.Op.DIFFERENCE)
        }
        dot.color = Retro.withAlpha(MOON, 0.9f * a)
        c.drawPath(moonLit, dot)
    }

    /** The sun at [x], [y]: a warm disc of radius [r] with a halo. */
    fun sun(c: Canvas, x: Float, y: Float, r: Float, color: Int, a: Float) {
        if (a <= 0.003f) return
        soft(c, x, y, r * 6.4f, color, 0.16f * a)
        dot.color = Retro.withAlpha(Retro.blend(color, Color.WHITE, 0.3f), 0.9f * a)
        c.drawCircle(x, y, r, dot)
    }

    /** A small light at [x], [y] (a thing due, a mote): a dot of radius [r] with a faint halo [halo] times as wide. */
    fun spark(c: Canvas, x: Float, y: Float, r: Float, color: Int, a: Float, halo: Float = 0f) {
        if (a <= 0.003f) return
        if (halo > 0f) soft(c, x, y, r * halo, color, 0.22f * a)
        dot.color = Retro.withAlpha(color, a)
        c.drawCircle(x, y, r, dot)
    }

    /**
     * [n] rings going out from [x], [y]: each starts at [from] and is gone by [far] further out, [phase]
     * (carried on by whoever draws, at the speed of the moment) saying how far along they all are. They
     * take [toneA] and [toneB] in turn.
     */
    fun rings(c: Canvas, x: Float, y: Float, from: Float, far: Float, phase: Float, n: Int, toneA: Int, toneB: Int, a: Float, width: Float = 1.4f) {
        if (a <= 0.003f) return
        line.strokeWidth = width * d
        for (i in 0 until n) {
            val q = (phase + i / n.toFloat()) % 1f
            val fade = (1f - q) * (1f - q)
            line.color = Retro.withAlpha(if (i % 2 == 0) toneA else toneB, a * fade)
            c.drawCircle(x, y, from + q * far, line)
        }
    }

    /** A line along [path] (an arc across the page, say). */
    fun trace(c: Canvas, path: Path, color: Int, a: Float, width: Float = 1.2f) {
        if (a <= 0.003f) return
        line.strokeWidth = width * d
        line.color = Retro.withAlpha(color, a)
        c.drawPath(path, line)
    }

    companion object {
        val NIGHT = Color.parseColor("#2A2F6E")
        val DAWN = Color.parseColor("#D9725C")
        val NOON = Color.parseColor("#3C8DB5")
        val DUSK = Color.parseColor("#B4558A")
        val MOON = Color.parseColor("#F4EBD8")
        val MOONLIGHT = Color.parseColor("#9FB4E8")
        val SUN_LOW = Color.parseColor("#F08A4B")
        val SUN_HIGH = Color.parseColor("#F6C453")

        /** The colour of the sky at hour [h] (0 to 24): night's blue, dawn's rose, a clear day, dusk. */
        fun hourTone(h: Float): Int = when {
            h < 4.5f -> NIGHT
            h < 6.5f -> Retro.blend(NIGHT, DAWN, (h - 4.5f) / 2f)
            h < 9f -> Retro.blend(DAWN, NOON, (h - 6.5f) / 2.5f)
            h < 16.5f -> NOON
            h < 19f -> Retro.blend(NOON, DUSK, (h - 16.5f) / 2.5f)
            h < 21.5f -> Retro.blend(DUSK, NIGHT, (h - 19f) / 2.5f)
            else -> NIGHT
        }

        /** How dark it is at hour [h]: 0 by day, 1 at night, easing between over dawn and dusk. */
        fun dark(h: Float): Float = when { h < 5f || h > 21f -> 1f; h < 7f -> (7f - h) / 2f; h > 19f -> (h - 19f) / 2f; else -> 0f }

        /** The sun's own colour at hour [h]: orange low in the sky, gold at noon. */
        fun sunTone(h: Float): Int = Retro.blend(SUN_LOW, SUN_HIGH, sin(Math.PI.toFloat() * ((h - 6f) / 12f).coerceIn(0f, 1f)))

        /** A steady 0..1 for particle [i]'s [salt]th property: the same every frame, so nothing is stored. */
        fun hash(i: Int, salt: Int): Float {
            var x = i * 374761393 + salt * 668265263
            x = (x xor (x ushr 13)) * 1274126177
            x = x xor (x ushr 16)
            return (x and 0xFFFFFF) / 16777216f
        }
    }
}

/**
 * A living background behind a screen's page: the machinery only, as in Chime's skies, with what's
 * drawn left to whoever extends it ([paint], with a [Sky] to draw with). It's the screen's first child,
 * so cards and words scroll over it.
 *
 * It keeps itself quiet. It moves only while its screen is on top, in view and sharp (a glass page
 * over the screen frosts it: the background stops there and then, so the frost is never made again
 * for it), and only if the phone allows animation. It idles: woken ([wake]) it drifts for a few
 * seconds and eases to still, unless something is honestly live ([busy]). It's drawn into a
 * RenderNode, and nothing is made while it draws.
 */
@SuppressLint("ViewConstructor")
abstract class Scene(ctx: Context, private val screen: Screen) : View(ctx) {
    protected val d = resources.displayMetrics.density
    protected val sky = Sky(d)
    private val clock = Motion.Clock()
    /** The whole background, fading in the first time its screen opens. */
    private val shown = Motion.bloom(0f)
    /** How lively it is (0 still, 1 drifting), easing between the two so it never stops dead. */
    private val live = Motion.gentle(0f)
    private var awakeUntil = 0L
    /** Seconds of lively time gone by: what drifting things are placed by, so easing to still never jumps. */
    private var drift = 0f
    private var lookedAt = 0L
    private val node = RenderNode("scene")
    /** Set, panels on this screen that don't scroll show this background through themselves, blurred ([Frost]). */
    var frosts = false
    private var frost: Frost? = null

    /** What it shows is looked at again this often (not every frame): the time, what's due, what's playing. */
    protected open val lookEvery: Long get() = 1000L
    /** Looks at whatever it shows. */
    protected open fun look() {}
    /** Carries its own springs on by [dt]; true while any of them still moves. */
    protected open fun step(dt: Float, nowMs: Long): Boolean = false
    /** Something honestly live is going on (a recording, a breath on what's next): it keeps moving. */
    protected open val busy: Boolean get() = false
    /** With only that live thing moving, it draws every this many frames (a slow breath needs few). */
    protected open val busyPace: Int get() = 1
    /** Draws it all at strength [a], with [t] seconds of lively time gone by. */
    protected abstract fun paint(c: Canvas, t: Float, a: Float)

    /** Its screen is on top and in view. */
    protected val onTop: Boolean get() = isShown && screen.host.top() === screen

    /** The screen opens: it fades in and drifts a little while. */
    fun start() {
        if (!Motion.on) shown.snap(1f) else { shown.snap(0f); shown.to(1f) }
        lookedAt = 0L
        wake()
    }

    /** For a background that brings itself in and out (rings only while there's sound): no fade of the whole, no drift on opening. */
    protected fun present() { shown.snap(1f) }

    /** Something changed, or the page arrived: it moves for [ms], then eases to still. */
    fun wake(ms: Long = 5000L) {
        awakeUntil = SystemClock.uptimeMillis() + ms
        go()
    }

    /** Draws again (and carries on, if anything is moving): the screen is back on top, or what it shows changed. */
    fun go() {
        clock.rest()
        lookedAt = 0L
        removeCallbacks(again)
        if (screen.frost > 0f) postDelayed(again, 160L) else invalidate()
    }

    // Every other frame on a fast screen: nothing here needs more than 60 a second.
    private var pace = 1
    private var every = 1
    private val skipper = object : Runnable {
        var n = 0
        override fun run() { if (++n >= every) { n = 0; invalidate() } else postOnAnimation(this) }
    }
    // Frosted behind a glass page that's opening or closing: it waits till its screen is sharp again, so the
    // frost is never made afresh for it. (Covered for good, it just stops: [go] starts it when the screen is back.)
    private val again = object : Runnable {
        override fun run() { if (screen.frost > 0f) { if (onTop) postDelayed(this, 160L) } else invalidate() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        pace = if ((display?.refreshRate ?: 60f) > 90f) 2 else 1
        if (frosts) frost = Frost(this).also { Frost.add(it) }
    }

    override fun onDetachedFromWindow() {
        frost?.let { Frost.remove(it) }
        frost = null
        removeCallbacks(skipper); removeCallbacks(again)
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        if (width == 0) return
        val up = SystemClock.uptimeMillis()
        if (up - lookedAt >= lookEvery) { lookedAt = up; look() }
        val dt = clock.dt()
        val nowMs = clock.nowMs
        val awake = Motion.on && (up < awakeUntil || busy)
        live.to(if (awake) 1f else 0f)
        var moving = live.step(dt, nowMs)
        if (shown.step(dt, nowMs)) moving = true
        if (step(dt, nowMs)) moving = true
        if (Motion.on) drift = (drift + dt.coerceAtMost(0.1f) * live.value.coerceIn(0f, 1f)) % 100000f
        val a = shown.value.coerceIn(0f, 1f)
        if (c.isHardwareAccelerated) {
            node.setPosition(0, 0, width, height)
            val rc = node.beginRecording()
            paint(rc, drift, a)
            node.endRecording()
            c.drawRenderNode(node)
            frost?.update(node)
        } else paint(c, drift, a)
        removeCallbacks(again)
        if (!Motion.on || !(awake || moving) || !onTop) { clock.rest(); return }
        if (screen.frost > 0f) { clock.rest(); postDelayed(again, 160L); return }
        every = pace * (if (!moving && up >= awakeUntil) busyPace.coerceAtLeast(1) else 1)
        if (every <= 1) postInvalidateOnAnimation() else { removeCallbacks(skipper); postOnAnimation(skipper) }
    }
}
