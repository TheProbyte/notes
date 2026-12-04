package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** The note's sheets: its colour, its labels, its reminder. Each rises from the bottom over a frosted page. */
object Sheets {

    private fun show(screen: Screen, s: Sheet): Sheet {
        screen.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        s.open()
        return s
    }

    // ---- Colour ----

    /** Thirteen swatches of lit glass; the current one ringed. Tapping one is the choice, at once. */
    fun colour(host: MainActivity, screen: Screen, current: Int, title: String = "Colour", pick: (Int) -> Unit): Sheet {
        val ctx = host
        val d = ctx.resources.displayMetrics.density
        val s = Sheet(ctx)
        s.body.addView(Ui.title(ctx, title, 24f), Ui.lp(bottom = (6 * d).toInt()))
        val name = Ui.text(ctx, NoteColor.NAMES[current.coerceIn(0, NoteColor.NAMES.size - 1)], 14f, Fonts.body, Retro.DIM)
        s.body.addView(name, Ui.lp(bottom = (16 * d).toInt()))
        s.body.addView(swatches(ctx, current) { i ->
            name.text = NoteColor.NAMES[i]
            pick(i)
            s.postDelayed({ s.close() }, 220)
        }, Ui.lp(bottom = (8 * d).toInt()))
        return show(screen, s)
    }

    /** The note colours as round swatches, flowing onto as many rows as they need; the current one ringed. */
    fun swatches(ctx: Context, current: Int, pick: (Int) -> Unit): View {
        val d = ctx.resources.displayMetrics.density
        val grid = Flow(ctx, (12 * d).toInt(), (12 * d).toInt())
        val all = ArrayList<Swatch>()
        for (i in NoteColor.ALL.indices) {
            val sw = Swatch(ctx, NoteColor.ALL[i], i == current)
            sw.contentDescription = NoteColor.NAMES[i]
            sw.setOnClickListener {
                Buzz.buzz(it, Buzz.Kind.TICK)
                for (o in all) o.on = o === sw
                pick(i)
            }
            Ui.pressable(sw, 0.9f)
            all.add(sw)
            grid.addView(sw)
        }
        return grid
    }

    /** A label's colour as a small lit dot (none: a faint dashed ring), for tapping to choose one. */
    class LabelDot(ctx: Context, color: Int) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dash = android.graphics.DashPathEffect(floatArrayOf(2.5f * d, 2.5f * d), 0f)
        var color = color
            set(v) { field = v; invalidate() }

