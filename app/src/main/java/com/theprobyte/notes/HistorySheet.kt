package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.format.DateFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A note's history, over the note: slide along the line (the oldest version on the left, the note now
 * on the right, a mark for each) and the note shows as it was, with the time over your thumb.
 * "Bring this back" hands that version to [restore] (the note page puts it back, with undo).
 */
@SuppressLint("ViewConstructor")
class HistorySheet(private val host: MainActivity, private val note: Note, private val restore: (Note) -> Unit) : Sheet(host) {
    private val preview = Ui.vbox(host)
    private val scroll = ScrollView(host)
    private val when_ = Ui.text(host, "", 13.5f, Fonts.body, Retro.DIM)
    private val bring = Ui.button(host, "Bring this back", filled = true, glyph = Glyphs.G.RESTORE) { bringBack() }
    private val scrubber = Scrubber(host) { i -> view(i) }
    private var versions: List<Version> = emptyList()
    private val read = HashMap<Int, Note?>()
    private var at = 0

    init {
        body.addView(Ui.title(host, "History", 24f), Ui.lp(bottom = (2 * d).toInt()))
        body.addView(when_, Ui.lp(bottom = (12 * d).toInt()))
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        scroll.background = Glass(18 * d, d, depth = Glass.Depth.WELL)
        preview.setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (16 * d).toInt())
        scroll.addView(preview, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        val tall = (resources.displayMetrics.heightPixels * 0.42f).toInt()
        body.addView(scroll, LinearLayout.LayoutParams(Ui.MATCH, tall))
        body.addView(scrubber, Ui.lp(h = (76 * d).toInt(), top = (10 * d).toInt()))
        body.addView(bring, Ui.lp(h = (52 * d).toInt(), top = (6 * d).toInt()))
        when_.text = "Looking back…"
        scrubber.visibility = View.INVISIBLE
        enable(false)
        Store.history(note) { list -> loaded(list) }
    }

