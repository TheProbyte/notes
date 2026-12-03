package com.theprobyte.notes

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Holding still at the end of a stroke tidies it into the shape it was meant to be: a straight line,
 * a circle (or an oval), or a box. Plain arithmetic on x, y pairs, so it can be tested off the phone.
 */
object Shapes {
    const val NONE = 0
    const val LINE = 1
    const val OVAL = 2
    const val BOX = 3

    /** What the first [n] numbers of [pts] (x, y pairs) look like they were meant to be, and its tidy points; null if it's a free line. */
    fun tidy(pts: FloatArray, n: Int): Pair<Int, FloatArray>? {
        val m = n / 2
        if (m < 4) return null
        var len = 0f
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in 0 until m) {
            val x = pts[2 * i]; val y = pts[2 * i + 1]
            if (i > 0) len += hypot(x - pts[2 * i - 2], y - pts[2 * i - 1])
            l = minOf(l, x); r = maxOf(r, x); t = minOf(t, y); b = maxOf(b, y)
        }
        if (len <= 0f) return null
        val x0 = pts[0]; val y0 = pts[1]; val x1 = pts[2 * m - 2]; val y1 = pts[2 * m - 1]
        val chord = hypot(x1 - x0, y1 - y0)
        // Nearly as long end to end as along the way: a straight line.
        if (chord / len > 0.93f) return LINE to floatArrayOf(x0, y0, x1, y1)
        // Ends near each other: a closed shape, an oval or a box, whichever it's closer to.
        if (chord > 0.25f * len) return null
        val rx = (r - l) / 2f; val ry = (b - t) / 2f
        if (rx <= 0f || ry <= 0f) return null
        val cx = (l + r) / 2f; val cy = (t + b) / 2f
        var ovalErr = 0f
        var boxErr = 0f
        val small = minOf(rx, ry)
        for (i in 0 until m) {
            val x = pts[2 * i]; val y = pts[2 * i + 1]
            val u = (x - cx) / rx; val v = (y - cy) / ry
            ovalErr += abs(sqrt(u * u + v * v) - 1f)
            val edge = minOf(abs(x - l), abs(x - r), abs(y - t), abs(y - b))
            boxErr += edge / small
        }
        ovalErr /= m; boxErr /= m
        if (minOf(ovalErr, boxErr) > 0.22f) return null
        return if (boxErr < ovalErr * 0.8f) BOX to box(l, t, r, b) else OVAL to oval(cx, cy, rx, ry)
    }

    /** An oval as many points, closed. */
    fun oval(cx: Float, cy: Float, rx: Float, ry: Float, steps: Int = 72): FloatArray {
        val out = FloatArray((steps + 2) * 2)
        for (i in 0..steps + 1) {
            val a = (2 * Math.PI * i / steps).toFloat()
            out[2 * i] = cx + rx * cos(a)
            out[2 * i + 1] = cy + ry * sin(a)
        }
        return out
    }

    /** A box, closed; each corner given three times so the smoothing keeps it sharp. */
    fun box(l: Float, t: Float, r: Float, b: Float): FloatArray {
        val c = floatArrayOf(l, t, r, t, r, b, l, b)
        val out = ArrayList<Float>()
        for (k in 0..4) {
            val i = (k % 4) * 2
            repeat(if (k == 4) 2 else 3) { out.add(c[i]); out.add(c[i + 1]) }
        }
        return out.toFloatArray()
    }

    /**
     * How thick a pen is at each point (a part of its width), from how fast the finger went: thinner
     * when fast, a little fuller when slow, smoothed, and tapered at the very ends. [times] in ms.
     */
    fun widths(pts: FloatArray, times: LongArray, n: Int, unit: Float): FloatArray {
        val m = n / 2
        val out = FloatArray(m) { 1f }
        var w = 1f
        for (i in 1 until m) {
            val dt = (times[i] - times[i - 1]).coerceAtLeast(1L).toFloat()
            val speed = hypot(pts[2 * i] - pts[2 * i - 2], pts[2 * i + 1] - pts[2 * i - 1]) / unit / dt
            val want = (1.18f - 0.32f * speed).coerceIn(0.5f, 1.18f)
            w += (want - w) * 0.3f
            out[i] = w
        }
        if (m > 1) out[0] = out[1]
        val ends = minOf(3, m / 2)
        for (i in 0 until ends) {
            val k = 0.6f + 0.4f * i / ends
            out[i] *= k
            out[m - 1 - i] *= k
        }
        return out
    }
}