        override fun onDraw(c: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = 8.5f * d
            val col = NoteColor.ALL.getOrElse(color) { 0 }
            if (col == 0) {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.4f * d
                p.pathEffect = dash
                p.color = Retro.withAlpha(Retro.INK, 0.32f)
                c.drawCircle(cx, cy, r, p)
                p.pathEffect = null
                return
            }
            p.style = Paint.Style.FILL
            p.color = Retro.withAlpha(col, 0.22f)
            c.drawCircle(cx, cy, r + 4 * d, p)
            p.color = col
            c.drawCircle(cx, cy, r, p)
        }
    }

    /** A round of glass lit in a note colour (none: clear glass with a slash). */
    private class Swatch(ctx: Context, private val color: Int, on: Boolean) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        var on = on
            set(v) { field = v; invalidate() }

        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((48 * d).toInt(), (48 * d).toInt())

        override fun onDraw(c: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = 19 * d
            p.style = Paint.Style.FILL
            if (color == 0) {
                p.color = Retro.withAlpha(Retro.INK, 0.06f)
                c.drawCircle(cx, cy, r, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.5f * d
                p.color = Retro.withAlpha(Retro.INK, 0.4f)
                c.drawLine(cx - r * 0.55f, cy + r * 0.55f, cx + r * 0.55f, cy - r * 0.55f, p)
            } else {
                p.shader = android.graphics.RadialGradient(cx, cy - r * 0.4f, r * 1.4f,
                    Retro.blend(color, android.graphics.Color.WHITE, 0.18f), Retro.blend(color, Retro.BG, 0.45f), android.graphics.Shader.TileMode.CLAMP)
                c.drawCircle(cx, cy, r, p)
                p.shader = null
            }
            p.style = Paint.Style.STROKE
            p.strokeWidth = d
            p.color = Retro.withAlpha(Retro.INK, 0.16f)
            c.drawCircle(cx, cy, r, p)
            if (on) {
                p.strokeWidth = 2.2f * d
                p.color = Retro.INK
                c.drawCircle(cx, cy, r + 3.5f * d, p)
            }
        }
    }

    // ---- Labels ----

    /**
     * Labels for [notes]: each one a row with a tick (ticked if every note has it) and its colour on the
     * right (tap it to choose one); a new one is typed at the bottom. [done] once something changed,
     * for the notes to be kept.
     */
    fun labels(host: MainActivity, screen: Screen, notes: List<Note>, done: () -> Unit): Sheet {
        val ctx = host
        val d = ctx.resources.displayMetrics.density
        val s = Sheet(ctx)
        s.body.addView(Ui.title(ctx, "Labels", 24f), Ui.lp(bottom = (12 * d).toInt()))
        val list = Ui.vbox(ctx)
        val scroll = Ui.scroller(ctx, list)
        s.body.addView(scroll, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))

        fun row(name: String): View {
            val r = Ui.hbox(ctx)
            r.gravity = Gravity.CENTER_VERTICAL
            r.setPadding((4 * d).toInt(), 0, (4 * d).toInt(), 0)
            val check = CheckCircle(ctx)
            check.set(notes.all { n -> n.labels.any { it.equals(name, true) } }, animate = false)
            r.addView(check, LinearLayout.LayoutParams((40 * d).toInt(), (48 * d).toInt()))
            r.addView(Ui.text(ctx, name, 16f), LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (8 * d).toInt() })
            val dot = LabelDot(ctx, Store.labelColor(name))
            dot.contentDescription = "Colour for $name"
            dot.setOnClickListener {
                Buzz.buzz(it, Buzz.Kind.TICK)
                colour(host, screen, Store.labelColor(name), "Colour for $name") { c -> Store.setLabelColor(name, c); dot.color = c; done() }
            }
            Ui.pressable(dot, 0.88f)
            r.addView(dot, LinearLayout.LayoutParams((44 * d).toInt(), (48 * d).toInt()))
            Ui.pressable(r, 0.98f)
            r.setOnClickListener {
                val on = !check.checked
                check.set(on, animate = true)
                Buzz.buzz(it, Buzz.Kind.TICK)
                for (n in notes) {
                    n.labels.removeAll { l -> l.equals(name, true) }
                    if (on) n.labels.add(name)
                }
                done()
            }
            return r
        }

        fun fill() {
            list.removeAllViews()
            if (Store.labels.isEmpty()) list.addView(Ui.text(ctx, "No labels yet. Make one below", 14f, Fonts.body, Retro.DIM), Ui.lp(bottom = (8 * d).toInt()))
            for (l in Store.labels) list.addView(row(l), Ui.lp())
        }
        fill()
        // Long lists scroll; the sheet stays below two thirds of the screen.
        scroll.post {
            val most = (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt()
            if (scroll.height > most) scroll.layoutParams = scroll.layoutParams.apply { height = most }
        }

        val field = Ui.input(ctx, "New label")
        field.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
        fun add() {
            val name = field.text.toString().trim()
            if (name.isEmpty()) return
            val made = Store.addLabel(name) ?: name
            for (n in notes) if (n.labels.none { it.equals(made, true) }) n.labels.add(made)
            field.setText("")
            fill()
            done()
            Buzz.buzz(field, Buzz.Kind.CONFIRM)
        }
        field.setOnEditorActionListener { _, _, _ -> add(); true }
        val addBtn = RoundButton(ctx, Glyphs.G.PLUS, filled = true) { add() }.apply { size = 44 }
        val pill = Ui.pill(ctx, null, field, addBtn)
        pill.setPadding((16 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
        s.body.addView(pill, Ui.lp(top = (12 * d).toInt()))
        return show(screen, s)
    }

    // ---- Reminder ----

    /**
     * When to be reminded: a few quick choices, or a day from the row of the next 2 months, an hour on the
     * slider and a quarter past, half past or quarter to; and how often. [done] once it's set (or removed); the note's own [Note.remindAt] holds it.
     */
    fun reminder(host: MainActivity, screen: Screen, note: Note, done: () -> Unit): Sheet {
        val ctx = host
        val d = ctx.resources.displayMetrics.density
        val s = Sheet(ctx)
        val now = Calendar.getInstance()
        val start = Calendar.getInstance().apply {
            if (note.remindAt > 0) timeInMillis = note.remindAt
            else { add(Calendar.HOUR_OF_DAY, 1); set(Calendar.MINUTE, 0) }
        }
        var day = Math.round((midnight(start) - midnight(now)) / 86_400_000.0).toInt().coerceIn(0, 365)
        var minute = start.get(Calendar.HOUR_OF_DAY) * 60 + start.get(Calendar.MINUTE)
        var repeat = note.repeat
        // Every how many days or weeks, and a weekly one's weekdays (until you touch them, the chosen day's).
        var every = if (note.remindAt > 0) note.repeatEvery else 1
        var days = if (note.remindAt > 0) Repeat.days(note.repeat, note.repeatDays) else 0
        var daysTouched = days != 0

        s.body.addView(Ui.title(ctx, "Remind me", 24f), Ui.lp(bottom = (4 * d).toInt()))
        val when_ = Ui.text(ctx, "", 15f, Fonts.bodyMedium, Retro.MUSTARD)
        s.body.addView(when_)
        // A repeating one also says when it comes next.
        val next = Ui.text(ctx, "", 13f, Fonts.body, Retro.DIM)
        s.body.addView(next)
        val gapUnder = View(ctx)
        s.body.addView(gapUnder, Ui.lp(h = (12 * d).toInt()))

        fun at(): Long = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, day)
            set(Calendar.HOUR_OF_DAY, minute / 60); set(Calendar.MINUTE, minute % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        fun dayBit(): Int = Repeat.bit(Calendar.getInstance().apply { timeInMillis = at() })
        // Only the chosen day's own weekday is the same as a plain weekly reminder (kept as one, as before).
        fun savedDays(): Int = Repeat.days(repeat, days).let { if (it == dayBit()) 0 else it }
        fun savedEvery(): Int = if (repeat == Repeat.DAILY || repeat == Repeat.WEEKLY) every else 1
        fun first(): Long = Repeat.align(at(), repeat, savedDays())

        fun say() {
            val now = System.currentTimeMillis()
            val t = first()
            val passed = t < now && repeat == Repeat.NONE
            when_.text = when {
                passed -> "That time has passed"
                repeat == Repeat.NONE -> Reminders.describe(t, repeat)
                else -> Reminders.repeating(t, repeat, savedEvery(), savedDays())
            }
            when_.setTextColor(if (passed) Reminders.PAST else Retro.MUSTARD)
            next.visibility = if (repeat == Repeat.NONE) View.GONE else View.VISIBLE
            if (repeat != Repeat.NONE) next.text = "Next: " + Reminders.describe(Repeat.next(t, repeat, now, savedEvery(), savedDays()), Repeat.NONE, now)
        }

        // A weekly reminder's weekday follows the day until you choose weekdays yourself.
        var dayMoved: () -> Unit = {}

        // Days: the next 2 months (further, if the reminder is already set further out), one pill each.
        val shown = maxOf(60, day + 1)
        val dayRow = Ui.pills(ctx, (0 until shown).map { dayName(it) }, day) { v -> day = v; dayMoved(); say() }
        // Minutes: on the quarter hours, plus the minute it's set to now if that's in between.
        val quarters = (listOf(0, 15, 30, 45) + listOf(minute % 60)).distinct().sorted()
        lateinit var minuteRow: android.widget.HorizontalScrollView
        lateinit var hourSlider: View
        fun pillsOf(v: android.widget.HorizontalScrollView) = v.getChildAt(0) as PillRow
        fun showDay() {
            pillsOf(dayRow).choose(day)
            dayRow.post { pillsOf(dayRow).getChildAt(day)?.let { c -> dayRow.smoothScrollTo((c.left - 40 * d).toInt().coerceAtLeast(0), 0) } }
        }
        fun showTime() {
            val sl = hourSlider.tag as GlassSlider
            sl.set(minute / 60)
            (sl.tag as android.widget.TextView).text = timeName(minute)
        }
        // Quick picks.
        val quick = Flow(ctx, (8 * d).toInt(), (8 * d).toInt())
        fun pick(label: String, dd: Int, mm: Int) {
            val c = Chip(ctx, label, Glyphs.G.CLOCK) {
                day = dd; minute = mm
                dayMoved()
                showDay()
                showTime()
                pillsOf(minuteRow).choose(quarters.indexOf(minute % 60).coerceAtLeast(0))
                say()
            }
            quick.addView(c)
        }
        val hour = now.get(Calendar.HOUR_OF_DAY)
        if (hour < 17) pick("This evening", 0, 18 * 60)
        pick("Tomorrow morning", 1, 8 * 60)
        val toMonday = ((Calendar.MONDAY - now.get(Calendar.DAY_OF_WEEK) + 7) % 7).let { if (it == 0) 7 else it }
        pick("Next week", toMonday, 8 * 60)
        s.body.addView(quick, Ui.lp(bottom = (6 * d).toInt()))

        s.body.addView(Ui.label(ctx, "Day"), Ui.lp(top = (10 * d).toInt(), bottom = (8 * d).toInt()))
        s.body.addView(dayRow, Ui.lp())
        dayRow.post { showDay() }
        hourSlider = slider(ctx, "Time", 0, 23, minute / 60, { h -> timeName(h * 60 + minute % 60) }) { h -> minute = h * 60 + minute % 60; say() }
        s.body.addView(hourSlider, Ui.lp())
        minuteRow = Ui.pills(ctx, quarters.map { ":" + it.toString().padStart(2, '0') }, quarters.indexOf(minute % 60)) { i ->
            minute = minute / 60 * 60 + quarters[i]
            // The time over the slider follows.
            showTime()
            say()
        }
        s.body.addView(minuteRow, Ui.lp(top = (4 * d).toInt()))

        s.body.addView(Ui.label(ctx, "Repeat"), Ui.lp(top = (16 * d).toInt(), bottom = (8 * d).toInt()))
        // Weekly: which weekdays. Daily or weekly: every how many.
        val weekdays = DayPicks(ctx, days) { m -> days = m; daysTouched = true; say() }
        val everyText = Ui.text(ctx, "", 15f, Fonts.body, Retro.INK)
        fun sayEvery() {
            val unit = if (repeat == Repeat.DAILY) "day" else "week"
            everyText.text = if (every == 1) "Every $unit" else "Every $every ${unit}s"
        }
        val most = { if (repeat == Repeat.DAILY) 30 else 8 }
        val everyRow = Ui.hbox(ctx).apply {
            addView(everyText, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            addView(RoundButton(ctx, Glyphs.G.MINUS) { if (every > 1) { every--; sayEvery(); say() } else Ui.shake(everyText) }.apply { size = 40 })
            addView(RoundButton(ctx, Glyphs.G.PLUS) { if (every < most()) { every++; sayEvery(); say() } else Ui.shake(everyText) }.apply { size = 40 },
                LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (8 * d).toInt() })
        }
        fun showRepeatRows(animate: Boolean) {
            val wk = repeat == Repeat.WEEKLY
            val ev = repeat == Repeat.DAILY || repeat == Repeat.WEEKLY
            if (wk && !daysTouched) days = dayBit()
            weekdays.set(days)
            sayEvery()
            if (animate) { Motion.show(weekdays, wk, 8f); Motion.show(everyRow, ev, 8f) }
            else { weekdays.visibility = if (wk) View.VISIBLE else View.GONE; everyRow.visibility = if (ev) View.VISIBLE else View.GONE }
        }
        s.body.addView(Ui.pills(ctx, Repeat.NAMES, repeat) { i ->
            if (i != repeat) every = 1
            repeat = i
            showRepeatRows(true)
            say()
        }, Ui.lp())
        s.body.addView(weekdays, Ui.lp(top = (12 * d).toInt(), h = (44 * d).toInt()))
        s.body.addView(everyRow, Ui.lp(top = (10 * d).toInt()))
        showRepeatRows(false)
        dayMoved = { if (repeat == Repeat.WEEKLY && !daysTouched) { days = dayBit(); weekdays.set(days) } }
        s.body.addView(View(ctx), Ui.lp(h = (18 * d).toInt()))

        val row = Ui.hbox(ctx)
        if (note.remindAt > 0) {
            row.addView(Ui.button(ctx, "Remove", glyph = Glyphs.G.CLOSE) {
                val was = note.reminder()
                note.clearReminder()
                done()
                s.close()
                host.undo.show("Reminder removed") { note.putReminder(was); done() }
            }, LinearLayout.LayoutParams(0, (52 * d).toInt(), 1f).apply { rightMargin = (10 * d).toInt() })
        }
        row.addView(Ui.button(ctx, "Save", filled = true, glyph = Glyphs.G.BELL) {
            val now = System.currentTimeMillis()
            val t = first()
            if (t < now && repeat == Repeat.NONE) { Ui.shake(when_); Buzz.buzz(when_, Buzz.Kind.REJECT); return@button }
            note.repeat = repeat
            note.repeatEvery = savedEvery()
            note.repeatDays = savedDays()
            note.remindAt = if (t < now) Repeat.next(t, repeat, now, note.repeatEvery, note.repeatDays) else t
            done()
            s.close()
        }, LinearLayout.LayoutParams(0, (52 * d).toInt(), 1f))
        s.body.addView(row, Ui.lp())
        say()
        return show(screen, s)
    }

    /**
     * The 7 weekdays, Monday first, as round glass you tap to choose (at least one stays chosen); a chosen
     * one fills with mustard on the press spring.
     */
    class DayPicks(ctx: Context, mask: Int, private val onChange: (Int) -> Unit) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 14f * d; textAlign = Paint.Align.CENTER }
        private val lit = Array(7) { i -> Motion.press(if (mask and (1 shl i) != 0) 1f else 0f) }
        private val clock = Motion.Clock()
        private var moving = false
        var mask = mask
            private set

        init {
            isClickable = true
            contentDescription = "Weekdays"
        }

        fun set(m: Int) {
            mask = m
            for (i in 0..6) lit[i].to(if (m and (1 shl i) != 0) 1f else 0f)
            go()
        }

        private fun go() { if (!moving) { moving = true; clock.rest(); postInvalidateOnAnimation() } }

        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            if (e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                val i = (e.x / width * 7).toInt().coerceIn(0, 6)
                val m = mask xor (1 shl i)
                if (m == 0) { Ui.shake(this); return true }
                Buzz.buzz(this, Buzz.Kind.TICK)
                set(m)
                onChange(m)
            }
            return true
        }

        override fun onDraw(c: Canvas) {
            val dt = clock.dt()
            var still = true
            val cell = width / 7f
            val r = minOf(cell / 2f - 3 * d, height / 2f - 2 * d)
            val cy = height / 2f
            for (i in 0..6) {
                if (lit[i].step(dt, clock.nowMs)) still = false
                val k = lit[i].value
                val cx = cell * i + cell / 2f
                val rr = r * (0.92f + 0.08f * k)
                p.style = Paint.Style.FILL
                p.color = Retro.blend(Retro.withAlpha(Retro.INK, 0.07f), Retro.withAlpha(Retro.MUSTARD, 0.42f), k.coerceIn(0f, 1f))
                c.drawCircle(cx, cy, rr, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = d
                p.color = Retro.withAlpha(Retro.blend(Retro.INK, Retro.MUSTARD, k.coerceIn(0f, 1f)), 0.18f + 0.4f * k.coerceIn(0f, 1f))
                c.drawCircle(cx, cy, rr, p)
                text.color = Retro.blend(Retro.withAlpha(Retro.INK, 0.8f), Lens.on(Retro.MUSTARD), k.coerceIn(0f, 1f))
                c.drawText(Repeat.DAYS[i].take(2), cx, cy + text.textSize * 0.35f, text)
            }
            if (still) moving = false else postInvalidateOnAnimation()
        }
    }

    /** A captioned slider whose [GlassSlider] is kept in its tag, so quick picks can move it. */
    private fun slider(ctx: Context, name: String, min: Int, max: Int, current: Int, format: (Int) -> String, onChange: (Int) -> Unit): View {
        val box = Ui.vbox(ctx)
        val d = ctx.resources.displayMetrics.density
        box.setPadding(0, (10 * d).toInt(), 0, 0)
        val head = Ui.hbox(ctx)
        head.addView(Ui.label(ctx, name), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        val value = Ui.text(ctx, format(current), 13f, Fonts.bodyMedium)
        head.addView(value)
        box.addView(head)
        val sl = GlassSlider(ctx, min, max, current) { v, _ -> value.text = format(v); onChange(v) }
        box.addView(sl, Ui.lp(h = (36 * d).toInt()))
        box.tag = sl
        sl.tag = value
        return box
    }

    @SuppressLint("SimpleDateFormat")
    private fun dayName(offset: Int): String = when (offset) {
        0 -> "Today"
        1 -> "Tomorrow"
        else -> SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, offset) }.time)
    }

    private fun timeName(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "$h12:${m.toString().padStart(2, '0')} ${if (h < 12) "am" else "pm"}"
    }

    private fun midnight(c: Calendar): Long = (c.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
