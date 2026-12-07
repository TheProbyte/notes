package com.theprobyte.notes

import android.graphics.RenderEffect
import android.graphics.Shader
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Notes' motion (Vault's), taken from Bloom so the two feel alike. Every moving thing uses one of these
 * springs; views step them each frame and redraw only while one is still moving.
 */
object Motion {
    /** Things opening out (the thumb ring, the dial turning). */
    fun bloom(v: Float = 0f) = Spring(v, 300f, 0.7f)
    /** A press going down and coming back. */
    fun press(v: Float = 0f) = Spring(v, 500f, 0.5f)
    /** Following the finger. */
    fun follow(v: Float = 0f) = Spring(v, 650f, 0.78f)
    /** The bubble under your thumb lifting (bouncy). */
    fun hover(v: Float = 0f) = Spring(v, 420f, 0.38f)
    /** Something arriving and settling. */
    fun arrive(v: Float = 0f) = Spring(v, 430f, 0.52f)
    /** Text changing: no overshoot. */
    fun text(v: Float = 0f) = Spring(v, 260f, 1f)
    /** A sheet rising into place: quick, with only a breath of overshoot. */
    fun sheet(v: Float = 0f) = Spring(v, 340f, 0.84f)
    /** Bubbles popping out under the thumb: quick, with a small bounce. */
    fun pop(v: Float = 0f) = Spring(v, 560f, 0.66f)
    /** Something going away: fast and straight, no bounce. */
    fun leave(v: Float = 0f) = Spring(v, 640f, 1f)
    /** Something landing back where it came from (the item page into its row): smooth, no bounce. */
    fun settle(v: Float = 0f) = Spring(v, 380f, 1f)
    /** How long a hold takes to count as a hold (the ring around your thumb). */
    /** Things coming in as a page opens: slower and softer than a sheet, settling without a bounce (as in Chime). */
    fun gentle(v: Float = 0f) = Spring(v, 150f, 0.94f)
    const val HOLD_MS = 300L

    /** The phone's animation speed (Developer options, or Remove animations in Accessibility): 0 means off. */
    val scale: Float get() = android.animation.ValueAnimator.getDurationScale()
    /** False when the phone asks for no animations: things then go straight to where they end up. */
    val on: Boolean get() = scale > 0f

    /** A spring being run frame by frame on a view; [cancel] stops it where it is. */
    class Runner { var cancelled = false; fun cancel() { cancelled = true } }

    /** Moves [s] toward its target every frame, handing each value to [frame], then [done] once it settles. */
    fun run(v: View, s: Spring, frame: (Float) -> Unit, done: () -> Unit = {}): Runner {
        val r = Runner()
        val clock = Clock()
        val tick = object : Runnable {
            override fun run() {
                if (r.cancelled) return
                val moving = s.step(clock.dt(), clock.nowMs)
                frame(s.value)
                if (moving) v.postOnAnimation(this) else done()
            }
        }
        v.postOnAnimation(tick)
        return r
    }

    /**
     * [v] leaves [parent]: rather than vanishing, it fades out where it was (on the parent's overlay, so
     * what moves up into its place isn't held back by it).
     */
    fun fadeAway(parent: android.view.ViewGroup, v: View) {
        if (!on || !parent.isAttachedToWindow || v.width == 0 || v.height == 0 || v.parent !== parent) { parent.removeView(v); return }
        parent.overlay.add(v)
        val s = leave(v.alpha)
        s.to(0f)
        run(parent, s, { k -> v.alpha = k.coerceIn(0f, 1f) }, { parent.overlay.remove(v); v.alpha = 1f })
    }

    private class Shown(var s: Spring) { var run: Runner? = null }
    private val showing = java.util.WeakHashMap<View, Shown>()

