package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * Notes' small line icons (Vault's set, and more), drawn by hand on Canvas (no image files): round strokes in one weight,
 * so they sit with the type. Each is drawn in a [size] box around (cx, cy).
 */
object Glyphs {
    // Made once, not on every frame they're drawn.
    private val DICE_DOTS = floatArrayOf(9f, 9f, 15f, 15f, 12f, 12f, 15f, 9f, 9f, 15f)
    private val QR_DOTS = floatArrayOf(15f, 15f, 19f, 15f, 17f, 17.5f, 15f, 20f, 19.5f, 19.5f)
    private val FINGER_RINGS = floatArrayOf(2.2f, 4.8f, 7.4f)
    enum class G { BACK, PLUS, MINUS, GEAR, SEARCH, USER, KEY, CODE, GLOBE, EDIT, STAR, STAR_FILLED, TRASH, CARD, NOTE,
        DICE, QR, FOLDER, MORE, FINGER, EYE, LOCK, CHECK, CLOSE, COPY, ID, RESTORE,
        CHECKLIST, IMAGE, MIC, BELL, PALETTE, PIN, PIN_FILLED, ARCHIVE, UNARCHIVE, LABEL, SHARE, PLAY, PAUSE, STOP, GRID, ROWS,
        TEXT, TYPE, CAMERA, DOWNLOAD, CLOCK, ROTATE, CROP, UNDO, REDO, PEN, ERASER, LAYERS, WIDTH, BRUSH, LASSO, LOCK_OPEN, FIND, HISTORY, QUOTE, HEADING, RULE, UNTICK,
        TRIM, SORT, GRIP, CALENDAR, PANEL, OPEN, MENU, SPARKLE, SHADE, CAPSULE, PILE }

    private val path = Path()
    private val r = RectF()