    /** Over [over] (the note's page), rising from the bottom. */
    fun show(over: Screen): HistorySheet {
        over.addView(this, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        open()
        return this
    }

    private fun loaded(list: List<Version>) {
        versions = History.earlier(list, Store.historyKey(org.json.JSONObject(note.toJson().toString()), note.locked))
        if (versions.isEmpty()) {
            when_.text = "No earlier versions yet. While you write, one is kept every couple of minutes, for 7 days"
            fill(note)
            return
        }
        scrubber.times = versions.map { label(context, it.at) } + "Now"
        scrubber.visibility = View.VISIBLE
        scrubber.set(versions.size)
        view(versions.size)
    }

    /** Version [i] (the last one is the note now) in the preview. */
    private fun view(i: Int) {
        at = i
        val now = i >= versions.size
        val n = if (now) note else read.getOrPut(i) { versions[i].read() }
        when_.text = when {
            now -> "The note now. Slide left to go back"
            n == null -> "This version can't be read"
            else -> (versions.size - i).let { k -> "As it was ${label(context, versions[i].at).replaceFirstChar { it.lowercase() }} · $k ${if (k == 1) "version" else "versions"} back" }
        }
        enable(!now && n != null)
        fill(n ?: note)
        scroll.scrollTo(0, 0)
    }

    /** For the screenshots: [steps] versions back, once they're read. */
    fun demoBack(steps: Int) {
        postDelayed({
            if (versions.isEmpty()) return@postDelayed
            val i = (versions.size - steps).coerceAtLeast(0)
            scrubber.set(i)
            view(i)
        }, 400)
    }

    private fun enable(on: Boolean) {
        bring.isEnabled = on
        bring.alpha = if (on) 1f else 0.4f
    }

    private fun bringBack() {
        if (at >= versions.size) return
        val n = read.getOrPut(at) { versions[at].read() } ?: return
        Buzz.buzz(bring, Buzz.Kind.CONFIRM)
        restore(n)
        close()
    }

    // ---- The note as it was, read only ----

    private fun fill(n: Note) {
        preview.removeAllViews()
        val ctx = context
        if (n.title.isNotBlank()) preview.addView(Ui.text(ctx, n.title.trim(), 21f, Fonts.display), Ui.lp(bottom = (8 * d).toInt()))
        for (b in n.blocks + n.pageBlocks()) when (b.kind) {
            Block.TEXT -> {
                if (b.text.isBlank()) continue
                val t = Ui.text(ctx, Format.styled(b), when (b.style) { Block.H1 -> 21f; Block.H2 -> 17.5f; else -> 14.5f },
                    if (b.style == Block.H1 || b.style == Block.H2) Fonts.display else Fonts.body, if (b.style == Block.QUOTE) Retro.DIM else Retro.INK)
                if (b.style == Block.QUOTE) {
                    val row = Ui.hbox(ctx)
                    row.gravity = Gravity.FILL_VERTICAL
                    row.addView(View(ctx).apply { setBackgroundColor(Retro.withAlpha(Retro.MUSTARD, 0.7f)) }, LinearLayout.LayoutParams((3 * d).toInt(), Ui.MATCH))
                    row.addView(t, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (12 * d).toInt() })
                    preview.addView(row, Ui.lp(bottom = (8 * d).toInt()))
                } else preview.addView(t, Ui.lp(bottom = (8 * d).toInt()))
            }
            Block.LIST -> for (it in b.items) {
                if (it.text.isBlank()) continue
                val row = Ui.hbox(ctx)
                row.addView(Tick(ctx, it.checked), LinearLayout.LayoutParams((22 * d).toInt(), (22 * d).toInt()))
                val t = Ui.text(ctx, it.text, 14.5f, Fonts.body, if (it.checked) Retro.DIM else Retro.INK)
                if (it.checked) t.paintFlags = t.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                row.addView(t, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (8 * d).toInt() })
                preview.addView(row, Ui.lp(bottom = (6 * d).toInt()).apply { leftMargin = (it.indent * 18 * d).toInt() })
            }
            Block.CANVAS -> if (!b.isBlank) preview.addView(Art(ctx, n, b), Ui.lp(top = (2 * d).toInt(), bottom = (10 * d).toInt()))
            Block.VIDEO -> preview.addView(Ui.text(ctx, "▶  " + b.text.trim(), 13.5f, Fonts.body, Retro.DIM), Ui.lp(bottom = (8 * d).toInt()))
            Block.RULE -> preview.addView(View(ctx).apply { setBackgroundColor(Retro.withAlpha(Retro.INK, 0.16f)) },
                Ui.lp(h = maxOf(1, d.roundToInt()), top = (6 * d).toInt(), bottom = (14 * d).toInt()))
        }
        for (v in n.voices) {
            val s = v.ms / 1000
            val words = if (v.transcript.isNotBlank()) " · “${v.transcript.trim()}”" else ""
            preview.addView(Ui.text(ctx, "Voice note, ${s / 60}:${(s % 60).toString().padStart(2, '0')}$words", 13.5f, Fonts.body, Retro.DIM), Ui.lp(top = (4 * d).toInt()))
        }
        if (preview.childCount == 0) preview.addView(Ui.text(ctx, "Empty", 14.5f, Fonts.body, Retro.FAINT))
    }

    /** A list item's tick: an empty ring, or a filled one with a check. */
    private class Tick(ctx: Context, private val on: Boolean) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val d = resources.displayMetrics.density
        override fun onDraw(c: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = 8 * d
            if (on) {
                p.style = Paint.Style.FILL
                p.color = Retro.withAlpha(Retro.TEAL, 0.85f)
                c.drawCircle(cx, cy, r, p)
                p.color = Retro.BG
                p.strokeWidth = 1.8f * d
                Glyphs.drawCheck(c, cx, cy, 15 * d, p, 1f)
            } else {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.5f * d
                p.color = Retro.withAlpha(Retro.INK, 0.45f)
                c.drawCircle(cx, cy, r, p)
            }
        }
    }

    /** A canvas drawn still, the width of the preview: its photos, drawings and placed words. */
    private class Art(ctx: Context, private val n: Note, private val b: Block) : View(ctx) {
        private val art = CanvasArt(ctx) { invalidate() }
        private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body }
        private val tall = maxOf(b.tall, Arrange.bottom(b, n)).coerceIn(0.1f, 3f)

        override fun onMeasure(w: Int, h: Int) {
            val width = MeasureSpec.getSize(w)
            setMeasuredDimension(width, (width * tall).toInt())
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            art.draw(c, n, b, w)
            for (k in b.captions) {
                if (k.text.isBlank()) continue
                words.textSize = k.size * w
                words.color = if (k.color == 0) Retro.INK else k.color
                c.save()
                if (k.r != 0f) c.rotate(k.r, (k.x + Ink.captionWidth(k) / 2f) * w, (k.y + k.bottom) / 2f * w)
                var y = k.y * w - words.ascent()
                for (line in k.text.split('\n')) { c.drawText(line, k.x * w, y, words); y += k.size * w * 1.35f }
                c.restore()
            }
        }
    }

    /**
     * The line you slide along: a mark for each version, the thumb snapping to the nearest, and the time
     * of the one under it in a small pane of glass over it. A soft tick as it passes each.
     */
    private class Scrubber(ctx: Context, private val picked: (Int) -> Unit) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeWidth = 4f * d }
        private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeWidth = 1.6f * d }
        private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 13.5f * d; color = Retro.INK }
        private val tag = Glass(13 * d, d, depth = Glass.Depth.FLOAT)
        private val r = RectF()
        private val pos = Motion.settle(0f)
        private val press = Motion.press(0f)
        private var run: Motion.Runner? = null
        private var pressRun: Motion.Runner? = null
        private var index = 0
        private var dragging = false
        private var downX = 0f
        private var downY = 0f
        private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop

        /** What each mark is called (the last is the note now). */
        var times: List<String> = emptyList()
            set(v) { field = v; invalidate() }

        private val pad get() = 18f * d
        private val last get() = (times.size - 1).coerceAtLeast(1)
        private fun xOf(p: Float) = pad + (width - 2 * pad) * (p / last)

        fun set(i: Int) {
            index = i
            pos.snap(i.toFloat())
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            if (times.isEmpty()) return
            val cy = height - 20 * d
            val x0 = pad
            val x1 = width - pad
            val xv = xOf(pos.value)
            track.color = Retro.withAlpha(Retro.INK, 0.16f)
            c.drawLine(x0, cy, x1, cy, track)
            track.color = Retro.MUSTARD
            c.drawLine(xv, cy, x1, cy, track)
            // A mark per version; denser than every 6dp, only some are drawn.
            val every = maxOf(1, (6 * d / ((x1 - x0) / last)).toInt() + 1)
            for (i in 0..last) {
                if (i % every != 0 && i != last) continue
                val x = xOf(i.toFloat())
                val near = abs(i - pos.value) < 0.5f
                tick.color = Retro.withAlpha(Retro.INK, if (near) 0.9f else 0.38f)
                c.drawLine(x, cy - 9 * d, x, cy - 5 * d, tick)
            }
            knob.color = Retro.INK
            c.drawCircle(xv, cy, (9f + 3f * press.value) * d, knob)
            // The time over the thumb, kept on the line's ends.
            val s = times.getOrElse(index) { "" }
            val tw = text.measureText(s)
            val w = tw + 22 * d
            val left = (xv - w / 2f).coerceIn(0f, (width - w).coerceAtLeast(0f))
            r.set(left, 0f, left + w, 28 * d)
            tag.setBounds(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())
            tag.draw(c)
            c.drawText(s, left + 11 * d, r.centerY() - (text.ascent() + text.descent()) / 2f, text)
        }

        private fun pressed(on: Boolean) {
            press.to(if (on) 1f else 0f)
            pressRun?.cancel()
            pressRun = Motion.run(this, press, { invalidate() })
        }

        private fun follow(x: Float) {
            run?.cancel()
            val p = ((x - pad) / (width - 2 * pad)).coerceIn(0f, 1f) * last
            pos.snap(p)
            val i = p.roundToInt().coerceIn(0, times.size - 1)
            if (i != index) {
                index = i
                Buzz.buzz(this, Buzz.Kind.SOFT)
                picked(i)
            }
            invalidate()
        }

        private fun land() {
            pos.to(index.toFloat())
            run?.cancel()
            run = Motion.run(this, pos, { invalidate() })
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (times.size < 2) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    pressed(true)
                    follow(e.x)
                }
                MotionEvent.ACTION_MOVE -> if (dragging) {
                    // Mostly downward: the sheet's own pull-to-close.
                    if (e.y - downY > slop * 3 && e.y - downY > abs(e.x - downX) * 2) { parent?.requestDisallowInterceptTouchEvent(false) }
                    follow(e.x)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    pressed(false)
                    land()
                }
            }
            return true
        }
    }

    companion object {
        /** "Today 14:05", "Yesterday 9:12 am", "Mon 18:30" or "28 Nov 10:00", in the phone's own clock style. */
        fun label(ctx: Context, at: Long, now: Long = System.currentTimeMillis()): String {
            val c = Calendar.getInstance().apply { timeInMillis = at }
            val t = Calendar.getInstance().apply { timeInMillis = now }
            val days = (t.get(Calendar.YEAR) * 400 + t.get(Calendar.DAY_OF_YEAR)) - (c.get(Calendar.YEAR) * 400 + c.get(Calendar.DAY_OF_YEAR))
            val time = if (DateFormat.is24HourFormat(ctx)) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
                else SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(at)).lowercase()
            val day = when (days) {
                0 -> "Today"
                1 -> "Yesterday"
                in 2..6 -> SimpleDateFormat("EEE", Locale.getDefault()).format(Date(at))
                else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(at))
            }
            return "$day $time"
        }
    }
}