    /**
     * Shows or hides [v] on the house springs, carrying on from wherever it is: it rises [lift] into
     * place as it fades in, and sinks a little as it fades out, then is GONE. A quick show-hide-show
     * never jumps. [after] holds a showing back a moment, [quick] lets a hiding go fast (together: one
     * thing fading through to another, never both half there), and [grow] has it come in from a little smaller.
     */
    fun show(v: View, on: Boolean, lift: Float = 10f, after: Long = 0L, quick: Boolean = false, grow: Float = 0f) {
        val d = v.resources.displayMetrics.density
        val q = showing.getOrPut(v) { Shown(text(if (v.visibility == View.VISIBLE) v.alpha else 0f)) }
        q.run?.cancel()
        if (on && v.visibility != View.VISIBLE) q.s.snap(0f)
        // Going quickly: the same place and speed, on the leaving spring.
        if (!on && quick) q.s = leave(q.s.value).also { it.snap(q.s.value, q.s.speed) }
        else if (on && q.s.target != 1f) q.s = text(q.s.value).also { it.snap(q.s.value, q.s.speed) }
        if (on) v.visibility = View.VISIBLE
        // The page it's on draws the glass under its buttons: told each frame, or the glass keeps the old
        // buttons' outlines a few frames (a fading view alone doesn't redraw what's around it).
        val page = generateSequence(v.parent) { it.parent }.firstOrNull { it is Page } as? View
        val frame: (Float) -> Unit = { k ->
            val c = k.coerceIn(0f, 1f)
            // Going quickly, it's gone before the spring's last stretch (no faint outline under what comes in).
            v.alpha = if (!on && quick) ((c - 0.15f) / 0.85f).coerceAtLeast(0f) else c
            v.translationY = lift * d * (1f - c) * (if (on) 1f else 0.7f)
            if (grow > 0f) { val sc = 1f - grow * (1f - c); v.scaleX = sc; v.scaleY = sc }
            page?.invalidate()
        }
        if (!this.on) { q.s.snap(if (on) 1f else 0f); frame(q.s.value); if (!on) v.visibility = View.GONE; return }
        val clock = Clock()
        q.s.to(if (on) 1f else 0f, if (on) after else 0L, clock.nowMs)
        // Fading through, the row is drawn once into a layer and only that layer fades and moves.
        val layered = (quick || after > 0L || grow > 0f) && v is android.view.ViewGroup
        if (layered && v.layerType != View.LAYER_TYPE_HARDWARE) v.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        q.run = run(v, q.s, frame) {
            q.run = null
            if (layered) v.setLayerType(View.LAYER_TYPE_NONE, null)
            if (!on) v.visibility = View.GONE
        }
    }

    /** Words on their way out, and what they'll say once they're gone. */
    private class Telling(var change: (() -> Unit)?) { var run: Runner? = null }
    private val telling = java.util.WeakHashMap<View, Telling>()

