package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Bloom's bottom pill: "Moved to Trash    Undo", or a short note like "Copied · clears in 60 s". It
 * floats just above the dock, never over its buttons, and can be flicked away sideways or down.
 */
@SuppressLint("ViewConstructor")
class UndoPill(ctx: Context) : TextView(ctx) {

    private val d = resources.displayMetrics.density
    private var onUndo: (() -> Unit)? = null
    private val hideLater = Runnable { dismiss() }
    // A thin line along the bottom drains away as the time to undo runs out.
    private var drainFrom = 0L
    private var drainMs = 0L
    private var drainHeld = false
    private val drainPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { strokeCap = android.graphics.Paint.Cap.ROUND }

    /** Goes in [ms], the line draining until then. */
    private fun hideIn(ms: Long) {
        removeCallbacks(hideLater)
        postDelayed(hideLater, ms)
        drainFrom = android.os.SystemClock.uptimeMillis()
        drainMs = ms
        drainHeld = false
        invalidate()
    }

    override fun onDraw(c: android.graphics.Canvas) {
        super.onDraw(c)
        if (progressK >= 0f) {
            // Something under way: a faint track, filled as far as it's got.
            val inset = 22 * d
            val y = height - 3.5f * d
            drainPaint.strokeWidth = 2f * d
            drainPaint.color = Retro.withAlpha(Retro.INK, 0.12f)
            c.drawLine(inset, y, width - inset, y, drainPaint)
            drainPaint.color = Retro.TEAL
            c.drawLine(inset, y, inset + (width - 2 * inset) * progressShown.value.coerceIn(0f, 1f), y, drainPaint)
            return
        }
        if (onUndo == null || drainMs <= 0L) return
        val k = if (drainHeld) 1f else (1f - (android.os.SystemClock.uptimeMillis() - drainFrom).toFloat() / drainMs).coerceIn(0f, 1f)
        if (k <= 0f) return
        val inset = 22 * d
        val y = height - 3.5f * d
        val w = (width - 2 * inset) * k
        drainPaint.strokeWidth = 2f * d
        drainPaint.color = Retro.withAlpha(Retro.MUSTARD, 0.55f)
        c.drawLine(width / 2f - w / 2f, y, width / 2f + w / 2f, y, drainPaint)
        // The line moves less than a pixel a frame: about 30 redraws a second is plenty (not every frame for 5 seconds).
        if (!drainHeld) postInvalidateDelayed(32L)
    }

    /** The keyboard or gesture bar at the bottom: sit above it. */
    var bottomInset = 0
        set(v) { field = v; reposition() }
    /** How tall the dock on screen is now: the pill floats above it. */
    var lift: () -> Int = { 0 }

