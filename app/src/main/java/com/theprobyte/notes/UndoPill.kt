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
 * Bloom's bottom pill: "Moved to Trash    UNDO", or a short note like "Copied · clears in 60 s". It
 * floats just above the dock, never over its buttons, and can be flicked away sideways or down.
 */
@SuppressLint("ViewConstructor")
class UndoPill(ctx: Context) : TextView(ctx) {

    private val d = resources.displayMetrics.density
    private var onUndo: (() -> Unit)? = null
    private val hideLater = Runnable { dismiss() }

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
        background = Glass(40f * d, d, null, Glass.Depth.FLOAT)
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

    fun show(message: String, action: String = "UNDO", color: Int = Retro.MUSTARD, forMs: Long = HIDE_MS, undo: () -> Unit) {
        onUndo = undo
        val s = SpannableStringBuilder(message).append("    ")
        val start = s.length
        s.append(action)
        s.setSpan(ForegroundColorSpan(color), start, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        appear(s, forMs)
    }

    /** A note with nothing to undo. */
    fun note(message: String, forMs: Long = 2200L) {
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
        postDelayed(hideLater, forMs)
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
                    postDelayed(hideLater, 2500L)
                    return true
                }
                dragging = false
                val fast = 900 * d
                val away = kotlin.math.abs(translationX) > width * 0.33f || kotlin.math.abs(vx) > fast || translationY > height * 0.9f || vy > fast
                if (away) flyOff(if (kotlin.math.abs(translationX) > translationY || kotlin.math.abs(vx) > vy) (if (translationX + vx * 0.1f >= 0f) 1 else -1) else 0)
                else settleBack()
            }
        }
        return true
    }

    /** Off the side it was flicked to ([dir] -1 or 1), or down (0), then gone; nothing is undone. */
    private fun flyOff(dir: Int) {
        onUndo = null
        Buzz.buzz(this, Buzz.Kind.SOFT)
        val x0 = translationX; val y0 = translationY; val a0 = alpha
        val x1 = if (dir == 0) x0 else dir * (width + 40 * d)
        val y1 = if (dir == 0) y0 + height * 2.5f else y0
        val s = Motion.leave(0f)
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
        postDelayed(hideLater, 2500L)
    }

    fun dismiss() {
        removeCallbacks(hideLater)
        onUndo = null
        if (visibility != VISIBLE) return
        slide(0f) { visibility = GONE }
    }

    companion object {
        const val HIDE_MS = 5000L
    }
}