    /**
     * Words changing in place ([change] sets them): they dip out quickly and come back as the new ones, rather
     * than popping. A change while one is under way just changes them: still on their way out, they come back
     * saying the newest; already coming back, they carry on from where they are.
     */
    fun retell(views: List<View>, change: () -> Unit) {
        val first = views.firstOrNull()
        if (first == null || !on || views.none { it.isShown }) {
            if (first != null) told(first, views)
            change()
            return
        }
        val t = telling[first]
        if (t != null) {
            // Still going out: both changes are made when they're gone, in the order they were asked for.
            val before = t.change
            if (before != null) t.change = { before(); change() } else change()
            return
        }
        for (v in views) v.animate().cancel()
        val now = Telling(change)
        telling[first] = now
        // Taken off the screen part way: the words are simply the new ones, in full.
        val gone = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { v.removeOnAttachStateChangeListener(this); told(v, views) }
        }
        first.addOnAttachStateChangeListener(gone)
        val s = leave(first.alpha)
        s.to(0f)
        now.run = run(first, s, { k -> for (v in views) v.alpha = k.coerceIn(0f, 1f) }) {
            now.change?.invoke()
            now.change = null
            val b = text(0f)
            b.to(1f)
            now.run = run(first, b, { k -> for (v in views) v.alpha = k.coerceIn(0f, 1f) }) {
                first.removeOnAttachStateChangeListener(gone)
                telling.remove(first)
            }
        }
    }

    /** Ends a [retell] under way on [first] at once: the words changed and showing in full. */
    private fun told(first: View, views: List<View>) {
        val t = telling.remove(first) ?: return
        t.run?.cancel()
        t.change?.invoke()
        t.change = null
        for (v in views) v.alpha = 1f
    }

    /** [v] shown or hidden at once, with what [show] remembers about it put right too (so the next show fades). */
    fun put(v: View, on: Boolean) {
        showing[v]?.let { q -> q.run?.cancel(); q.run = null; q.s.snap(if (on) 1f else 0f) }
        v.alpha = if (on) 1f else 0f
        v.translationY = 0f
        v.scaleX = 1f; v.scaleY = 1f
        if (v.layerType == View.LAYER_TYPE_HARDWARE) v.setLayerType(View.LAYER_TYPE_NONE, null)
        v.visibility = if (on) View.VISIBLE else View.GONE
    }

    /**
     * Frame timing for Canvas views: seconds since the last frame, kept sane after a pause, and
     * following the phone's animation speed, so springs slow down, speed up or land at once with it.
     */
    class Clock {
        private var last = 0L
        fun dt(): Float {
            val now = System.nanoTime()
            val dt = if (last == 0L) 1f / 60f else ((now - last) / 1e9f).coerceIn(0f, 0.05f)
            last = now
            val s = scale
            return if (s <= 0f) 1f else dt / s
        }
        fun rest() { last = 0L }
        val nowMs get() = System.nanoTime() / 1_000_000
    }

    /** [t] counts from [from] up (or down) to [to] on the text spring, written by [format]. */
    fun count(t: android.widget.TextView, from: Int, to: Int, format: (Int) -> String = { it.toString() }) {
        t.text = format(from)
        val s = text(from.toFloat())
        s.to(to.toFloat())
        var last = from
        run(t, s, { v ->
            val n = kotlin.math.round(v).toInt()
            if (n != last) { last = n; t.text = format(n) }
        }, { t.text = format(to) })
    }

    /**
     * A move that takes [ms] and eases in and out (smootherstep), 0 → 1: for things drawing themselves in, where a
     * spring's quick start shows. Stepped with a [Clock]'s dt, so it follows the phone's animation speed.
     */
    class Glide(private val ms: Float) {
        private var t = 1f
        private var wait = 0f
        fun start(delayMs: Long = 0L) { t = 0f; wait = delayMs / 1000f }
        fun end() { t = 1f; wait = 0f }
        val running get() = t < 1f
        /** True while it's still moving. */
        fun step(dt: Float): Boolean {
            if (t >= 1f) return false
            if (wait > 0f) { wait -= dt; return true }
            t = (t + dt * 1000f / ms).coerceAtMost(1f)
            return true
        }
        val value: Float get() = t * t * t * (t * (t * 6f - 15f) + 10f)
    }

    /** New content rises into place: each view comes up 24dp and fades in on the gentle spring, 46ms after the one before. */
    fun enter(views: List<View>, step: Long = 46L, startDelay: Long = 0L) {
        val now = System.nanoTime() / 1_000_000
        for ((i, v) in views.withIndex()) {
            val d = v.resources.displayMetrics.density
            v.alpha = 0f
            v.translationY = 24 * d
            val s = gentle(0f)
            s.to(1f, startDelay + i * step, now)
            run(v, s, { k ->
                v.alpha = (k * 1.25f).coerceIn(0f, 1f)
                v.translationY = 24 * d * (1f - k)
            })
        }
    }

    /**
     * Something comes or goes and what's around it moves: [change] runs, then each of [views] that moved
     * glides from where it was to where it is now (nothing jumps).
     */
    fun flip(views: List<View>, change: () -> Unit) {
        val at = IntArray(2)
        val before = HashMap<View, Int>()
        for (v in views) if (v.isAttachedToWindow && v.isShown) { v.getLocationInWindow(at); before[v] = at[1] - v.translationY.toInt() }
        change()
        if (!on || before.isEmpty()) return
        val root = before.keys.first().rootView
        root.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                for ((v, y0) in before) {
                    if (!v.isAttachedToWindow) continue
                    v.getLocationInWindow(at)
                    val dy = (y0 - (at[1] - v.translationY.toInt())).toFloat()
                    if (kotlin.math.abs(dy) < 1f) continue
                    val s = sheet(dy)
                    s.to(0f)
                    v.translationY = dy
                    run(v, s, { k -> v.translationY = k })
                }
                return true
            }
        })
    }

    private class Squeeze(val s: Spring) { var run: Runner? = null }
    private val squeezes = java.util.WeakHashMap<View, Squeeze>()

    /**
     * A press: [v] squeezes toward [to] (1 = let go) on the press spring, carrying on from wherever it
     * is, so quick taps never restart it, and it bounces back a touch when let go. [from] starts it
     * there first (a flash for something that's already showing).
     */
    fun squeeze(v: View, to: Float, from: Float = Float.NaN) {
        val q = squeezes.getOrPut(v) { Squeeze(press(v.scaleX)) }
        if (!from.isNaN()) q.s.snap(from)
        q.s.to(to)
        q.run?.cancel()
        q.run = run(v, q.s, { k -> v.scaleX = k; v.scaleY = k })
    }

    /** [v] at its full size at once (a card about to be carried into a note stops bouncing under the frost). */
    fun rest(v: View) {
        squeezes[v]?.let { q -> q.run?.cancel(); q.run = null; q.s.snap(1f) }
        v.scaleX = 1f; v.scaleY = 1f
    }

    /** Bloom's Develop, made quick: the view starts blurred and sharpens, as if the vault just opened. */
    fun develop(v: View, ms: Long = 700L) {
        val d = v.resources.displayMetrics.density
        val start = 24f * d
        val a = android.animation.ValueAnimator.ofFloat(1f, 0f)
        a.duration = ms
        a.interpolator = DecelerateInterpolator(1.6f)
        a.addUpdateListener {
            val f = it.animatedValue as Float
            val r = start * f
            v.setRenderEffect(if (r < 0.5f) null else RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
            v.alpha = 1f - 0.55f * f
        }
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) { v.setRenderEffect(null); v.alpha = 1f }
        })
        a.start()
    }

    /**
     * The screen under a glass page (the list under an item): blurred, dimmed and set back a little,
     * as much as [k] (0 = sharp and in place, 1 = all the way behind the glass).
     */
    fun frost(v: View, k: Float) {
        val d = v.resources.displayMetrics.density
        val q = k.coerceIn(0f, 1f)
        val r = 24 * d * q
        val was = frosted[v] ?: 0f
        // A screen blurs and dims itself from blurs it keeps (see [Screen.frost]); anything else is blurred here.
        if (v is Screen) v.frost = q
        else {
            // A new blur only when it changes: most frames of a screen sliding have none to set.
            if (q != was) v.setRenderEffect(if (r < 0.5f) null else RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
            v.alpha = 1f - 0.42f * q
        }
        if (q == 0f) frosted.remove(v) else frosted[v] = q
        val s = 1f - 0.04f * q
        v.scaleX = s
        v.scaleY = s
    }

    private val frosted = java.util.WeakHashMap<View, Float>()

    /** How frosted [v] is now (0 if it isn't). */
    fun frostOf(v: View): Float = frosted[v] ?: 0f

    private val blurNow = java.util.WeakHashMap<View, Float>()
    private val blurRun = java.util.WeakHashMap<View, android.animation.ValueAnimator>()

    /** A soft blur behind something opened on top (the thumb ring): it comes in quickly and clears quicker. */
    fun blurBehind(v: View, on: Boolean) {
        val d = v.resources.displayMetrics.density
        val from = blurNow[v] ?: 0f
        val to = if (on) 10 * d else 0f
        blurRun.remove(v)?.cancel()
        val a = android.animation.ValueAnimator.ofFloat(from, to)
        a.duration = if (on) 170L else 130L
        a.interpolator = DecelerateInterpolator(1.6f)
        a.addUpdateListener {
            val r = it.animatedValue as Float
            blurNow[v] = r
            v.setRenderEffect(if (r < 0.5f) null else RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
        }
        blurRun[v] = a
        a.start()
    }

    /** A little run of soft buzzes, one per thing appearing (Bloom's tickRise). */
    fun ripple(v: View, count: Int, gap: Long = 30L) {
        for (i in 0 until count) v.postDelayed({ Buzz.buzz(v, Buzz.Kind.SOFT) }, i * gap)
    }
}
