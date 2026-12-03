package com.theprobyte.notes

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.text.TextPaint
import android.view.FrameMetrics
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.widget.FrameLayout
import java.util.WeakHashMap

/**
 * Settings › Help › Show smoothness: a small pane of glass at the top of the screen, over everything,
 * saying how smooth the last 5 seconds were ("120 Hz · 2 slow frames in the last 5 s"), with a bar
 * for each recent frame and a dot going from green to brick as frames run late. Touches go straight
 * through it. Off, nothing is listening.
 */
object Smoothness {
    private val roots = WeakHashMap<MainActivity, FrameLayout>()
    private val meters = WeakHashMap<MainActivity, Meter>()
    private var thread: HandlerThread? = null

    /** The activity's top layer: the meter goes there, if it's on. */
    fun attach(a: MainActivity, root: FrameLayout) {
        roots[a] = root
        if (NotesApp.prefs(a).showSmoothness) start(a)
    }

    /** Turned on or off (Settings). */
    fun set(a: MainActivity, on: Boolean) {
        NotesApp.prefs(a).showSmoothness = on
        if (on) start(a) else stop(a)
    }

    private fun start(a: MainActivity) {
        if (meters[a] != null) return
        val root = roots[a] ?: return
        val t = thread ?: HandlerThread("frames").also { it.start(); thread = it }
        val m = Meter(a)
        meters[a] = m
        root.addView(m, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        a.window.addOnFrameMetricsAvailableListener(m.listener, Handler(t.looper))
    }

    private fun stop(a: MainActivity) {
        val m = meters.remove(a) ?: return
        try { a.window.removeOnFrameMetricsAvailableListener(m.listener) } catch (e: Exception) { }
        m.stop()
        (m.parent as? FrameLayout)?.removeView(m)
    }

    /** What the meter says about frames: how many in the window were slow. */
    fun words(hz: Int, slow: Int): String = when (slow) {
        0 -> "$hz Hz · smooth for the last 5 s"
        1 -> "$hz Hz · 1 slow frame in the last 5 s"
        else -> "$hz Hz · $slow slow frames in the last 5 s"
    }

    @SuppressLint("ViewConstructor")
    private class Meter(private val a: MainActivity) : View(a) {
        private val d = resources.displayMetrics.density
        private val main = Handler(Looper.getMainLooper())
        private val glass = Glass(17 * d, d, depth = Glass.Depth.FLOAT)
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 12.5f * d; color = Retro.INK }
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)

        // Written by the frames thread, read on the main one (under [lock]).
        private val lock = Any()
        private val size = 600
        private val at = LongArray(size)
        private val took = LongArray(size)
        private val late = BooleanArray(size)
        private var head = 0
        private var total = 0L
        private var ticking = false

        // What's on show (main thread only).
        private val bars = 40
        private val shownTook = FloatArray(bars)
        private val shownLate = BooleanArray(bars)
        private var shownBars = 0
        private var said = ""
        private var slow = 0
        private var drawnAt = -1L
        private var quietTicks = 0
        private var stopped = false
        private val interval: Long get() = (1e9 / (a.display?.refreshRate ?: 60f).coerceAtLeast(1f)).toLong()

        val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
            val ns = m.getMetric(FrameMetrics.TOTAL_DURATION)
            // Late: past the frame's own deadline (the screen's frame time, where Android gives none).
            val deadline = m.getMetric(FrameMetrics.DEADLINE).takeIf { it > 0 } ?: (interval * 3 / 2)
            val kick: Boolean
            synchronized(lock) {
                at[head] = System.nanoTime()
                took[head] = ns
                late[head] = ns > deadline
                head = (head + 1) % size
                total++
                kick = !ticking
                ticking = true
            }
            if (kick) main.post(tick)
        }

        /** Twice a second while frames come (and a little after), the words and bars catch up. */
        private val tick: Runnable = object : Runnable {
            override fun run() {
                if (stopped) return
                val now = System.nanoTime()
                val from = now - 5_000_000_000L
                var n = 0
                var lateCount = 0
                val fresh: Long
                synchronized(lock) {
                    var i = (head - 1 + size) % size
                    var k = 0
                    while (k < size && at[i] > from && at[i] != 0L) {
                        if (late[i]) lateCount++
                        if (n < bars) { shownTook[n] = took[i].toFloat(); shownLate[n] = late[i] }
                        n++; k++
                        i = (i - 1 + size) % size
                    }
                    fresh = total - drawnAt
                }
                val hz = Math.round(1e9 / interval).toInt()
                val w = words(hz, lateCount)
                // Its own redraw is a frame too: only one new frame (that one) isn't worth drawing again for.
                if (w != said || fresh > 1) {
                    val wider = text.measureText(w) > text.measureText(said)
                    said = w
                    slow = lateCount
                    shownBars = minOf(n, bars)
                    synchronized(lock) { drawnAt = total }
                    if (wider) requestLayout()
                    invalidate()
                    quietTicks = 0
                } else quietTicks++
                // Nothing new for a while and nothing left to age out: it rests until the next frame.
                if (quietTicks > 12 && lateCount == 0) synchronized(lock) { ticking = false }
                else postDelayed(this, 500)
            }
        }

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            said = words(Math.round(1e9 / interval).toInt(), 0)
        }

        fun stop() {
            stopped = true
            removeCallbacks(tick)
            main.removeCallbacks(tick)
        }

        override fun onMeasure(w: Int, h: Int) {
            val width = 14 * d + 8 * d + 8 * d + text.measureText(said) + 10 * d + bars * 3 * d + 14 * d
            setMeasuredDimension(width.toInt(), (34 * d).toInt())
        }

        override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
            translationY = insets.getInsets(WindowInsets.Type.statusBars()).top + 4 * d
            return insets
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            rootWindowInsets?.let { onApplyWindowInsets(it) }
            post(tick)
            synchronized(lock) { ticking = true }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean = false

        override fun onDraw(c: Canvas) {
            glass.setBounds(0, 0, width, height)
            glass.draw(c)
            val cy = height / 2f
            var x = 14 * d
            val k = (slow / 6f).coerceIn(0f, 1f)
            dot.color = Retro.blend(0xFF7DBA5A.toInt(), Retro.BRICK, k)
            c.drawCircle(x + 4 * d, cy, 4 * d, dot)
            x += 16 * d
            c.drawText(said, x, cy - (text.ascent() + text.descent()) / 2f, text)
            x += text.measureText(said) + 10 * d
            // A bar per recent frame, newest on the right; as tall as it took, up to 3 frames' time.
            val h = height - 14 * d
            val base = cy + h / 2f
            val iv = interval.toFloat()
            bar.color = Retro.withAlpha(Retro.INK, 0.16f)
            c.drawRect(x, base - h / 3f - 0.5f * d, x + bars * 3 * d - d, base - h / 3f + 0.5f * d, bar)
            for (j in 0 until shownBars) {
                val bx = x + (bars - 1 - j) * 3 * d
                val bh = (shownTook[j] / iv / 3f).coerceIn(0.06f, 1f) * h
                bar.color = if (shownLate[j]) Retro.BRICK else Retro.withAlpha(Retro.INK, 0.55f)
                c.drawRect(bx, base - bh, bx + 2 * d, base, bar)
            }
        }
    }
}
