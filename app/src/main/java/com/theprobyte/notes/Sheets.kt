package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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

    /** The note colours as round swatches, flowing onto as many rows as they need (or in [oneRow]); the current one ringed. */
    fun swatches(ctx: Context, current: Int, oneRow: Boolean = false, pick: (Int) -> Unit): View {
        val d = ctx.resources.displayMetrics.density
        // Two even rows of 7 and 6 (the second centred under the first), or one sliding row.
        val grid: ViewGroup = if (oneRow) Ui.hbox(ctx) else Ui.vbox(ctx)
        val per = 7
        fun rowFor(i: Int): android.widget.LinearLayout {
            val r = i / per
            while (grid.childCount <= r) {
                val line = Ui.hbox(ctx)
                val left = NoteColor.ALL.size - (grid.childCount * per)
                if (left < per) line.addView(View(ctx), android.widget.LinearLayout.LayoutParams(0, 1, (per - left) / 2f))
                grid.addView(line, android.widget.LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP).apply { if (grid.childCount > 0) topMargin = (12 * d).toInt() })
            }
            return grid.getChildAt(r) as android.widget.LinearLayout
        }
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
            if (oneRow) grid.addView(sw, android.widget.LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { if (i > 0) leftMargin = (8 * d).toInt() })
            else rowFor(i).addView(android.widget.FrameLayout(ctx).apply { addView(sw, android.widget.FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, android.view.Gravity.CENTER)) },
                android.widget.LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        }
        if (!oneRow) (grid.getChildAt(grid.childCount - 1) as? android.widget.LinearLayout)?.let { last ->
            val left = NoteColor.ALL.size % per
            if (left != 0) last.addView(View(ctx), android.widget.LinearLayout.LayoutParams(0, 1, (per - left) / 2f))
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

        override fun onMeasure(w: Int, h: Int) {
            // 48dp, a little less where 7 across needs it.
            val room = if (MeasureSpec.getMode(w) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(w)
            val s = minOf((48 * d).toInt(), room)
            setMeasuredDimension(s, s)
        }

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

    // ---- Rename ----

    /** A new title for [note], typed in a field that starts with the one it has. [done] gets what was typed. */
    fun rename(host: MainActivity, screen: Screen, note: Note, done: (String) -> Unit): Sheet {
        val ctx = host
        val d = ctx.resources.displayMetrics.density
        val s = Sheet(ctx)
        s.body.addView(Ui.title(ctx, "Rename", 24f), Ui.lp(bottom = (12 * d).toInt()))
        val field = Ui.input(ctx, "Title")
        field.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        field.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN or
            android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        field.setText(note.title)
        field.setSelection(field.text.length)
        var kept = false
        fun keep() {
            if (kept) return
            kept = true
            Buzz.buzz(field, Buzz.Kind.CONFIRM)
            host.hideKeyboard()
            done(field.text.toString().trim())
            s.close()
        }
        field.setOnEditorActionListener { _, _, _ -> keep(); true }
        val ok = RoundButton(ctx, Glyphs.G.CHECK, filled = true) { keep() }.apply { size = 44; contentDescription = "Keep this title" }
        val pill = Ui.pill(ctx, null, field, ok)
        pill.setPadding((16 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
        s.body.addView(pill, Ui.lp())
        show(screen, s)
        field.post { host.showKeyboard(field) }
        return s
    }

    // ---- Reminder ----

    /**
     * When to be reminded: a few quick choices, or a day on the month grid, an hour on the slider and
     * the minutes in 5s; and how often (on which weekdays, every how many days or weeks). [done] once it's set (or removed); the note's own [Note.remindAt] holds it.
     */
    fun reminder(host: MainActivity, screen: Screen, note: Note, done: () -> Unit): Sheet {
        val ctx = host
        val d = ctx.resources.displayMetrics.density
        val s = Sheet(ctx)
        val now = Calendar.getInstance()
        // Everything but Save and Remove scrolls, if the screen is too short for it all.
        val col = Ui.vbox(ctx)
        val scroll = Ui.scroller(ctx, col).apply {
            isFillViewport = false
            // What's further down fades out above Save, so it's plain there's more.
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength((40 * d).toInt())
        }
        val start = Calendar.getInstance().apply {
            if (note.remindAt > 0) timeInMillis = note.remindAt
            else { add(Calendar.HOUR_OF_DAY, 1); set(Calendar.MINUTE, 0) }
        }
        var day = Math.round((midnight(start) - midnight(now)) / 86_400_000.0).toInt().coerceIn(0, 3650)
        var minute = start.get(Calendar.HOUR_OF_DAY) * 60 + start.get(Calendar.MINUTE)
        var repeat = note.repeat
        // Every how many days or weeks, and a weekly one's weekdays (until you touch them, the chosen day's).
        var every = if (note.remindAt > 0) note.repeatEvery else 1
        var days = if (note.remindAt > 0) Repeat.days(note.repeat, note.repeatDays) else 0
        var daysTouched = days != 0

        col.addView(Ui.title(ctx, "Remind me", 24f), Ui.lp(bottom = (4 * d).toInt()))
        val when_ = Ui.text(ctx, "", 15f, Fonts.bodyMedium, Retro.MUSTARD)
        col.addView(when_)
        // A repeating one also says when it comes next.
        val next = Ui.text(ctx, "", 13f, Fonts.body, Retro.DIM)
        col.addView(next)
        val gapUnder = View(ctx)
        col.addView(gapUnder, Ui.lp(h = (12 * d).toInt()))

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

        // Days: a month at a time, as far ahead as you like.
        val grid = MonthGrid(ctx, day) { v -> day = v; dayMoved(); say() }
        // Minutes: every 5, plus the minute it's set to now if that's in between (a time typed in a note).
        val fives = ((0 until 60 step 5).toList() + listOf(minute % 60)).distinct().sorted()
        lateinit var minuteRow: android.widget.HorizontalScrollView
        lateinit var hourSlider: View
        fun pillsOf(v: android.widget.HorizontalScrollView) = v.getChildAt(0) as PillRow
        fun showDay() = grid.choose(day)
        fun showMinute() {
            val i = fives.indexOf(minute % 60).coerceAtLeast(0)
            pillsOf(minuteRow).choose(i)
            minuteRow.post { pillsOf(minuteRow).getChildAt(i)?.let { c -> minuteRow.smoothScrollTo((c.left - 60 * d).toInt().coerceAtLeast(0), 0) } }
        }
        fun showTime() {
            val sl = hourSlider.tag as GlassSlider
            sl.set(minute / 60)
            (sl.tag as android.widget.TextView).text = timeName(minute)
        }
        // Quick picks.
        // On one line that slides sideways, so the calendar and Repeat come up higher.
        val quick = Ui.hbox(ctx)
        fun pick(label: String, dd: Int, mm: Int) {
            val c = Chip(ctx, label, Glyphs.G.CLOCK) {
                day = dd; minute = mm
                dayMoved()
                showDay()
                showTime()
                showMinute()
                say()
            }
            quick.addView(c, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { if (quick.childCount > 0) leftMargin = (8 * d).toInt() })
        }
        val hour = now.get(Calendar.HOUR_OF_DAY)
        if (hour < 17) pick("This evening", 0, 18 * 60)
        pick("Tomorrow morning", 1, 8 * 60)
        val toMonday = ((Calendar.MONDAY - now.get(Calendar.DAY_OF_WEEK) + 7) % 7).let { if (it == 0) 7 else it }
        pick("Next week", toMonday, 8 * 60)
        col.addView(android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(quick)
        }, Ui.lp(bottom = (6 * d).toInt()))

        col.addView(grid, Ui.lp(top = (8 * d).toInt()))
        hourSlider = slider(ctx, "Time", 0, 23, minute / 60, { h -> timeName(h * 60 + minute % 60) }) { h -> minute = h * 60 + minute % 60; say() }
        col.addView(hourSlider, Ui.lp())
        minuteRow = Ui.pills(ctx, fives.map { ":" + it.toString().padStart(2, '0') }, fives.indexOf(minute % 60)) { i ->
            minute = minute / 60 * 60 + fives[i]
            // The time over the slider follows.
            showTime()
            say()
        }
        col.addView(minuteRow, Ui.lp(top = (4 * d).toInt()))
        minuteRow.post { showMinute() }

        col.addView(Ui.label(ctx, "Repeat"), Ui.lp(top = (16 * d).toInt(), bottom = (8 * d).toInt()))
        // Weekly: which weekdays. Daily or weekly: every how many.
        val weekdays = DayPicks(ctx, days) { m -> days = m; daysTouched = true; say() }
        val everyText = Ui.text(ctx, "", 15f, Fonts.body, Retro.INK).apply { fontFeatureSettings = "tnum" }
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
        // A list that comes round again can start fresh each time (on unless you turned it off).
        var untick = if (note.remindAt > 0 && note.repeat != Repeat.NONE) note.untick else true
        val untickRow = Ui.row(ctx, "Untick the list each time", "Ready to tick again when it comes round", Toggle(ctx, untick) { v -> untick = v })
        fun showRepeatRows(animate: Boolean) {
            val wk = repeat == Repeat.WEEKLY
            val ev = repeat == Repeat.DAILY || repeat == Repeat.WEEKLY
            val un = repeat != Repeat.NONE && note.hasList
            if (animate) Motion.show(untickRow, un, 8f) else untickRow.visibility = if (un) View.VISIBLE else View.GONE
            if (wk && !daysTouched) days = dayBit()
            weekdays.set(days)
            sayEvery()
            if (animate) { Motion.show(weekdays, wk, 8f); Motion.show(everyRow, ev, 8f) }
            else { weekdays.visibility = if (wk) View.VISIBLE else View.GONE; everyRow.visibility = if (ev) View.VISIBLE else View.GONE }
        }
        col.addView(Ui.pills(ctx, Repeat.NAMES, repeat) { i ->
            if (i != repeat) every = 1
            repeat = i
            showRepeatRows(true)
            say()
        }, Ui.lp())
        col.addView(weekdays, Ui.lp(top = (12 * d).toInt(), h = (44 * d).toInt()))
        col.addView(everyRow, Ui.lp(top = (10 * d).toInt()))
        col.addView(untickRow, Ui.lp(top = (4 * d).toInt()))
        showRepeatRows(false)
        dayMoved = { if (repeat == Repeat.WEEKLY && !daysTouched) { days = dayBit(); weekdays.set(days) } }
        col.addView(View(ctx), Ui.lp(h = (18 * d).toInt()))

        s.body.addView(scroll, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        scroll.post {
            val most = (ctx.resources.displayMetrics.heightPixels * 0.72f).toInt()
            if (scroll.height > most) scroll.layoutParams = scroll.layoutParams.apply { height = most }
        }
        val row = Ui.hbox(ctx)
        if (note.remindAt > 0) {
            row.addView(Ui.button(ctx, "Remove", glyph = Glyphs.G.CLOSE) {
                val was = note.reminder()
                note.clearReminder()
                done()
                s.close()
                host.undo.show("Reminder taken off") { note.putReminder(was); done() }
            }, LinearLayout.LayoutParams(0, (52 * d).toInt(), 1f).apply { rightMargin = (10 * d).toInt() })
        }
        row.addView(Ui.button(ctx, "Save", filled = true, glyph = Glyphs.G.BELL) {
            val now = System.currentTimeMillis()
            val t = first()
            if (t < now && repeat == Repeat.NONE) { Ui.shake(when_); Buzz.buzz(when_, Buzz.Kind.REJECT); return@button }
            note.repeat = repeat
            note.repeatEvery = savedEvery()
            note.repeatDays = savedDays()
            note.untick = repeat != Repeat.NONE && note.hasList && untick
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

    /**
     * A month of days on glass, Monday first: the month's name with arrows to the next and the one before
     * (or swipe sideways), today ringed, days gone by faint, and the chosen day lit in mustard, the light
     * gliding to a new day on the house spring. [day] and what [onPick] hears are days from today.
     */
    class MonthGrid(ctx: Context, day: Int, private val onPick: (Int) -> Unit) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 15f * d; textAlign = Paint.Align.CENTER }
        private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.display; textSize = 19f * d; color = Retro.INK }
        private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 11f * d; textAlign = Paint.Align.CENTER; color = Retro.DIM; letterSpacing = 0.1f }
        private val arrow = android.graphics.Path()
        private val clock = Motion.Clock()
        private var moving = false
        private val today = Calendar.getInstance()
        private val todayNum = Repeat.dayNumber(today)
        /** Months from this one that's showing. */
        private var month = 0
        private var chosen = day
        // The light: where it is (cell column and row, in this month's grid), how lit, and the month sliding in.
        private val lx = Motion.follow(0f)
        private val ly = Motion.follow(0f)
        private val lit = Motion.pop(1f)
        private val slide = Motion.settle(0f)
        private val headH = 44 * d
        private val namesH = 24 * d
        private val rowH = 40 * d
        private val work = Calendar.getInstance()
        private var downX = 0f
        private var downY = 0f
        private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
        private var name = ""

        init {
            isClickable = true
            month = monthOf(day)
            name = monthName()
            place(snap = true)
        }

        // As many weeks as the month shown needs (5 mostly, sometimes 4 or 6), so no empty row pushes the rest down.
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (headH + namesH + rowH * weeksOf(month)).toInt())

        private fun weeksOf(m: Int): Int {
            work.timeInMillis = today.timeInMillis
            work.set(Calendar.DAY_OF_MONTH, 1)
            work.add(Calendar.MONTH, m)
            val lead = (work.get(Calendar.DAY_OF_WEEK) + 5) % 7
            return (lead + work.getActualMaximum(Calendar.DAY_OF_MONTH) + 6) / 7
        }

        /** The first day shown in month [m]'s grid (the Monday on or before its 1st), as days from today, and how many days it has. */
        private fun firstCell(m: Int): Int {
            work.timeInMillis = today.timeInMillis
            work.set(Calendar.DAY_OF_MONTH, 1)
            work.add(Calendar.MONTH, m)
            val lead = (work.get(Calendar.DAY_OF_WEEK) + 5) % 7
            return (Repeat.dayNumber(work) - todayNum).toInt() - lead
        }

        private fun lengthOf(m: Int): Int {
            work.timeInMillis = today.timeInMillis
            work.set(Calendar.DAY_OF_MONTH, 1)
            work.add(Calendar.MONTH, m)
            return work.getActualMaximum(Calendar.DAY_OF_MONTH)
        }

        private fun monthOf(offset: Int): Int {
            work.timeInMillis = today.timeInMillis
            work.add(Calendar.DAY_OF_YEAR, offset)
            return (work.get(Calendar.YEAR) - today.get(Calendar.YEAR)) * 12 + work.get(Calendar.MONTH) - today.get(Calendar.MONTH)
        }

        /** Shows the month [day] is in, and lights it. */
        fun choose(day: Int) {
            chosen = day
            val m = monthOf(day)
            if (m != month) turn(m - month) else place(snap = false)
        }

        private fun place(snap: Boolean) {
            val cell = chosen - firstCell(month)
            val inMonth = monthOf(chosen) == month
            val col = (cell % 7).toFloat()
            val row = (cell / 7).toFloat()
            if (snap || lit.value < 0.05f) { lx.snap(col); ly.snap(row) } else { lx.to(col); ly.to(row) }
            lit.to(if (inMonth) 1f else 0f)
            if (snap && inMonth) lit.snap(1f)
            go()
        }

        private fun turn(by: Int) {
            val to = (month + by).coerceIn(0, 120)
            if (to == month) { Ui.shake(this); return }
            Buzz.buzz(this, Buzz.Kind.SOFT)
            if (weeksOf(to) != weeksOf(month)) requestLayout()
            slide.snap(if (to > month) 1f else -1f)
            slide.to(0f)
            month = to
            lit.snap(0f)
            place(snap = true)
            lit.snap(0f)
            lit.to(if (monthOf(chosen) == month) 1f else 0f)
            name = monthName()
            contentDescription = name
            go()
        }

        private fun monthName(): String {
            work.timeInMillis = today.timeInMillis
            work.set(Calendar.DAY_OF_MONTH, 1)
            work.add(Calendar.MONTH, month)
            val f = if (work.get(Calendar.YEAR) == today.get(Calendar.YEAR)) "MMMM" else "MMMM yyyy"
            return SimpleDateFormat(f, Locale.getDefault()).format(work.time)
        }

        private fun go() { if (!moving) { moving = true; clock.rest(); postInvalidateOnAnimation() } }

        /** For screenshots: next month, and a day in its third week chosen. */
        fun demoNext() {
            turn(1)
            val offset = firstCell(month) + 2 * 7 + 3
            chosen = offset
            place(snap = false)
            onPick(offset)
        }

        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; parent?.requestDisallowInterceptTouchEvent(false) }
                android.view.MotionEvent.ACTION_MOVE -> if (kotlin.math.abs(e.x - downX) > slop * 2 && kotlin.math.abs(e.x - downX) > kotlin.math.abs(e.y - downY)) parent?.requestDisallowInterceptTouchEvent(true)
                android.view.MotionEvent.ACTION_UP -> {
                    val dx = e.x - downX
                    if (kotlin.math.abs(dx) > 48 * d && kotlin.math.abs(dx) > kotlin.math.abs(e.y - downY)) { turn(if (dx < 0) 1 else -1); return true }
                    if (kotlin.math.abs(dx) > slop || kotlin.math.abs(e.y - downY) > slop) return true
                    tap(e.x, e.y)
                }
            }
            return true
        }

        private fun tap(x: Float, y: Float) {
            if (y < headH) {
                // The arrows, at the right.
                if (x > width - 48 * d) turn(1) else if (x > width - 96 * d) turn(-1)
                return
            }
            if (y < headH + namesH) return
            val col = (x / (width / 7f)).toInt().coerceIn(0, 6)
            val row = ((y - headH - namesH) / rowH).toInt().coerceIn(0, 5)
            val offset = firstCell(month) + row * 7 + col
            if (monthOf(offset) != month) return
            if (offset < 0) { Ui.shake(this); return }
            Buzz.buzz(this, Buzz.Kind.TICK)
            chosen = offset
            place(snap = false)
            onPick(offset)
        }

        override fun onDraw(c: Canvas) {
            val dt = clock.dt()
            val now = clock.nowMs
            var still = !lx.step(dt, now)
            still = !ly.step(dt, now) && still
            still = !lit.step(dt, now) && still
            still = !slide.step(dt, now) && still
            val cw = width / 7f
            // The month's name, and the arrows.
            c.drawText(name, 6 * d, headH / 2f + head.textSize * 0.36f, head)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2f * d
            p.strokeCap = Paint.Cap.ROUND
            p.strokeJoin = Paint.Join.ROUND
            for (k in 0..1) {
                val cx = width - 24 * d - k * 48 * d
                val cy = headH / 2f
                val dir = if (k == 0) 1f else -1f
                p.color = if (k == 1 && month == 0) Retro.withAlpha(Retro.INK, 0.2f) else Retro.withAlpha(Retro.INK, 0.75f)
                arrow.reset()
                arrow.moveTo(cx - 3.5f * d * dir, cy - 7 * d)
                arrow.lineTo(cx + 3.5f * d * dir, cy)
                arrow.lineTo(cx - 3.5f * d * dir, cy + 7 * d)
                c.drawPath(arrow, p)
            }
            for (i in 0..6) c.drawText(Repeat.DAYS[i].take(1), cw * i + cw / 2f, headH + namesH / 2f + small.textSize * 0.35f, small)
            // The days slide in sideways with the month.
            val sx = slide.value * width * 0.35f
            val fade = 1f - kotlin.math.abs(slide.value).coerceIn(0f, 1f)
            c.save()
            c.translate(sx, 0f)
            val top = headH + namesH
            val r = minOf(cw, rowH) / 2f - 3 * d
            val k = lit.value.coerceIn(0f, 1.2f)
            if (k > 0.01f) {
                val cx = cw * lx.value + cw / 2f
                val cy = top + rowH * ly.value + rowH / 2f
                p.style = Paint.Style.FILL
                p.color = Retro.withAlpha(Retro.MUSTARD, 0.42f * fade * k.coerceAtMost(1f))
                c.drawCircle(cx, cy, r * k, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = d
                p.color = Retro.withAlpha(Retro.MUSTARD, 0.7f * fade * k.coerceAtMost(1f))
                c.drawCircle(cx, cy, r * k, p)
            }
            val first = firstCell(month)
            val len = lengthOf(month)
            var n = 0
            for (cell in 0 until 42) {
                val offset = first + cell
                if (monthOf(offset) != month) continue
                n++
                val cx = cw * (cell % 7) + cw / 2f
                val cy = top + rowH * (cell / 7) + rowH / 2f
                val gone = offset < 0
                num.typeface = if (offset == chosen || offset == 0) Fonts.bodyMedium else Fonts.body
                num.color = when {
                    offset == chosen && k > 0.5f -> Lens.on(Retro.MUSTARD)
                    gone -> Retro.withAlpha(Retro.INK, 0.22f)
                    offset == 0 -> Retro.MUSTARD
                    else -> Retro.withAlpha(Retro.INK, 0.86f)
                }
                num.alpha = (num.alpha * fade).toInt()
                c.drawText(n.toString(), cx, cy + num.textSize * 0.35f, num)
                if (offset == 0 && offset != chosen) {
                    // Today: a thin ring.
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 1.2f * d
                    p.color = Retro.withAlpha(Retro.MUSTARD, 0.55f * fade)
                    c.drawCircle(cx, cy, r, p)
                }
                if (n >= len) break
            }
            c.restore()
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
        val value = Ui.text(ctx, format(current), 13f, Fonts.bodyMedium).apply { fontFeatureSettings = "tnum" }
        head.addView(value)
        box.addView(head)
        val sl = GlassSlider(ctx, min, max, current) { v, _ -> value.text = format(v); onChange(v) }
        box.addView(sl, Ui.lp(h = (36 * d).toInt()))
        box.tag = sl
        sl.tag = value
        return box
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
