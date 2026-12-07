package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.TextPaint
import android.view.View
import android.view.WindowInsets
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.sin

/**
 * The light behind the board (see [Scene] for when it moves and when it doesn't).
 *
 * Everywhere but Reminders: 3 or 4 big soft pools of light in the colours of the notes on the board
 * right now, the commonest colour the biggest and brightest. They drift a little for a few seconds on
 * arriving, and glide to new colours once scrolling settles. A board with no coloured notes has the
 * hour's faint light instead: the sky's colour at this time of day, stars at night.
 *
 * In Reminders: a faint arc of the day to come across the top. The sun (or the moon) sits at now, a dot
 * waits on the arc for each reminder due in the next 24 hours, the next one brightest (and breathing
 * slowly once it's under an hour away), and overdue ones sit dim and brick behind the sun. It creeps
 * along once a minute.
 *
 * A locked note gives it nothing but its card's colour, which the board shows anyway; a locked note's
 * reminder is never on the arc.
 */
@SuppressLint("ViewConstructor")
class BoardScene(ctx: Context, screen: Screen) : Scene(ctx, screen) {
    /** A pool of light: where it rests (parts of the width and height), its colour gliding [from] one [to] the next, and how strong it is. */
    private class Pool(val ax: Float, val ay: Float) {
        var from = 0
        var to = 0
        val k = Motion.gentle(1f)
        val w = Motion.gentle(0f)
    }
    // All in the top half: the dock's glass meets the plain background.
    private val pools = arrayOf(Pool(0.12f, 0.05f), Pool(0.9f, 0.15f), Pool(0.26f, 0.34f), Pool(0.94f, 0.44f))
    /** The hour's light, there when no note on the board has a colour. */
    private val plain = Motion.gentle(1f)
    /** 0 the pools, 1 the day's arc. */
    private val arcK = Motion.text(0f)
    private var arcOn = false
    private var hour = 12f
    private var inset = 0