    init {
        typeface = Fonts.bodyMedium
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(Retro.INK)
        gravity = Gravity.CENTER
        isSingleLine = true
        setPadding((22 * d).toInt(), (13 * d).toInt(), (22 * d).toInt(), (13 * d).toInt())
        // Glass over a near-solid backing, so a card behind it never shows through its words.
        background = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.GradientDrawable().apply { cornerRadius = 40f * d; setColor(Retro.withAlpha(Retro.BG, 0.9f)) },
            Glass(40f * d, d, null, Glass.Depth.FLOAT)))
        elevation = 10f * d
        visibility = GONE
        setOnClickListener {
            val cb = onUndo ?: return@setOnClickListener
            onUndo = null
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            cb()
            dismiss()
        }
    }

    private var progressK = -1f
    private var progressAway = false
    private val progressShown = Motion.settle(0f)
    private var progressRun: Motion.Runner? = null

    /**
     * Something under way (bringing in 50 PDFs): [message] and a line along the bottom that fills to [k],
     * 0 to 1, gliding there. It stays up until something else is shown; an undo on show isn't covered.
     */
    fun progress(message: String, k: Float) {
        if (onUndo != null && visibility == VISIBLE) return
        // Flicked away: it carries on quietly, and says when it's done.
        if (progressAway) return
        val fresh = progressK < 0f || visibility != VISIBLE
        progressK = k.coerceIn(0f, 1f)
        if (fresh) { progressShown.snap(progressK); appear(message, 60 * 60_000L) }
        else { text = message; reposition(); removeCallbacks(hideLater); postDelayed(hideLater, 60 * 60_000L) }
        progressShown.to(progressK)
        progressRun?.cancel()
        progressRun = Motion.run(this, progressShown, { invalidate() }, { progressRun = null })
    }

    fun show(message: String, action: String = "Undo", color: Int = Retro.MUSTARD, forMs: Long = HIDE_MS, undo: () -> Unit) {
        progressK = -1f
        progressAway = false
        onUndo = undo
        val s = SpannableStringBuilder(message).append("    ")
        val start = s.length
        s.append(action)
        s.setSpan(ForegroundColorSpan(color), start, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(android.text.style.TypefaceSpan(Fonts.bodyMedium), start, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        appear(s, forMs)
    }

    /** A note with nothing to undo. */
    fun note(message: String, forMs: Long = 2200L) {
        progressK = -1f
        onUndo = null
        appear(message, forMs)
    }

    private fun appear(s: CharSequence, forMs: Long) {
        text = s
        reposition()
        removeCallbacks(hideLater)
        animate().cancel()
        translationX = 0f
        if (visibility != VISIBLE) {
            alpha = 0f
            translationY = 18f * d
            visibility = VISIBLE
        }
        // Up into place on a spring; a quick flash when it's already showing, so a second copy still feels like it happened.
        Motion.squeeze(this, 1f, from = 0.94f)
        slide(1f)
        hideIn(forMs)
    }

    private fun reposition() {
        (layoutParams as? FrameLayout.LayoutParams)?.let {
            val want = bottomInset + lift() + (8 * d).toInt()
            if (it.bottomMargin != want) { it.bottomMargin = want; layoutParams = it }
        }
    }

    val showing get() = visibility == VISIBLE && onUndo != null

    /** 1 is in place, 0 is gone (a little lower, faded). */
    private val shown = Motion.arrive(0f)
    private var slider: Motion.Runner? = null

    private fun slide(to: Float, done: () -> Unit = {}) {
        shown.snap(if (to > 0f) (1f - translationY / (18f * d)).coerceIn(0f, 1f) * alpha else alpha)
        shown.to(to)
        slider?.cancel()
        val s = if (to > 0f) shown else Motion.leave(shown.value).also { it.to(0f) }
        slider = Motion.run(this, s, { k ->
            alpha = k.coerceIn(0f, 1f)
            translationY = (1f - k) * (if (to > 0f) 18f else 14f) * d
        }, done)
    }

    // ---- Flicking it away: it follows your finger, and goes if you flick or drag it far enough ----

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var vt: VelocityTracker? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; dragging = false
                vt?.recycle(); vt = VelocityTracker.obtain()
                // While your finger is on it, it stays.
                removeCallbacks(hideLater)
                drainHeld = true
                invalidate()
                slider?.cancel()
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (!dragging && (kotlin.math.abs(dx) > slop || dy > slop)) { dragging = true; parent?.requestDisallowInterceptTouchEvent(true) }
                if (dragging) {
                    translationX = dx
                    // Down it moves freely; up it barely gives.
                    translationY = if (dy > 0) dy else dy * 0.15f
                    alpha = (1f - maxOf(kotlin.math.abs(dx) / (width * 0.9f), dy / (height * 2.2f))).coerceIn(0.15f, 1f)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.addMovement(e)
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                val vy = vt?.yVelocity ?: 0f
                vt?.recycle(); vt = null
                if (!dragging) {
                    if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
                    hideIn(2500L)
                    return true
                }
                dragging = false
                val fast = 900 * d
                val away = kotlin.math.abs(translationX) > width * 0.33f || kotlin.math.abs(vx) > fast || translationY > height * 0.9f || vy > fast
                if (away) flyOff(if (kotlin.math.abs(translationX) > translationY || kotlin.math.abs(vx) > vy) (if (translationX + vx * 0.1f >= 0f) 1 else -1) else 0, vx, vy)
                else settleBack()
            }
        }
        return true
    }

    /** Off the side it was flicked to ([dir] -1 or 1), or down (0), then gone; nothing is undone. */
    private fun flyOff(dir: Int, vx: Float = 0f, vy: Float = 0f) {
        if (progressK >= 0f) progressAway = true
        progressK = -1f
        onUndo = null
        Buzz.buzz(this, Buzz.Kind.SOFT)
        val x0 = translationX; val y0 = translationY; val a0 = alpha
        val x1 = if (dir == 0) x0 else dir * (width + 40 * d)
        val y1 = if (dir == 0) y0 + height * 2.5f else y0
        val s = Motion.leave(0f)
        // It carries on at the finger's speed the way it was flicked, rather than stopping and starting again.
        val far = if (dir == 0) y1 - y0 else x1 - x0
        val speed = if (dir == 0) vy else vx
        if (kotlin.math.abs(far) > 1f) s.snap(0f, (speed / far).coerceIn(0f, 12f))
        s.to(1f)
        slider?.cancel()
        slider = Motion.run(this, s, { k ->
            translationX = x0 + (x1 - x0) * k
            translationY = y0 + (y1 - y0) * k
            alpha = (a0 * (1f - k)).coerceIn(0f, 1f)
        }) { visibility = GONE; translationX = 0f; translationY = 0f }
    }

    private fun settleBack() {
        val x0 = translationX; val y0 = translationY; val a0 = alpha
        val s = Motion.pop(0f)
        s.to(1f)
        slider?.cancel()
        slider = Motion.run(this, s, { k ->
            translationX = x0 * (1f - k)
            translationY = y0 * (1f - k)
            alpha = (a0 + (1f - a0) * k).coerceIn(0f, 1f)
        })
        hideIn(2500L)
    }

    fun dismiss() {
        removeCallbacks(hideLater)
        onUndo = null
        progressK = -1f
        if (visibility != VISIBLE) return
        slide(0f) { visibility = GONE }
    }

    companion object {
        const val HIDE_MS = 5000L
    }
}