    /** What a button showing [g] alone is called aloud (TalkBack), when it isn't given a name of its own. */
    fun said(g: G): String = when (g) {
        G.BACK -> "Back"; G.PLUS -> "New note"; G.MINUS -> "Less"; G.GEAR -> "Settings"; G.SEARCH -> "Search"
        G.CLOSE -> "Close"; G.UNDO -> "Undo"; G.REDO -> "Redo"; G.TRASH -> "Trash"; G.CHECK -> "Done"
        G.MORE -> "More"; G.MENU -> "Menu"; G.PLAY -> "Play"; G.PAUSE -> "Pause"; G.STOP -> "Stop"
        G.MIC -> "Voice note"; G.CAMERA -> "Camera"; G.IMAGE -> "Photos"; G.BRUSH -> "Draw"; G.CHECKLIST -> "List"
        G.TEXT -> "Words"; G.BELL -> "Reminder"; G.PALETTE -> "Colour"; G.LABEL -> "Labels"; G.PIN -> "Pin"
        G.PIN_FILLED -> "Unpin"; G.ARCHIVE -> "Archive"; G.UNARCHIVE -> "Unarchive"; G.SHARE -> "Send"; G.COPY -> "Copy"
        G.ROTATE -> "Turn"; G.CROP -> "Crop"; G.ERASER -> "Eraser"; G.PEN -> "Pen"; G.LASSO -> "Lasso"; G.WIDTH -> "Pen size"
        G.FIND -> "Find"; G.HISTORY -> "Versions"; G.LOCK -> "Lock"; G.LOCK_OPEN -> "Unlock"; G.RESTORE -> "Bring back"
        G.DOWNLOAD -> "Save"; G.CALENDAR -> "Calendar"; G.TRIM -> "Trim"; G.SORT -> "Sort"; G.PANEL -> "More about this note"
        G.OPEN -> "Open"; G.SPARKLE -> "Clean up"; G.SHADE -> "Pin to the shade"; G.CAPSULE -> "Time capsule"; G.PILE -> "Sort the pile"; G.GRID -> "Cards"; G.ROWS -> "Lines"; G.CLOCK -> "Time"
        else -> g.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    /** The check mark drawn [k] of the way along (0 to 1): the short stroke, then the long one. */
    fun drawCheck(c: Canvas, cx: Float, cy: Float, size: Float, p: Paint, k: Float) {
        val s = size / 24f
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        fun x(v: Float) = cx + (v - 12f) * s
        fun y(v: Float) = cy + (v - 12f) * s
        // The two strokes' lengths are about 7 and 14: a third of the way is the corner.
        val a = (k * 3f).coerceIn(0f, 1f)
        val b = ((k * 3f - 1f) / 2f).coerceIn(0f, 1f)
        if (a > 0f) c.drawLine(x(5f), y(12.5f), x(5f + 5f * a), y(12.5f + 5f * a), p)
        if (b > 0f) c.drawLine(x(10f), y(17.5f), x(10f + 9f * b), y(17.5f - 10.5f * b), p)
    }

    fun draw(c: Canvas, g: G, cx: Float, cy: Float, size: Float, p: Paint) {
        val s = size / 24f
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        val w = p.strokeWidth
        if (w == 0f) p.strokeWidth = 1.9f * s
        fun x(v: Float) = cx + (v - 12f) * s
        fun y(v: Float) = cy + (v - 12f) * s
        fun line(a: Float, b: Float, c2: Float, d: Float) = c.drawLine(x(a), y(b), x(c2), y(d), p)
        fun circle(a: Float, b: Float, rad: Float) = c.drawCircle(x(a), y(b), rad * s, p)
        fun rect(l: Float, t: Float, rr: Float, bb: Float, rad: Float) { r.set(x(l), y(t), x(rr), y(bb)); c.drawRoundRect(r, rad * s, rad * s, p) }
        when (g) {
            G.BACK -> { line(15f, 5f, 8f, 12f); line(8f, 12f, 15f, 19f) }
            G.PLUS -> { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
            G.MINUS -> line(5f, 12f, 19f, 12f)
            G.CLOSE -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
            G.CHECK -> { line(5f, 12.5f, 10f, 17.5f); line(10f, 17.5f, 19f, 7f) }
            G.SEARCH -> { circle(10.5f, 10.5f, 6f); line(15f, 15f, 19.5f, 19.5f) }
            G.GEAR -> {
                circle(12f, 12f, 3.2f)
                for (i in 0 until 8) {
                    val a = i * Math.PI / 4
                    c.drawLine(cx + cos(a).toFloat() * 6.2f * s, cy + sin(a).toFloat() * 6.2f * s,
                        cx + cos(a).toFloat() * 8.6f * s, cy + sin(a).toFloat() * 8.6f * s, p)
                }
                circle(12f, 12f, 6.2f)
            }
            G.USER -> {
                circle(12f, 8.5f, 3.6f)
                r.set(x(5f), y(13.5f), x(19f), y(27.5f)); c.drawArc(r, 200f, 140f, false, p)
            }
            G.KEY -> { circle(8f, 12f, 3.6f); line(11.6f, 12f, 20f, 12f); line(17f, 12f, 17f, 15f); line(20f, 12f, 20f, 15.5f) }
            G.CODE -> { circle(12f, 12f, 8f); line(12f, 12f, 12f, 7.5f); line(12f, 12f, 15.5f, 14f) }
            G.GLOBE -> {
                circle(12f, 12f, 8f); line(4f, 12f, 20f, 12f)
                r.set(x(8.2f), y(4f), x(15.8f), y(20f)); c.drawOval(r, p)
            }
            G.EDIT -> { line(5f, 19f, 6f, 15f); line(6f, 15f, 15.5f, 5.5f); line(15.5f, 5.5f, 18.5f, 8.5f); line(18.5f, 8.5f, 9f, 18f); line(9f, 18f, 5f, 19f) }
            G.STAR, G.STAR_FILLED -> {
                path.reset()
                for (i in 0 until 10) {
                    val a = -Math.PI / 2 + i * Math.PI / 5
                    val rad = (if (i % 2 == 0) 8.5f else 3.8f) * s
                    val px = cx + cos(a).toFloat() * rad
                    val py = cy + 0.8f * s + sin(a).toFloat() * rad
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close()
                if (g == G.STAR_FILLED) { p.style = Paint.Style.FILL_AND_STROKE }
                c.drawPath(path, p)
                p.style = Paint.Style.STROKE
            }
            G.TRASH -> { line(5f, 7f, 19f, 7f); line(10f, 7f, 10.5f, 4.5f); line(14f, 7f, 13.5f, 4.5f); line(10.5f, 4.5f, 13.5f, 4.5f)
                path.reset(); path.moveTo(x(6.5f), y(7f)); path.lineTo(x(7.5f), y(19.5f)); path.lineTo(x(16.5f), y(19.5f)); path.lineTo(x(17.5f), y(7f)); c.drawPath(path, p) }
            G.CARD -> { rect(3.5f, 6f, 20.5f, 18f, 2.5f); line(3.5f, 10f, 20.5f, 10f); line(6.5f, 14.5f, 10f, 14.5f) }
            G.NOTE -> { rect(6f, 3.5f, 18f, 20.5f, 2.5f); line(9f, 9f, 15f, 9f); line(9f, 12.5f, 15f, 12.5f); line(9f, 16f, 12.5f, 16f) }
            G.ID -> { rect(3.5f, 5.5f, 20.5f, 18.5f, 2.5f); circle(9f, 11f, 2.2f); line(6f, 15.5f, 12f, 15.5f); line(14f, 10f, 18f, 10f); line(14f, 13.5f, 18f, 13.5f) }
            G.DICE -> {
                rect(4.5f, 4.5f, 19.5f, 19.5f, 4f)
                p.style = Paint.Style.FILL
                for (k in DICE_DOTS.indices step 2) circle(DICE_DOTS[k], DICE_DOTS[k + 1], 1.25f)
                p.style = Paint.Style.STROKE
            }
            G.QR -> {
                rect(4f, 4f, 10f, 10f, 1.5f); rect(14f, 4f, 20f, 10f, 1.5f); rect(4f, 14f, 10f, 20f, 1.5f)
                p.style = Paint.Style.FILL
                for (k in QR_DOTS.indices step 2) circle(QR_DOTS[k], QR_DOTS[k + 1], 1.1f)
                p.style = Paint.Style.STROKE
            }
            G.FOLDER -> { path.reset(); path.moveTo(x(3.5f), y(7f)); path.lineTo(x(9.5f), y(7f)); path.lineTo(x(11.5f), y(9f)); path.lineTo(x(20.5f), y(9f))
                path.lineTo(x(20.5f), y(18.5f)); path.lineTo(x(3.5f), y(18.5f)); path.close(); c.drawPath(path, p) }
            G.MORE -> { p.style = Paint.Style.FILL; circle(6f, 12f, 1.7f); circle(12f, 12f, 1.7f); circle(18f, 12f, 1.7f); p.style = Paint.Style.STROKE }
            G.FINGER -> {
                for ((i, rad) in FINGER_RINGS.withIndex()) {
                    r.set(cx - rad * s, cy - rad * s + 1.5f * s, cx + rad * s, cy + rad * s + 1.5f * s)
                    c.drawArc(r, 200f - i * 6f, 140f + i * 12f, false, p)
                }
                line(12f, 13.5f, 12f, 19.5f); line(8.8f, 14.5f, 9.6f, 19f); line(15.2f, 14.5f, 14.4f, 19f)
            }
            G.EYE -> {
                path.reset(); path.moveTo(x(3f), y(12f)); path.quadTo(x(12f), y(3.5f), x(21f), y(12f)); path.quadTo(x(12f), y(20.5f), x(3f), y(12f)); c.drawPath(path, p)
                circle(12f, 12f, 2.8f)
            }
            G.LOCK -> { rect(5.5f, 11f, 18.5f, 20f, 2.5f); r.set(x(8f), y(4f), x(16f), y(14f)); c.drawArc(r, 180f, 180f, false, p); line(8f, 9f, 8f, 11f); line(16f, 9f, 16f, 11f) }
            G.COPY -> { rect(8.5f, 8.5f, 19.5f, 19.5f, 2.5f); path.reset(); path.moveTo(x(15.5f), y(5.5f)); path.lineTo(x(15.5f), y(5f)); path.lineTo(x(4.5f), y(5f)); path.lineTo(x(4.5f), y(15.5f)); path.lineTo(x(5f), y(15.5f)); c.drawPath(path, p) }
            G.CHECKLIST -> { line(4f, 7f, 6f, 9f); line(6f, 9f, 9f, 5.5f); line(4f, 15f, 6f, 17f); line(6f, 17f, 9f, 13.5f); line(12f, 7.5f, 20f, 7.5f); line(12f, 15.5f, 20f, 15.5f) }
            G.IMAGE -> { rect(3.5f, 5f, 20.5f, 19f, 3f); circle(9f, 10f, 1.6f)
                path.reset(); path.moveTo(x(5f), y(17f)); path.lineTo(x(10f), y(12.5f)); path.lineTo(x(13.5f), y(15.5f)); path.lineTo(x(16f), y(13.5f)); path.lineTo(x(19f), y(16.5f)); c.drawPath(path, p) }
            G.CAMERA -> { rect(3.5f, 7f, 20.5f, 19f, 3f); circle(12f, 13f, 3.3f); line(9f, 7f, 10.2f, 4.8f); line(10.2f, 4.8f, 13.8f, 4.8f); line(13.8f, 4.8f, 15f, 7f) }
            G.MIC -> { rect(9f, 3.5f, 15f, 14.5f, 3f); r.set(x(5.5f), y(5f), x(18.5f), y(18f)); c.drawArc(r, 0f, 180f, false, p); line(12f, 18f, 12f, 20.5f) }
            G.BELL -> { path.reset(); path.moveTo(x(6.5f), y(16.5f)); path.lineTo(x(6.5f), y(11f)); path.cubicTo(x(6.5f), y(3.7f), x(17.5f), y(3.7f), x(17.5f), y(11f))
                path.lineTo(x(17.5f), y(16.5f)); path.lineTo(x(19f), y(18f)); path.lineTo(x(5f), y(18f)); path.close(); c.drawPath(path, p); line(10f, 20.5f, 14f, 20.5f) }
            G.CLOCK -> { circle(12f, 12f, 8f); line(12f, 12f, 12f, 7.5f); line(12f, 12f, 15f, 14f) }
            G.PALETTE -> { path.reset(); path.moveTo(x(12f), y(3.5f)); path.cubicTo(x(1f), y(3.5f), x(2.5f), y(20.5f), x(12f), y(20.5f))
                path.cubicTo(x(14f), y(20.5f), x(14f), y(18f), x(13.3f), y(17f)); path.cubicTo(x(12.6f), y(15.6f), x(13.6f), y(14.8f), x(15f), y(14.8f))
                path.lineTo(x(17f), y(14.8f)); path.cubicTo(x(19.5f), y(14.8f), x(20.5f), y(13f), x(20.5f), y(11.3f)); path.cubicTo(x(20.5f), y(7f), x(16.7f), y(3.5f), x(12f), y(3.5f)); c.drawPath(path, p)
                p.style = Paint.Style.FILL; circle(8f, 11f, 1.1f); circle(11f, 7.5f, 1.1f); circle(15.5f, 8.5f, 1.1f); p.style = Paint.Style.STROKE }
            G.PIN, G.PIN_FILLED -> { path.reset(); path.moveTo(x(9f), y(4f)); path.lineTo(x(15f), y(4f)); path.lineTo(x(14f), y(9f)); path.lineTo(x(17f), y(12f))
                path.lineTo(x(17f), y(13.5f)); path.lineTo(x(7f), y(13.5f)); path.lineTo(x(7f), y(12f)); path.lineTo(x(10f), y(9f)); path.close()
                if (g == G.PIN_FILLED) p.style = Paint.Style.FILL_AND_STROKE
                c.drawPath(path, p); p.style = Paint.Style.STROKE; line(12f, 13.5f, 12f, 20f) }
            G.ARCHIVE, G.UNARCHIVE -> { rect(3.5f, 4.5f, 20.5f, 9f, 1.5f)
                path.reset(); path.moveTo(x(5f), y(9f)); path.lineTo(x(5f), y(18f)); path.quadTo(x(5f), y(20f), x(7f), y(20f)); path.lineTo(x(17f), y(20f)); path.quadTo(x(19f), y(20f), x(19f), y(18f)); path.lineTo(x(19f), y(9f)); c.drawPath(path, p)
                if (g == G.ARCHIVE) line(10f, 13f, 14f, 13f) else { line(12f, 17f, 12f, 12f); line(9.8f, 14f, 12f, 11.8f); line(12f, 11.8f, 14.2f, 14f) } }
            G.LABEL -> { path.reset(); path.moveTo(x(4f), y(12f)); path.lineTo(x(4f), y(5f)); path.quadTo(x(4f), y(4f), x(5f), y(4f)); path.lineTo(x(12f), y(4f)); path.lineTo(x(20f), y(12f)); path.lineTo(x(12f), y(20f)); path.close(); c.drawPath(path, p); circle(8.5f, 8.5f, 1.3f) }
            G.SHARE -> { line(12f, 4f, 12f, 15f); line(7.5f, 8.5f, 12f, 4f); line(12f, 4f, 16.5f, 8.5f)
                path.reset(); path.moveTo(x(5f), y(13f)); path.lineTo(x(5f), y(18f)); path.quadTo(x(5f), y(20f), x(7f), y(20f)); path.lineTo(x(17f), y(20f)); path.quadTo(x(19f), y(20f), x(19f), y(18f)); path.lineTo(x(19f), y(13f)); c.drawPath(path, p) }
            G.DOWNLOAD -> { line(12f, 4f, 12f, 15f); line(7.5f, 10.5f, 12f, 15f); line(12f, 15f, 16.5f, 10.5f); line(5f, 19.5f, 19f, 19.5f) }
            G.PLAY -> { path.reset(); path.moveTo(x(8f), y(5.5f)); path.lineTo(x(18.5f), y(12f)); path.lineTo(x(8f), y(18.5f)); path.close(); p.style = Paint.Style.FILL_AND_STROKE; c.drawPath(path, p); p.style = Paint.Style.STROKE }
            G.PAUSE -> { line(9f, 6f, 9f, 18f); line(15f, 6f, 15f, 18f) }
            G.STOP -> { p.style = Paint.Style.FILL_AND_STROKE; rect(7f, 7f, 17f, 17f, 2f); p.style = Paint.Style.STROKE }
            G.GRID -> { rect(4f, 4f, 11f, 11f, 2f); rect(13f, 4f, 20f, 11f, 2f); rect(4f, 13f, 11f, 20f, 2f); rect(13f, 13f, 20f, 20f, 2f) }
            G.ROWS -> { rect(4f, 4.5f, 20f, 10.5f, 2f); rect(4f, 13.5f, 20f, 19.5f, 2f) }
            G.TEXT -> { line(5f, 7f, 19f, 7f); line(5f, 12f, 19f, 12f); line(5f, 17f, 14f, 17f) }
            // A step back: an arrow pointing left that comes round from below.
            // Three lines, longest first, and an arrow down beside them.
            G.SORT -> { line(4f, 7f, 14f, 7f); line(4f, 12f, 11f, 12f); line(4f, 17f, 8f, 17f); line(18f, 5f, 18f, 19f); line(15f, 16f, 18f, 19f); line(18f, 19f, 21f, 16f) }
            // A handle's six dots: something you pick up and move.
            G.CALENDAR -> { rect(4f, 5.5f, 20f, 19.5f, 2.5f); line(4f, 10f, 20f, 10f); line(8.5f, 3.5f, 8.5f, 7f); line(15.5f, 3.5f, 15.5f, 7f) }
            // A sheet pulled up from the bottom, its handle showing.
            G.PANEL -> { rect(4.5f, 4f, 19.5f, 20f, 3f); line(4.5f, 11.5f, 19.5f, 11.5f); line(10f, 15.5f, 14f, 15.5f) }
            G.SPARKLE -> {
                // Clean up: a big four-pointed twinkle, its sides curving in, and a small one beside it.
                fun star(sx: Float, sy: Float, rr: Float) {
                    path.reset()
                    path.moveTo(x(sx), y(sy - rr))
                    path.quadTo(x(sx), y(sy), x(sx + rr), y(sy))
                    path.quadTo(x(sx), y(sy), x(sx), y(sy + rr))
                    path.quadTo(x(sx), y(sy), x(sx - rr), y(sy))
                    path.quadTo(x(sx), y(sy), x(sx), y(sy - rr))
                    path.close()
                    c.drawPath(path, p)
                }
                star(10.5f, 13f, 7.5f)
                star(18f, 6f, 3f)
            }
            // A phone with the shade pulled part way down, its handle showing.
            G.SHADE -> { rect(6f, 3f, 18f, 21f, 2.5f); line(6f, 10f, 18f, 10f); line(10.5f, 12.5f, 13.5f, 12.5f) }
            // An hourglass: sand that waits.
            G.CAPSULE -> { line(7f, 3.5f, 17f, 3.5f); line(7f, 20.5f, 17f, 20.5f)
                path.reset(); path.moveTo(x(8f), y(3.5f)); path.quadTo(x(8f), y(9f), x(12f), y(12f)); path.quadTo(x(16f), y(15f), x(16f), y(20.5f))
                path.moveTo(x(16f), y(3.5f)); path.quadTo(x(16f), y(9f), x(12f), y(12f)); path.quadTo(x(8f), y(15f), x(8f), y(20.5f)); c.drawPath(path, p)
                line(10.5f, 18f, 13.5f, 18f) }
            // A pile: a card on top of another.
            G.PILE -> { rect(4.5f, 8.5f, 16.5f, 20f, 2.5f)
                path.reset(); path.moveTo(x(8f), y(5f)); path.lineTo(x(17.5f), y(5f)); path.quadTo(x(20f), y(5f), x(20f), y(7.5f)); path.lineTo(x(20f), y(16.5f)); c.drawPath(path, p) }
            G.MENU -> { line(4.5f, 7f, 19.5f, 7f); line(4.5f, 12f, 19.5f, 12f); line(4.5f, 17f, 19.5f, 17f) }
            G.GRIP -> { p.style = Paint.Style.FILL; for (gy in listOf(6f, 12f, 18f)) { circle(9f, gy, 1.7f); circle(15f, gy, 1.7f) }; p.style = Paint.Style.STROKE }
            G.UNDO, G.REDO -> {
                // One curved arrow: back to the left (redo is the same, to the right).
                c.save()
                if (g == G.REDO) c.scale(-1f, 1f, cx, cy)
                path.reset()
                path.moveTo(x(19f), y(18.5f))
                path.cubicTo(x(19f), y(12.5f), x(14.5f), y(10f), x(6f), y(10f))
                c.drawPath(path, p)
                line(6f, 10f, 10f, 6f); line(6f, 10f, 10f, 14f)
                c.restore()
            }
            G.PEN -> {
                // A pen, tip down to the left.
                path.reset()
                path.moveTo(x(5f), y(19f)); path.lineTo(x(6f), y(15f)); path.lineTo(x(16f), y(5f)); path.lineTo(x(19f), y(8f))
                path.lineTo(x(9f), y(18f)); path.close()
                c.drawPath(path, p)
                line(14f, 7f, 17f, 10f)
            }
            G.BRUSH -> {
                // A marker, leaning: a body and a wide tip.
                c.save()
                c.rotate(40f, cx, cy)
                rect(9.5f, 3f, 14.5f, 13f, 1.5f)
                path.reset()
                path.moveTo(x(10f), y(13f)); path.lineTo(x(11f), y(18f)); path.lineTo(x(13f), y(18f)); path.lineTo(x(14f), y(13f))
                c.drawPath(path, p)
                c.restore()
            }
            G.LASSO -> {
                // A loose loop, dashed, with its tail.
                val was = p.pathEffect
                p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(2.6f * s, 2.2f * s), 0f)
                path.reset()
                path.addOval(r.apply { set(x(4f), y(4.5f), x(20f), y(15.5f)) }, Path.Direction.CW)
                c.drawPath(path, p)
                p.pathEffect = was
                path.reset()
                path.moveTo(x(8f), y(14.5f)); path.quadTo(x(6f), y(18f), x(9f), y(20f))
                c.drawPath(path, p)
            }
            G.FIND -> {
                // A magnifier over lines of text.
                line(4f, 6f, 13f, 6f); line(4f, 10f, 9f, 10f); line(4f, 14f, 8f, 14f)
                c.drawCircle(x(15f), y(14f), 4f * s, p)
                line(18f, 17f, 20.5f, 19.5f)
            }
            G.HISTORY -> {
                // A clock face with an arrow turning back round it.
                path.reset()
                path.addArc(r.apply { set(x(4f), y(4f), x(20f), y(20f)) }, 200f, 290f)
                c.drawPath(path, p)
                line(4.6f, 8.5f, 4.2f, 4.6f); line(4.6f, 8.5f, 8.4f, 8.2f)
                line(12f, 8f, 12f, 12.5f); line(12f, 12.5f, 15f, 14.5f)
            }
            G.QUOTE -> {
                // A bar down the side and two lines of words.
                line(5f, 5f, 5f, 19f)
                line(9.5f, 8f, 19f, 8f); line(9.5f, 12f, 17f, 12f); line(9.5f, 16f, 15f, 16f)
            }
            G.TYPE -> {
                // A T: words to put on a drawing.
                line(6f, 6f, 18f, 6f); line(12f, 6f, 12f, 19f); line(9.5f, 19f, 14.5f, 19f)
            }
            G.HEADING -> {
                // A big H.
                line(6f, 5f, 6f, 19f); line(18f, 5f, 18f, 19f); line(6f, 12f, 18f, 12f)
            }
            G.RULE -> {
                // A line across, with room above and below.
                line(4f, 12f, 20f, 12f)
                line(8f, 7f, 16f, 7f); line(8f, 17f, 16f, 17f)
            }
            G.UNTICK -> {
                // A ticked box turning back to an empty one.
                rect(4f, 4f, 15f, 15f, 3f)
                line(6.8f, 9.6f, 8.9f, 11.7f); line(8.9f, 11.7f, 12.5f, 7.4f)
                path.reset()
                path.moveTo(x(19f), y(9f)); path.quadTo(x(20.5f), y(19f), x(10f), y(19.5f))
                c.drawPath(path, p)
                line(10f, 19.5f, 12.5f, 17.5f); line(10f, 19.5f, 12.5f, 21.5f)
            }
            G.LOCK_OPEN -> {
                rect(5f, 11f, 19f, 20f, 2.5f)
                path.reset()
                path.moveTo(x(8f), y(11f)); path.lineTo(x(8f), y(8f))
                path.arcTo(r.apply { set(x(8f), y(4f), x(16f), y(12f)) }, 180f, 160f)
                c.drawPath(path, p)
            }
            G.ERASER -> {
                path.reset()
                path.moveTo(x(9f), y(19f)); path.lineTo(x(4.5f), y(14.5f)); path.lineTo(x(13.5f), y(5.5f)); path.lineTo(x(19.5f), y(11.5f))
                path.lineTo(x(12f), y(19f)); path.close()
                c.drawPath(path, p)
                line(8.5f, 10.5f, 14.5f, 16.5f)
                line(12f, 19f, 19.5f, 19f)
            }
            G.LAYERS -> {
                // Two cards, one in front of the other.
                rect(4.5f, 4.5f, 14.5f, 14.5f, 2.5f)
                p.style = Paint.Style.FILL
                rect(9.5f, 9.5f, 19.5f, 19.5f, 2.5f)
                p.style = Paint.Style.STROKE
            }
            G.WIDTH -> {
                // Arrows out to both edges.
                line(4f, 5f, 4f, 19f); line(20f, 5f, 20f, 19f)
                line(7.5f, 12f, 16.5f, 12f)
                line(7.5f, 12f, 10f, 9.5f); line(7.5f, 12f, 10f, 14.5f)
                line(16.5f, 12f, 14f, 9.5f); line(16.5f, 12f, 14f, 14.5f)
            }
            // A quarter turn: an arc with its arrow at the top right.
            G.ROTATE -> { r.set(x(5f), y(6f), x(19f), y(20f)); c.drawArc(r, -60f, 300f, false, p); line(15.5f, 4f, 15.5f, 7.9f); line(15.5f, 7.9f, 19.3f, 8.4f) }
            // Two corners of a frame, crossing.
            G.CROP -> { line(7f, 3.5f, 7f, 17f); line(7f, 17f, 20.5f, 17f); line(3.5f, 7f, 17f, 7f); line(17f, 7f, 17f, 20.5f) }
            // A strip of frames with its two ends pulled in.
            G.TRIM -> { rect(3.5f, 7f, 20.5f, 17f, 2.5f); line(8f, 4.5f, 8f, 19.5f); line(16f, 4.5f, 16f, 19.5f) }
            // Out to another app: an arrow leaving the top right corner of a box.
            G.OPEN -> { path.reset(); path.moveTo(x(10.5f), y(5f)); path.lineTo(x(7f), y(5f)); path.quadTo(x(5f), y(5f), x(5f), y(7f)); path.lineTo(x(5f), y(17f))
                path.quadTo(x(5f), y(19f), x(7f), y(19f)); path.lineTo(x(17f), y(19f)); path.quadTo(x(19f), y(19f), x(19f), y(17f)); path.lineTo(x(19f), y(13.5f)); c.drawPath(path, p)
                line(11.5f, 12.5f, 19f, 5f); line(14f, 5f, 19f, 5f); line(19f, 5f, 19f, 10f) }
            G.RESTORE -> { r.set(x(4.5f), y(4.5f), x(19.5f), y(19.5f)); c.drawArc(r, 200f, 290f, false, p); line(4.5f, 6f, 5f, 10.5f); line(5f, 10.5f, 9.5f, 10f) }
        }
        p.strokeWidth = w
    }
}

/**
 * A round button with a glyph: 52dp of the buttons' glass ([Lens]), or [filled]: glass tinted the
 * accent. Presses to 0.9× and springs back, as everywhere in Bloom.
 */
@SuppressLint("ViewConstructor")
class RoundButton(ctx: Context, var glyph: Glyphs.G, private val filled: Boolean = false, private val accent: Int = Retro.MUSTARD,
                  onTap: (View) -> Unit) : View(ctx), Lit {
    private val d = resources.displayMetrics.density
    // The same glass as every button (and the search bar): see-through, domed, no outline.
    private val lens = Lens(d, if (filled) accent else null)
    override val touch get() = lens.touch
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    var size = 52
    var tint: Int? = null
        set(v) { field = v; invalidate() }

    init {
        Ui.pressable(this, 0.9f)
        setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onTap(it) }
        // Named for TalkBack after whoever made it has had a chance to name it.
        post { if (contentDescription == null) contentDescription = Glyphs.said(glyph) }
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((size * d).toInt(), (size * d).toInt())

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val rad = minOf(cx, cy)
        lens.setBounds((cx - rad).toInt(), (cy - rad).toInt(), (cx + rad).toInt(), (cy + rad).toInt())
        lens.draw(c)
        ink.color = tint ?: if (filled) Lens.on(accent) else Retro.INK
        ink.strokeWidth = 2.1f * d
        Glyphs.draw(c, glyph, cx, cy, 22 * d, ink)
    }
}

/**
 * A line drawing you tap, with no glass of its own: a field's show, dice, QR code or remove, all the
 * same size in the same column. Pressing it lights a soft round spot under it. [slash] crosses it
 * out (the eye, while a password is showing).
 */
class GlyphTap(ctx: Context, var glyph: Glyphs.G, private val color: Int = Retro.withAlpha(Retro.INK, 0.74f),
               onTap: (View) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spot = Paint(Paint.ANTI_ALIAS_FLAG)
    var slash = false
        set(v) { field = v; invalidate() }

    init {
        Ui.pressable(this, 0.86f)
        setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onTap(it) }
        post { if (contentDescription == null) contentDescription = Glyphs.said(glyph) }
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((40 * d).toInt(), (40 * d).toInt())

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        if (isPressed) {
            spot.color = Retro.withAlpha(Retro.INK, 0.09f)
            c.drawCircle(cx, cy, 19 * d, spot)
        }
        ink.color = color
        ink.strokeWidth = 1.8f * d
        Glyphs.draw(c, glyph, cx, cy, 19 * d, ink)
        if (slash) {
            ink.style = Paint.Style.STROKE
            ink.strokeCap = Paint.Cap.ROUND
            c.drawLine(cx - 8 * d, cy - 8 * d, cx + 8 * d, cy + 8 * d, ink)
        }
    }
}