    // The arc: where things sit along it (0 its left end, 1 its right).
    private val arc = Path()
    private var arcFor = 0L
    private val dueU = FloatArray(MAX_DUE)
    private var dueN = 0
    private var nextU = -1f
    private var nextSoon = false
    private var overdueN = 0
    private val tickU = FloatArray(4)
    private val tickHour = IntArray(4)
    private var h24 = false
    private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.body; textSize = 10.5f * d; textAlign = Paint.Align.CENTER; fontFeatureSettings = "tnum"
    }
    private val best = IntArray(pools.size)
    private val cal = Calendar.getInstance()
    /** For screenshots: the hour it's taken to be (the sun, the tone, the stars), rather than now's. */
    var demoHour = -1f
        set(v) { field = v; go() }

    override val busy: Boolean get() = arcOn && nextSoon
    override val busyPace: Int get() = 3

    /**
     * The colours on the board right now: [weights] says how much of each (by its place in
     * [NoteColor.ALL]) is on or near the screen. The 4 commonest each keep or take a pool.
     */
    fun light(weights: FloatArray) {
        var top = 0f
        for (i in best.indices) best[i] = 0
        for (slot in best.indices) {
            var pick = 0
            var most = 0f
            for (c in 1 until weights.size) {
                if (weights[c] <= most) continue
                var taken = false
                for (s in 0 until slot) if (best[s] == c) taken = true
                if (!taken) { pick = c; most = weights[c] }
            }
            best[slot] = pick
            if (slot == 0) top = most
        }
        var changed = false
        // A colour already lit stays in its pool; the others take the pools left over.
        for (p in pools) {
            var keeps = false
            for (s in best.indices) {
                val c = best[s]
                if (c != 0 && NoteColor.ALL[c] == p.to && p.w.target > 0f) {
                    val want = 0.4f + 0.6f * weights[c] / top
                    if (kotlin.math.abs(p.w.target - want) > 0.02f) { p.w.to(want); changed = true }
                    best[s] = 0
                    keeps = true
                    break
                }
            }
            if (!keeps) p.w.to(-1f)
        }
        for (p in pools) {
            if (p.w.target >= 0f) continue
            var c = 0
            for (s in best.indices) if (best[s] != 0) { c = best[s]; best[s] = 0; break }
            if (c == 0) { if (p.w.value > 0.01f) changed = true; p.w.to(0f); continue }
            val tone = NoteColor.ALL[c]
            if (p.w.value <= 0.01f) { p.from = 0; p.to = tone; p.k.snap(1f) }
            else { p.from = p.to; p.to = tone; p.k.snap(0f); p.k.to(1f) }
            p.w.to(0.4f + 0.6f * weights[c] / top)
            changed = true
        }
        val none = if (top <= 0f) 1f else 0f
        if (plain.target != none) { plain.to(none); changed = true }
        if (changed) { if (onTop) wake(2600L) else go() }
    }

    /** Reminders is the place showing (or not): the pools give way to the day's arc. */
    fun reminders(on: Boolean) {
        if (arcOn == on) return
        arcOn = on
        arcK.to(if (on) 1f else 0f)
        removeCallbacks(minute)
        if (on && isAttachedToWindow) postDelayed(minute, 60_000L)
        wake(3000L)
    }

    /** Reminders changed (one made, ticked off, put off): the dots are where they are now. */
    fun changed() { if (arcOn) go() }

    // The sun and the dots creep along once a minute (only while the board is on top).
    private val minute = object : Runnable {
        override fun run() {
            if (onTop) go()
            if (arcOn) postDelayed(this, 60_000L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (arcOn) postDelayed(minute, 60_000L)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(minute)
        super.onDetachedFromWindow()
    }

    override fun look() {
        val now = System.currentTimeMillis()
        cal.timeInMillis = now
        hour = if (demoHour >= 0f) demoHour else cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60f
        inset = rootWindowInsets?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0
        if (!arcOn) return
        h24 = android.text.format.DateFormat.is24HourFormat(context)
        dueN = 0; overdueN = 0; nextSoon = false; nextU = -1f
        var next = Long.MAX_VALUE
        for (n in Store.all()) {
            // Nothing of a locked note shows here, not even when.
            if (n.locked || n.inTrash || n.remindAt <= 0L) continue
            if (Reminders.overdue(n, now)) { if (overdueN < MAX_PAST) overdueN++; continue }
            val at = n.remindAt
            if (at <= now || at > now + DAY) continue
            if (dueN < MAX_DUE) dueU[dueN++] = along(at - now)
            if (at < next) next = at
        }
        if (next != Long.MAX_VALUE) { nextU = along(next - now); nextSoon = next - now < 3_600_000L }
        // The 6-hourly marks along it: midnight, 6 am, noon, 6 pm.
        val h = cal.get(Calendar.HOUR_OF_DAY)
        val into = (h % 6) * 3_600_000L + cal.get(Calendar.MINUTE) * 60_000L + cal.get(Calendar.SECOND) * 1000L
        for (i in 0 until 4) {
            tickU[i] = along((i + 1) * 6 * 3_600_000L - into)
            tickHour[i] = ((h / 6 + i + 1) * 6) % 24
        }
    }

    /** Where along the arc something [ms] from now sits: now is at [NOW], 24 hours on at its right end. */
    private fun along(ms: Long): Float = NOW + (1f - NOW) * (ms.toFloat() / DAY)

    override fun step(dt: Float, nowMs: Long): Boolean {
        var moving = arcK.step(dt, nowMs)
        if (plain.step(dt, nowMs)) moving = true
        for (p in pools) {
            if (p.k.step(dt, nowMs)) moving = true
            if (p.w.step(dt, nowMs)) moving = true
        }
        return moving
    }

    override fun paint(c: Canvas, t: Float, a: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val k = arcK.value.coerceIn(0f, 1f)
        val lamp = a * (1f - k)
        if (lamp > 0.004f) {
            val p = plain.value.coerceIn(0f, 1f)
            if (p > 0.004f) hourLight(c, w, h, t, lamp * p)
            for (i in pools.indices) {
                val pool = pools[i]
                val s = pool.w.value.coerceIn(0f, 1f)
                if (s <= 0.004f || pool.to == 0) continue
                val x = pool.ax * w + 16 * d * sin(t * 0.23f + i * 1.7f)
                val y = inset + pool.ay * h + 12 * d * sin(t * 0.19f + i * 2.3f)
                val r = w * (0.4f + 0.26f * s) * (1f + 0.035f * sin(t * 0.31f + i))
                val light = lamp * (0.05f + 0.07f * s) * s.coerceAtMost(0.4f) / 0.4f
                val q = pool.k.value.coerceIn(0f, 1f)
                if (pool.from != 0 && q < 0.996f) {
                    sky.soft(c, x, y, r, pool.from, light * (1f - q))
                    sky.soft(c, x, y, r, pool.to, light * q)
                } else sky.soft(c, x, y, r, pool.to, light)
            }
        }
        if (k > 0.004f) day(c, w, h, t, a * k)
    }

    /** No colours to light the board: the sky's own colour at this hour, faintly, and stars once it's dark. */
    private fun hourLight(c: Canvas, w: Float, h: Float, t: Float, a: Float) {
        val tone = Sky.hourTone(hour)
        sky.wash(c, w, h, tone, 0.26f * a, 0.5f)
        sky.soft(c, w * 0.86f, inset + h * 0.05f, w * 0.62f, tone, 0.07f * a)
        val dark = Sky.dark(hour)
        if (dark > 0f) sky.stars(c, w, h, t, a * dark * 0.55f, 30, 0.3f)
    }

    private fun day(c: Canvas, w: Float, h: Float, t: Float, a: Float) {
        val tone = Sky.hourTone(hour)
        val dark = Sky.dark(hour)
        sky.wash(c, w, h, tone, 0.24f * a, 0.46f)
        if (dark > 0f) sky.stars(c, w, h, t, a * dark * 0.5f, 28, 0.3f)
        val left = 26 * d
        val span = w - 52 * d
        // Clear of the place's name under it.
        val base = inset + 92 * d
        val rise = 56 * d
        val key = width.toLong() * 100000L + inset
        if (key != arcFor) {
            arcFor = key
            arc.reset()
            for (i in 0..48) {
                val u = i / 48f
                val x = left + span * u
                val y = base - rise * sin(PI.toFloat() * u)
                if (i == 0) arc.moveTo(x, y) else arc.lineTo(x, y)
            }
        }
        sky.trace(c, arc, Retro.INK, 0.13f * a)
        // The hours along it, quietly.
        words.color = Retro.withAlpha(Retro.FAINT, 0.8f * a)
        for (i in 0 until 4) {
            val u = tickU[i]
            if (u < NOW + 0.06f || u > 0.97f) continue
            val x = left + span * u
            val y = base - rise * sin(PI.toFloat() * u)
            sky.spark(c, x, y, 1.4f * d, Retro.INK, 0.3f * a)
            c.drawText(hourName(tickHour[i]), x, y + 18 * d, words)
        }
        // Overdue: behind the sun, dim.
        for (i in 0 until overdueN) {
            val u = (NOW - 0.034f * (i + 1)).coerceAtLeast(0f)
            sky.spark(c, left + span * u, base - rise * sin(PI.toFloat() * u), 3f * d, Reminders.PAST, 0.5f * a)
        }
        // What's due in the next 24 hours, the next one brightest.
        for (i in 0 until dueN) {
            val u = dueU[i]
            if (u == nextU) continue
            sky.spark(c, left + span * u, base - rise * sin(PI.toFloat() * u), 3f * d, Retro.MUSTARD, 0.5f * a)
        }
        if (nextU >= 0f) {
            val breath = if (nextSoon) 0.78f + 0.22f * sin(t * 1.15f) else 1f
            sky.spark(c, left + span * nextU, base - rise * sin(PI.toFloat() * nextU), 4.4f * d, Retro.MUSTARD, 0.95f * a * breath, 5f + (if (nextSoon) 1.6f * breath else 0f))
        }
        val sx = left + span * NOW
        val sy = base - rise * sin(PI.toFloat() * NOW)
        if (dark < 0.5f) sky.sun(c, sx, sy, 8.5f * d, Sky.sunTone(hour), a) else sky.moon(c, sx, sy, a, 0.62f)
    }

    private fun hourName(h: Int): String = if (h24) H24[h / 6] else H12[h / 6]

    companion object {
        private const val DAY = 86_400_000L
        private const val MAX_DUE = 12
        private const val MAX_PAST = 3
        /** Where now is along the arc. */
        private const val NOW = 0.13f
        private val H12 = arrayOf("midnight", "6 am", "noon", "6 pm")
        private val H24 = arrayOf("00:00", "06:00", "12:00", "18:00")
    }
}

/**
 * The room listening: while a note records, or one of its voice notes plays, rings go out across the page
 * from the record button or from the voice note, at the pace and strength of the sound itself (the
 * loudness [Voice] already measures for its waveform). Warm while recording; teal and gentler while
 * playing. It's live only while there's sound: paused, stopped or finished, the rings ease down to
 * nothing and it stops drawing. [from] is where the sound is on this screen, or null when it isn't here.
 */
@SuppressLint("ViewConstructor")
class VoiceScene(ctx: Context, screen: Screen, private val from: () -> View?) : Scene(ctx, screen) {
    /** How much there is to see: 1 while there's sound, easing to 0 after. */
    private val presence = Motion.gentle(0f)
    /** The loudness, smoothed (it's measured in steps). */
    private val level = Motion.gentle(0f)
    /** 0 recording, 1 playing. */
    private val teal = Motion.text(0f)
    /** Where the rings are on their way out: carried on at the speed of the moment, so a change of pace never jumps. */
    private var phase = 0.12f
    private var sounding = false
    private var source: View? = null
    private val at = IntArray(2)
    private val me = IntArray(2)
    private var x = 0f
    private var y = 0f
    private var state = 0
    /** For screenshots: a loudness (0 to 1) as if recording, or as if playing ([demoPlaying]); below 0, the real thing. */
    var demoLevel = -1f
    var demoPlaying = false
    var demoSource: View? = null

    override val lookEvery: Long get() = 80L
    override val busy: Boolean get() = sounding

    init { present() }

    // Sound starting or stopping wakes it (Voice tells often while playing: only a change counts).
    private val heard: () -> Unit = {
        val s = (if (Voice.recording) 1 else 0) + (if (Voice.paused) 2 else 0) + (if (Voice.playing != null) 4 else 0)
        if (s != state) { state = s; go() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Voice.listen(heard)
        Voice.listenRecording(heard)
    }

    override fun onDetachedFromWindow() {
        Voice.unlisten(heard)
        Voice.unlistenRecording(heard)
        super.onDetachedFromWindow()
    }

    /** For screenshots: the rings as they'd be at [lv], recording or [playing]. */
    fun demo(lv: Float, playing: Boolean) { demoLevel = lv; demoPlaying = playing; go() }

    override fun look() {
        val demo = demoLevel >= 0f
        val rec = Voice.recording && !Voice.paused
        val playing = if (demo) demoPlaying else !rec && Voice.playing != null
        val v = if (demo) demoSource else if (rec || playing) from() else null
        if (v != null) source = v
        sounding = v != null
        presence.to(if (sounding) 1f else 0f)
        level.to(if (!sounding) 0f else if (demo) demoLevel else if (rec) Voice.level else Voice.playLevel())
        if (sounding) teal.to(if (playing) 1f else 0f)
    }

    override fun step(dt: Float, nowMs: Long): Boolean {
        var moving = presence.step(dt, nowMs)
        if (level.step(dt, nowMs)) moving = true
        if (teal.step(dt, nowMs)) moving = true
        val p = presence.value.coerceIn(0f, 1f)
        // Slower than Chime's stopwatch, and slower still while playing.
        if (Motion.on) phase = (phase + dt.coerceAtMost(0.1f) * p * (0.028f + 0.085f * level.value.coerceIn(0f, 1f)) * (1f - 0.3f * teal.value.coerceIn(0f, 1f))) % 1f
        return moving
    }

    override fun paint(c: Canvas, t: Float, a: Float) {
        val p = presence.value.coerceIn(0f, 1f)
        if (p <= 0.004f) return
        val v = source
        if (v != null && v.isAttachedToWindow && v.width > 0) {
            v.getLocationInWindow(at); getLocationInWindow(me)
            x = at[0] - me[0] + v.width / 2f
            y = at[1] - me[1] + v.height / 2f
        }
        val k = teal.value.coerceIn(0f, 1f)
        val lv = level.value.coerceIn(0f, 1f)
        val toneA = Retro.blend(Retro.MUSTARD, Retro.TEAL, k)
        val toneB = Retro.blend(Retro.ORANGE, Retro.blend(Retro.TEAL, Retro.INK, 0.35f), k)
        val soft = a * p * (1f - 0.3f * k)
        sky.soft(c, x, y, 230 * d, toneA, (0.03f + 0.05f * lv) * soft)
        sky.rings(c, x, y, 30 * d, maxOf(width, height) * 0.85f, phase, 5, toneA, toneB, (0.07f + 0.15f * lv) * soft)
    }
}
