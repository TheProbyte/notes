package com.theprobyte.notes

import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import java.util.Calendar

/**
 * A reminder, quickly (the + menu's Reminder, the + in Reminders, or tapping one): what to remember on one
 * line, how often (once, every day, weekdays, every week) and when, from a few choices; More times opens the
 * whole reminder sheet. It's kept as a reminder note ([Note.isReminder]): in Reminders, not on the board,
 * ticked off there or from its notification.
 */
object QuickReminder {
    val OFTEN = listOf("Once", "Every day", "Weekdays", "Every week")
    const val ONCE = 0
    const val DAILY = 1
    const val WEEKDAYS = 2
    const val WEEKLY = 3

    /** The times a repeating one can be at, as minutes into the day. */
    val TIMES = listOf(8 * 60, 12 * 60, 18 * 60, 21 * 60)

    /** A one-off's choices from [now]: in an hour, this evening (before 5pm), tomorrow morning, Saturday morning. */
    fun onceChoices(now: Long): List<Pair<String, Long>> {
        val out = ArrayList<Pair<String, Long>>()
        val c = Calendar.getInstance().apply { timeInMillis = now }
        out.add("In 1 hour" to Calendar.getInstance().apply { timeInMillis = now; add(Calendar.HOUR_OF_DAY, 1); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis)
        if (c.get(Calendar.HOUR_OF_DAY) < 17) out.add("This evening" to at(now, 0, 18 * 60))
        out.add("Tomorrow morning" to at(now, 1, 9 * 60))
        val toSat = ((Calendar.SATURDAY - c.get(Calendar.DAY_OF_WEEK) + 7) % 7).let { if (it <= 1) it + 7 else it }
        out.add("Saturday" to at(now, toSat, 9 * 60))
        return out
    }

    /** [days] from [now]'s day, at [minute] into it. */
    fun at(now: Long, days: Int, minute: Int): Long = Calendar.getInstance().apply {
        timeInMillis = now
        add(Calendar.DAY_OF_YEAR, days)
        set(Calendar.HOUR_OF_DAY, minute / 60); set(Calendar.MINUTE, minute % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /**
     * The first time a reminder [often] (one of [DAILY], [WEEKDAYS], [WEEKLY]) at [minute] into the day comes,
     * from [now]: today if that's still ahead (and, for weekdays, a weekday), else the next day it can be.
     */
    fun firstRepeat(often: Int, minute: Int, now: Long): Long {
        var t = at(now, 0, minute)
        if (t <= now) t = at(now, 1, minute)
        if (often == WEEKDAYS) t = Repeat.align(t, Repeat.WEEKLY, Repeat.WORK_DAYS)
        return t
    }

    /** The days of the week, Monday first, with Calendar's number for each. */
    val DAYS = listOf("Mon" to Calendar.MONDAY, "Tue" to Calendar.TUESDAY, "Wed" to Calendar.WEDNESDAY, "Thu" to Calendar.THURSDAY,
        "Fri" to Calendar.FRIDAY, "Sat" to Calendar.SATURDAY, "Sun" to Calendar.SUNDAY)

    /** The next [dow] (Calendar's day of the week) at [minute] into the day, from [now]: today if that's still ahead. */
    fun onDay(now: Long, dow: Int, minute: Int): Long {
        val c = Calendar.getInstance().apply { timeInMillis = now }
        var t = at(now, (dow - c.get(Calendar.DAY_OF_WEEK) + 7) % 7, minute)
        // Today's has gone by: a week today.
        if (t <= now) t = at(now, 7, minute)
        return t
    }

    /** How often [n] comes round, as one of [OFTEN]'s; -1 for anything else (monthly, every 2 weeks, picked days). */
    fun oftenOf(n: Note): Int = when {
        n.remindAt == 0L || n.repeat == Repeat.NONE -> ONCE
        n.repeat == Repeat.DAILY && n.repeatEvery == 1 -> DAILY
        n.repeat == Repeat.WEEKLY && n.repeatEvery == 1 && n.repeatDays == Repeat.WORK_DAYS -> WEEKDAYS
        n.repeat == Repeat.WEEKLY && n.repeatEvery == 1 && n.repeatDays == 0 -> WEEKLY
        else -> -1
    }

    /** Puts [often] at [t] on [n] (what it was before is the pill's to bring back). */
    fun put(n: Note, often: Int, t: Long) {
        n.remindAt = t
        n.repeatEvery = 1
        n.untick = false
        when (often) {
            DAILY -> { n.repeat = Repeat.DAILY; n.repeatDays = 0 }
            WEEKDAYS -> { n.repeat = Repeat.WEEKLY; n.repeatDays = Repeat.WORK_DAYS }
            WEEKLY -> { n.repeat = Repeat.WEEKLY; n.repeatDays = 0 }
            else -> { n.repeat = Repeat.NONE; n.repeatDays = 0 }
        }
    }

    /**
     * Ticked off (its circle on the board, or Done on its notification): a one-off goes to the trash; a repeating
     * one that has rung is done for this time, and one ticked before it rings skips that time. Says what happened.
     */
    fun done(ctx: android.content.Context, n: Note, now: Long = System.currentTimeMillis()): String {
        val rung = try {
            ctx.getSystemService(android.app.NotificationManager::class.java)?.activeNotifications?.any { it.id == n.id.hashCode() } == true
        } catch (_: Exception) { false }
        Reminders.cancel(ctx, n)
        if (n.repeat == Repeat.NONE || n.remindAt == 0L) {
            n.trashed = now
            Store.put(ctx, n, touch = false)
            return "Done"
        }
        if (!rung) n.remindAt = Repeat.next(n.remindAt, n.repeat, n.remindAt, n.repeatEvery, n.repeatDays)
        Reminders.schedule(ctx, n)
        Store.put(ctx, n, touch = false)
        return "Done · next " + Reminders.describe(n.remindAt, Repeat.NONE, now)
    }

    private fun timeName(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        val h12 = if (h % 12 == 0) 12 else h % 12
        return if (m == 0) "$h12 ${if (h < 12) "am" else "pm"}" else "$h12:${m.toString().padStart(2, '0')} ${if (h < 12) "am" else "pm"}"
    }

    /**
     * Opens the sheet over [screen] for [existing] (or a new reminder). [saved] once it's kept; [asNote] opens
     * it as a whole note instead.
     */
    fun open(host: MainActivity, screen: Screen, existing: Note?, asNote: ((Note) -> Unit)? = null, saved: (Note) -> Unit = {}): Sheet {
        val ctx = host
        val d = ctx.resources.displayMetrics.density
        val now = System.currentTimeMillis()
        val n = existing ?: Note().apply { isReminder = true }
        val before = existing?.toJson()?.toString()
        val s = Sheet(ctx)

        var often = if (existing != null) oftenOf(existing) else ONCE
        // What's chosen: an exact time for a one-off, a time of day for a repeating one. Kept as the note has it until changed.
        var at = if (existing != null && existing.remindAt > 0) existing.remindAt else onceChoices(now)[0].second
        var custom = existing != null && often == -1

        s.body.addView(Ui.title(ctx, if (existing == null) "New reminder" else "Reminder", 24f), Ui.lp(bottom = (4 * d).toInt()))
        val says = Ui.text(ctx, "", 15f, Fonts.bodyMedium, Retro.MUSTARD)
        s.body.addView(says, Ui.lp(bottom = (14 * d).toInt()))

        val field = Ui.input(ctx, "What to remember")
        field.setText(n.title)
        field.setSelection(field.text.length)
        field.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        field.isSingleLine = true
        field.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { host.hideKeyboard(); true } else false }
        s.body.addView(Ui.pill(ctx, null, field), Ui.lp(bottom = (16 * d).toInt()))

        fun say() {
            says.text = when {
                custom -> Reminders.repeating(n.remindAt, n.repeat, n.repeatEvery, n.repeatDays)
                often == ONCE -> Reminders.describe(at, Repeat.NONE)
                else -> Reminders.repeating(at, if (often == DAILY) Repeat.DAILY else Repeat.WEEKLY, 1, if (often == WEEKDAYS) Repeat.WORK_DAYS else 0)
            }
            says.setTextColor(if (!custom && often == ONCE && at <= System.currentTimeMillis()) Reminders.PAST else Retro.MUSTARD)
        }

        // When: a one-off's few times, or a repeating one's time of day.
        val whenBox = android.widget.FrameLayout(ctx)
        fun whenRow() {
            whenBox.removeAllViews()
            val t = Calendar.getInstance()
            val row = if (often == ONCE || often == -1) {
                val choices = onceChoices(System.currentTimeMillis())
                Ui.pills(ctx, choices.map { it.first }, if (custom) -1 else choices.indexOfFirst { it.second == at }) { i ->
                    custom = false
                    at = choices[i].second
                    say()
                }
            } else {
                t.timeInMillis = at
                val mins = t.get(Calendar.HOUR_OF_DAY) * 60 + t.get(Calendar.MINUTE)
                val times = Ui.pills(ctx, TIMES.map { timeName(it) }, TIMES.indexOf(mins)) { i ->
                    at = if (often == WEEKLY) onDay(System.currentTimeMillis(), Calendar.getInstance().apply { timeInMillis = at }.get(Calendar.DAY_OF_WEEK), TIMES[i])
                        else firstRepeat(often, TIMES[i], System.currentTimeMillis())
                    say()
                }
                if (often != WEEKLY) times else Ui.vbox(ctx).apply {
                    // Every week: which day, then the time.
                    addView(Ui.pills(ctx, DAYS.map { it.first }, DAYS.indexOfFirst { it.second == t.get(Calendar.DAY_OF_WEEK) }) { i ->
                        val c = Calendar.getInstance().apply { timeInMillis = at }
                        at = onDay(System.currentTimeMillis(), DAYS[i].second, c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE))
                        say()
                    }, Ui.lp(bottom = (8 * d).toInt()))
                    addView(times)
                }
            }
            whenBox.addView(row)
        }

        s.body.addView(Ui.pills(ctx, OFTEN, often) { i ->
            val was = often
            often = i
            custom = false
            // Repeating: keep the time of day it had (8am if it was a one-off at an odd time).
            if (i != ONCE) {
                val t = Calendar.getInstance().apply { timeInMillis = at }
                val mins = t.get(Calendar.HOUR_OF_DAY) * 60 + t.get(Calendar.MINUTE)
                at = firstRepeat(i, if (was != ONCE && mins in TIMES) mins else TIMES[0], System.currentTimeMillis())
            } else if (was != ONCE) at = onceChoices(System.currentTimeMillis())[0].second
            whenRow()
            say()
        }, Ui.lp(bottom = (10 * d).toInt()))
        whenRow()
        s.body.addView(whenBox, Ui.lp(bottom = (6 * d).toInt()))

        // Another time, another day, every 2 weeks…: the whole reminder sheet.
        val more = Ui.text(ctx, "More times and repeats", 13.5f, Fonts.bodyMedium, Retro.DIM)
        more.setPadding(0, (10 * d).toInt(), 0, (10 * d).toInt())
        Ui.pressable(more)
        s.body.addView(more, Ui.lp(bottom = (8 * d).toInt()))

        val row = Ui.hbox(ctx)
        row.gravity = Gravity.CENTER_VERTICAL
        if (existing != null && asNote != null) {
            row.addView(Ui.button(ctx, "As a note", glyph = Glyphs.G.NOTE) {
                if (field.text.isNotBlank()) n.title = field.text.toString().trim()
                Store.put(ctx, n, touch = false)
                s.close()
                asNote(n)
            }, LinearLayout.LayoutParams(0, (52 * d).toInt(), 1f).apply { rightMargin = (10 * d).toInt() })
        }

        fun keep(after: () -> Unit) {
            val words = field.text.toString().trim()
            if (words.isEmpty()) { Ui.shake(field); Buzz.buzz(field, Buzz.Kind.REJECT); host.showKeyboard(field); return }
            host.ask(android.Manifest.permission.POST_NOTIFICATIONS) { ok ->
                if (!ok) host.note("Reminders need notifications. Allow them in the phone's Settings")
                n.title = words
                n.isReminder = true
                if (!custom) put(n, often, at)
                Reminders.cancel(ctx, n)
                if (n.remindAt > System.currentTimeMillis() || n.repeat != Repeat.NONE) Reminders.schedule(ctx, n)
                Store.put(ctx, n)
                after()
            }
        }

        more.setOnClickListener {
            Buzz.buzz(it, Buzz.Kind.TICK)
            val words = field.text.toString().trim()
            if (words.isEmpty()) { Ui.shake(field); host.showKeyboard(field); return@setOnClickListener }
            n.title = words
            n.isReminder = true
            if (!custom) put(n, often, at)
            host.hideKeyboard()
            s.close()
            Sheets.reminder(host, screen, n) {
                Reminders.cancel(ctx, n)
                if (n.remindAt > 0) Reminders.schedule(ctx, n)
                // Taken off there: a reminder with no time is only words, so it goes to the trash (Undo brings it back).
                if (n.remindAt == 0L && existing != null) n.trashed = System.currentTimeMillis()
                if (n.remindAt > 0L || existing != null) Store.put(ctx, n)
                saved(n)
            }
        }

        row.addView(Ui.button(ctx, "Save", filled = true, glyph = Glyphs.G.BELL) {
            if (!custom && often == ONCE && at <= System.currentTimeMillis()) { Ui.shake(says); Buzz.buzz(says, Buzz.Kind.REJECT); return@button }
            keep {
                host.hideKeyboard()
                Buzz.buzz(field, Buzz.Kind.CONFIRM)
                s.close()
                saved(n)
                host.undo.show(if (existing == null) "Reminder set · " + says.text else "Reminder changed") {
                    Reminders.cancel(ctx, n)
                    if (before == null) Store.deleteForever(ctx, n)
                    else Note.fromJson(org.json.JSONObject(before)).let { o -> Store.put(ctx, o, touch = false); Reminders.schedule(ctx, o) }
                }
            }
        }, LinearLayout.LayoutParams(0, (52 * d).toInt(), 1f))
        s.body.addView(row, Ui.lp())

        say()
        screen.addView(s, android.widget.FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        s.open()
        if (existing == null) field.post { field.requestFocus(); host.showKeyboard(field) }
        return s
    }
}
