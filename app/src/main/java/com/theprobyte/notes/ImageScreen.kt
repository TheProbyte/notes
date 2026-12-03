package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.LinearLayout

/** A photo, filling the screen: pinch or double-tap to look closer. Send it, or hold to take it out of the note. */
@SuppressLint("ViewConstructor")
class ImageScreen(host: MainActivity, private val note: Note, private val a: Attachment, readOnly: Boolean) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val view = Zoom(context)

    override val way: Way get() = Way.RISE

    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        addView(view, LayoutParams(Ui.MATCH, Ui.MATCH))
        val dock = Ui.hbox(context)
        dock.setPadding((16 * d).toInt(), 0, (16 * d).toInt(), (16 * d).toInt())
        dock.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() }.apply { size = 52 })
        dock.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        dock.addView(RoundButton(context, Glyphs.G.SHARE) { send() }.apply { size = 52 })
        if (!readOnly) {
            dock.addView(HoldRound(context, Glyphs.G.TRASH, Retro.BRICK, 600L, { host.note("Hold to take this photo out") }) { remove() }
                .apply { size = 52 }, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (10 * d).toInt() })
        }
        addView(dock, LayoutParams(Ui.MATCH, Ui.WRAP, android.view.Gravity.BOTTOM))
        // The full photo, read in the background, at up to twice the screen's size.
        val px = (maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) * 1.5f).toInt()
        Media.thumb(context, a, px) { b -> if (b != null) view.set(b) }?.let { view.set(it) }
    }

    private fun send() {
        val u = Media.shareUri(a)
        val i = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri("", u)
        host.launchOutside(Intent.createChooser(i, null))
    }

    private fun remove() {
        val at = note.attachments.indexOf(a)
        note.attachments.remove(a)
        Store.put(context, note)
        host.pop()
        host.undo.show("Photo taken out") {
            note.attachments.add(at.coerceIn(0, note.attachments.size), a)
            Store.put(context, note)
            (host.top() as? NoteScreen)?.onShown()
        }
    }

    /** The photo, fitted to the screen, then zoomed and moved by your fingers (springing back inside its edges). */
    private class Zoom(ctx: Context) : View(ctx) {
        private var bmp: Bitmap? = null
        private val m = Matrix()
        private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private var scale = 1f
        private var fit = 1f
        private var tx = 0f
        private var ty = 0f

        fun set(b: Bitmap) { bmp = b; reset(); invalidate() }

        private fun reset() {
            val b = bmp ?: return
            if (width == 0) return
            fit = minOf(width.toFloat() / b.width, height.toFloat() / b.height)
            scale = 1f
            tx = 0f; ty = 0f
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = reset()

        private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(det: ScaleGestureDetector): Boolean {
                val ns = (scale * det.scaleFactor).coerceIn(1f, 6f)
                val k = ns / scale
                // Zoom about the fingers.
                tx = (tx - (det.focusX - width / 2f)) * k + (det.focusX - width / 2f)
                ty = (ty - (det.focusY - height / 2f)) * k + (det.focusY - height / 2f)
                scale = ns
                clamp()
                invalidate()
                return true
            }
        })

        private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val to = if (scale > 1.5f) 1f else 2.5f
                val fx = e.x - width / 2f
                val fy = e.y - height / 2f
                val s0 = scale; val x0 = tx; val y0 = ty
                val tx1 = if (to == 1f) 0f else (x0 - fx) * (to / s0) + fx
                val ty1 = if (to == 1f) 0f else (y0 - fy) * (to / s0) + fy
                val sp = Motion.sheet(0f)
                sp.to(1f)
                Motion.run(this@Zoom, sp, { k ->
                    scale = s0 + (to - s0) * k
                    tx = x0 + (tx1 - x0) * k
                    ty = y0 + (ty1 - y0) * k
                    invalidate()
                }, { clamp(); invalidate() })
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (scale <= 1f) return false
                tx -= dx; ty -= dy
                clamp()
                invalidate()
                return true
            }
        })

        private fun clamp() {
            val b = bmp ?: return
            val w = b.width * fit * scale
            val h = b.height * fit * scale
            val mx = maxOf(0f, (w - width) / 2f)
            val my = maxOf(0f, (h - height) / 2f)
            tx = tx.coerceIn(-mx, mx)
            ty = ty.coerceIn(-my, my)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            scaler.onTouchEvent(e)
            taps.onTouchEvent(e)
            if (scale > 1f) parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }

        override fun onDraw(c: Canvas) {
            val b = bmp ?: return
            val s = fit * scale
            m.reset()
            m.postScale(s, s)
            m.postTranslate((width - b.width * s) / 2f + tx, (height - b.height * s) / 2f + ty)
            c.drawBitmap(b, m, p)
        }
    }
}
