package com.theprobyte.notes

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** A divider between parts of a note: a soft line with a small dot in the middle. Backspace under it takes it away. */
class RuleView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (26 * d).toInt())

    override fun onDraw(c: Canvas) {
        val y = height / 2f
        val mid = width / 2f
        line.color = Retro.withAlpha(Retro.INK, 0.16f)
        line.strokeWidth = 1.4f * d
        c.drawLine(4 * d, y, mid - 10 * d, y, line)
        c.drawLine(mid + 10 * d, y, width - 4 * d, y, line)
        dot.color = Retro.withAlpha(Retro.MUSTARD, 0.8f)
        c.drawCircle(mid, y, 2.6f * d, dot)
    }
}
