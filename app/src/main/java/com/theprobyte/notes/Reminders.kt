package com.theprobyte.notes

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Time reminders: an exact alarm on the phone for each note's reminder, a notification when it's
 * due ("Done", "Snooze" (for as long as you chose in Settings) or "Tomorrow" right from it; a list's items ticked off right there),
 * and booked again after a restart. Repeating ones book the next time as soon as one goes off.
 * A locked note's reminder says only that it's a locked note.
 */
object Reminders {
    private const val CHANNEL = "reminders"
    const val ACTION_FIRE = "com.theprobyte.notes.REMIND"
    const val ACTION_DONE = "com.theprobyte.notes.REMIND_DONE"
    const val ACTION_SNOOZE = "com.theprobyte.notes.REMIND_SNOOZE"
    const val ACTION_AGAIN = "com.theprobyte.notes.REMIND_AGAIN"
    const val ACTION_TOMORROW = "com.theprobyte.notes.REMIND_TOMORROW"
    const val ACTION_TICK = "com.theprobyte.notes.REMIND_TICK"
    const val EXTRA_NOTE = "note"
    const val EXTRA_ITEM = "item"
    /** When the reminder in the notification was due (Tomorrow keeps its time of day). */
    const val EXTRA_DUE = "due"
    /** At most this many items to tick in a notification; the rest are counted. */
    private const val ITEMS = 6

    /** The one colour for a time that's gone by (an overdue reminder, a time that has passed): brick. */
    val PAST: Int get() = Retro.BRICK

    /** A one-off reminder that has gone off and not been dealt with (Done, or a new time). */
    fun overdue(n: Note, now: Long = System.currentTimeMillis()): Boolean = n.remindAt in 1..now && n.repeat == Repeat.NONE && !n.inTrash

    /** Snooze's choices (Settings › Lists and feel). */
    val SNOOZES = listOf("30 minutes", "1 hour", "3 hours", "This evening")

    /** When Snooze [kind] puts a reminder off to, from [now]: this evening is 19:00, or an hour if that's too close or gone. */
    fun snoozeAt(kind: Int, now: Long): Long = when (kind) {
        0 -> now + 30 * 60_000L
        2 -> now + 3 * 3600_000L
        3 -> evening(now) ?: (now + 3600_000L)
        else -> now + 3600_000L
    }

    /** What the notification's button says for [kind]: "Snooze 30 min", "Snooze 1 hour", "Snooze 3 hours", "This evening". */
    fun snoozeLabel(kind: Int, now: Long): String = when (kind) {
        0 -> "Snooze 30 min"
        2 -> "Snooze 3 hours"
        3 -> if (evening(now) != null) "This evening" else "Snooze 1 hour"
        else -> "Snooze 1 hour"
    }

    /** 19:00 today, if that's more than a quarter of an hour off. */
    private fun evening(now: Long): Long? {
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 19); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        return c.timeInMillis.takeIf { it - now > 15 * 60_000L }
    }

    /** Tomorrow at the same time of day as [due]. */
    fun tomorrow(due: Long, now: Long): Long {
        val d = Calendar.getInstance().apply { timeInMillis = due }
        return Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, d.get(Calendar.HOUR_OF_DAY)); set(Calendar.MINUTE, d.get(Calendar.MINUTE))
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    /** A repeating reminder put off for a while: it comes back once at [at], and keeps its own next time. */
    fun again(ctx: Context, n: Note, at: Long) {
        val pi = PendingIntent.getBroadcast(ctx, n.id.hashCode() + 3, Intent(ctx, ReminderReceiver::class.java).setAction(ACTION_AGAIN).putExtra(EXTRA_NOTE, n.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) } catch (e: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
    }

    fun channel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH)
        ch.description = "When a note's reminder is due"
        nm.createNotificationChannel(ch)
    }

    private fun alarmIntent(ctx: Context, n: Note): PendingIntent =
        PendingIntent.getBroadcast(ctx, n.id.hashCode(), Intent(ctx, ReminderReceiver::class.java).setAction(ACTION_FIRE).putExtra(EXTRA_NOTE, n.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Books (or re-books) [n]'s reminder; cancels it if it has none or it's in the trash. */
    fun schedule(ctx: Context, n: Note) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarmIntent(ctx, n)
        if (n.remindAt <= 0 || n.inTrash) { am.cancel(pi); return }
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, n.remindAt, pi)
        } catch (e: SecurityException) {
            // Exact alarms not allowed (shouldn't happen: USE_EXACT_ALARM): close enough is better than none.
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, n.remindAt, pi)
        }
    }

    fun cancel(ctx: Context, n: Note) {
        ctx.getSystemService(AlarmManager::class.java)?.cancel(alarmIntent(ctx, n))
        ctx.getSystemService(NotificationManager::class.java)?.cancel(n.id.hashCode())
    }

    /** Which time each note's reminder was last shown for (so a missed one is shown once, not at every restart). */
    private fun rang(ctx: Context) = ctx.getSharedPreferences("rang", Context.MODE_PRIVATE)

    /** Every reminder booked again (after the phone restarts, or the clock changes). */
    fun scheduleAll(ctx: Context) {
        Store.whenLoaded {
            val now = System.currentTimeMillis()
            for (n in Store.all()) {
                if (n.remindAt <= 0 || n.inTrash) continue
                if (n.remindAt <= now) {
                    // Missed while the phone was off: tell you now (once: one already shown isn't rung again on every
                    // restart or update); a repeating one moves on to its next time, a one-off just stays overdue.
                    if (rang(ctx).getLong(n.id, 0L) != n.remindAt) notify(ctx, n)
                    if (n.repeat == Repeat.NONE) continue
                    n.remindAt = n.nextReminder(now); Store.put(ctx, n, touch = false)
                }
                schedule(ctx, n)
            }
        }
    }

    /**
     * [n]'s reminder, in the shade. [due] is when it was for; [quiet] when it's only being brought up
     * to date (an item ticked from it): no sound or buzz again.
     */
    fun notify(ctx: Context, n: Note, due: Long = n.remindAt.takeIf { it > 0 } ?: System.currentTimeMillis(), quiet: Boolean = false) {
        if (!quiet) rang(ctx).edit().putLong(n.id, due).apply()
        val open = PendingIntent.getActivity(ctx, n.id.hashCode(),
            Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN).putExtra(EXTRA_NOTE, n.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun act(action: String, code: Int) = PendingIntent.getBroadcast(ctx, n.id.hashCode() + code,
            Intent(ctx, ReminderReceiver::class.java).setAction(action).putExtra(EXTRA_NOTE, n.id).putExtra(EXTRA_DUE, due),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(Retro.MUSTARD)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(quiet)
            .setWhen(due)
            .setShowWhen(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .addAction(Notification.Action.Builder(null, "Done", act(ACTION_DONE, 1)).build())
            .addAction(Notification.Action.Builder(null, snoozeLabel(NotesApp.prefs(ctx).snooze, System.currentTimeMillis()), act(ACTION_SNOOZE, 2)).build())
            .addAction(Notification.Action.Builder(null, "Tomorrow", act(ACTION_TOMORROW, 4)).build())
        if (n.locked) {
            // Nothing of what's in it: not the title, not a word.
            b.setContentTitle("A locked note")
        } else fill(ctx, b, n, open, "Reminder") { item ->
            // Tap an item to tick it.
            PendingIntent.getBroadcast(ctx, (n.id + item.id).hashCode(),
                Intent(ctx, ReminderReceiver::class.java).setAction(ACTION_TICK).putExtra(EXTRA_NOTE, n.id).putExtra(EXTRA_ITEM, item.id).putExtra(EXTRA_DUE, due),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        try { ctx.getSystemService(NotificationManager::class.java)?.notify(n.id.hashCode(), b.build()) } catch (e: SecurityException) { }
    }

    /**
     * What a note shows in the shade (a reminder, or a note pinned there), onto [b]: a list's items still to do,
     * each ticked by a tap ([tick]), or its words. [none] names it when it has no title or words.
     */
    fun fill(ctx: Context, b: Notification.Builder, n: Note, open: PendingIntent, none: String, tick: (Item) -> PendingIntent) {
        if (n.allItems.any { it.text.isNotBlank() }) {
            val todo = n.allItems.filter { !it.checked && it.text.isNotBlank() }
            val words = n.blocks.filter { it.kind == Block.TEXT }.joinToString("\n") { it.text.trim() }.trim()
            val title = n.title.ifBlank { words.lineSequence().firstOrNull()?.take(60)?.ifBlank { null } ?: none }
            val left = when (todo.size) { 0 -> "Everything's ticked"; 1 -> "1 left: " + todo[0].text.trim(); else -> "${todo.size} left: " + todo.joinToString(", ") { it.text.trim() } }
            b.setContentTitle(title).setContentText(left)
            val v = android.widget.RemoteViews(ctx.packageName, R.layout.notify_list)
            v.setTextViewText(R.id.notify_title, title)
            val rest = if (n.title.isBlank()) words.lines().drop(1).joinToString("\n").trim() else words
            v.setTextViewText(R.id.notify_text, if (todo.isEmpty()) "Everything's ticked" else rest)
            v.setViewVisibility(R.id.notify_text, if (todo.isEmpty() || rest.isNotEmpty()) android.view.View.VISIBLE else android.view.View.GONE)
            for (it in todo.take(ITEMS)) {
                val row = android.widget.RemoteViews(ctx.packageName, R.layout.notify_row)
                row.setTextViewText(R.id.notify_row, (if (it.indent > 0) "      " else "") + "○   " + it.text.trim())
                row.setOnClickPendingIntent(R.id.notify_row, tick(it))
                v.addView(R.id.notify_items, row)
            }
            if (todo.size > ITEMS) {
                val more = android.widget.RemoteViews(ctx.packageName, R.layout.notify_row)
                more.setTextViewText(R.id.notify_row, "+ ${todo.size - ITEMS} more")
                more.setOnClickPendingIntent(R.id.notify_row, open)
                v.addView(R.id.notify_items, more)
            }
            b.setStyle(Notification.DecoratedCustomViewStyle()).setCustomBigContentView(v)
        } else {
            val text = n.plainBody()
            b.setContentTitle(n.title.ifBlank { text.lineSequence().firstOrNull()?.take(60)?.ifBlank { null } ?: none })
                .setContentText(if (n.title.isBlank()) null else text.take(200))
                .setStyle(Notification.BigTextStyle().bigText(text.take(1000)))
        }
    }

    /**
     * "Sat, 10:00 am", "Today, 6:00 pm", "Tomorrow, 8:00 am" or "12 Jan 2027, 9:00 am", plus how it repeats
     * ("· weekly", "· every Mon, Wed and Fri", "· every 3 days").
     */
    fun describe(at: Long, repeat: Int, now: Long = System.currentTimeMillis(), every: Int = 1, days: Int = 0): String {
        val c = Calendar.getInstance().apply { timeInMillis = at }
        val today = Calendar.getInstance().apply { timeInMillis = now }
        val days_ = dayIndex(c) - dayIndex(today)
        val day = when {
            days_ == 0 -> "Today"
            days_ == 1 -> "Tomorrow"
            days_ == -1 -> "Yesterday"
            days_ in 2..6 -> SimpleDateFormat("EEE", Locale.getDefault()).format(c.time)
            c.get(Calendar.YEAR) == today.get(Calendar.YEAR) -> SimpleDateFormat("d MMM", Locale.getDefault()).format(c.time)
            else -> SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(c.time)
        }
        return "$day, ${time(c)}" + if (repeat != Repeat.NONE) " · " + how(repeat, every, days) else ""
    }

    fun describe(n: Note, now: Long = System.currentTimeMillis()) = describe(n.remindAt, n.repeat, now, n.repeatEvery, n.repeatDays)

    /** How a reminder comes round, in a few words: "daily", "every 2 weeks", "every Mon, Wed and Fri", "every weekday". */
    fun how(repeat: Int, every: Int = 1, days: Int = 0): String {
        val mask = Repeat.days(repeat, days)
        val n = every.coerceAtLeast(1)
        if (mask != 0) {
            val on = when (mask) {
                Repeat.ALL_DAYS -> "day"
                Repeat.WORK_DAYS -> "weekday"
                0x60 -> "Sat and Sun"
                else -> and(Repeat.DAYS.filterIndexed { i, _ -> mask and (1 shl i) != 0 })
            }
            return if (n == 1) "every $on" else "every $n weeks on " + (if (mask == Repeat.ALL_DAYS) "every day" else if (mask == Repeat.WORK_DAYS) "weekdays" else on)
        }
        if (n == 1) return Repeat.NAMES.getOrElse(repeat) { "" }.lowercase()
        val unit = when (repeat) { Repeat.DAILY -> "days"; Repeat.WEEKLY -> "weeks"; Repeat.MONTHLY -> "months"; else -> "years" }
        return "every $n $unit"
    }

    /** A repeating reminder in one line: "Every Mon, Wed and Fri at 7:00 am", "Daily at 8:00 am", "Every 2 weeks on Thu at 9:00 am". */
    fun repeating(at: Long, repeat: Int, every: Int = 1, days: Int = 0): String {
        val c = Calendar.getInstance().apply { timeInMillis = at }
        if (repeat == Repeat.NONE) return describe(at, repeat)
        val weekday = Repeat.DAYS[(c.get(Calendar.DAY_OF_WEEK) + 5) % 7]
        val how = when {
            repeat == Repeat.WEEKLY && Repeat.days(repeat, days) == 0 -> if (every > 1) "every $every weeks on $weekday" else "every $weekday"
            else -> how(repeat, every, days)
        }
        return how.replaceFirstChar { it.uppercase() } + " at " + time(c)
    }

    /** "Mon", "Mon and Fri", "Mon, Wed and Fri". */
    private fun and(words: List<String>): String = if (words.size <= 1) words.joinToString("") else words.dropLast(1).joinToString(", ") + " and " + words.last()

    private fun time(c: Calendar): String = SimpleDateFormat("h:mm a", Locale.getDefault()).format(c.time).lowercase()

    private fun dayIndex(c: Calendar): Int = c.get(Calendar.YEAR) * 400 + c.get(Calendar.DAY_OF_YEAR)
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val id = i.getStringExtra(Reminders.EXTRA_NOTE)
        val pending = goAsync()
        Store.whenLoaded {
            try {
                val n = Store.get(id)
                if (n != null) when (i.action) {
                    Reminders.ACTION_FIRE -> {
                        if (n.remindAt > 0 && !n.inTrash) {
                            // A repeating list that starts fresh each time: its ticks come off first, so the shade shows it all to do.
                            if (n.untick && n.repeat != Repeat.NONE && n.allItems.any { it.checked }) {
                                for (x in n.allItems) x.checked = false
                                Store.put(ctx, n, touch = false)
                            }
                            Reminders.notify(ctx, n)
                            // A one-off that's gone off shows as overdue on the board until it's dealt with.
                            if (n.repeat == Repeat.NONE) Store.put(ctx, n, touch = false)
                            if (n.repeat != Repeat.NONE) {
                                n.remindAt = n.nextReminder(System.currentTimeMillis())
                                Store.put(ctx, n, touch = false)
                                Reminders.schedule(ctx, n)
                            }
                        }
                    }
                    Reminders.ACTION_DONE -> {
                        // A reminder made as one is ticked off (a one-off to the trash); a note's one-off reminder is
                        // done with; a repeating one keeps its next time.
                        if (n.isReminder) QuickReminder.done(ctx, n)
                        else {
                            Reminders.cancel(ctx, n)
                            if (n.repeat == Repeat.NONE) { n.remindAt = 0; Store.put(ctx, n, touch = false) }
                        }
                    }
                    Reminders.ACTION_SNOOZE -> later(ctx, n, Reminders.snoozeAt(NotesApp.prefs(ctx).snooze, System.currentTimeMillis()))
                    Reminders.ACTION_TOMORROW -> later(ctx, n, Reminders.tomorrow(i.getLongExtra(Reminders.EXTRA_DUE, n.remindAt), System.currentTimeMillis()))
                    Reminders.ACTION_TICK -> {
                        // Ticked from the shade: kept like a tick in the note, and the notification shows what's left.
                        val item = n.allItems.firstOrNull { it.id == i.getStringExtra(Reminders.EXTRA_ITEM) }
                        if (item != null && !item.checked && !n.inTrash) {
                            item.checked = true
                            Store.put(ctx, n)
                        }
                        Reminders.notify(ctx, n, i.getLongExtra(Reminders.EXTRA_DUE, System.currentTimeMillis()), quiet = true)
                    }
                    Reminders.ACTION_AGAIN -> if (!n.inTrash) Reminders.notify(ctx, n, System.currentTimeMillis())
                }
            } finally {
                pending.finish()
            }
        }
    }

    /** Put off until [at]: a one-off reminder moves (the board shows the new time); a repeating one comes back once then and keeps its own next time. */
    private fun later(ctx: Context, n: Note, at: Long) {
        ctx.getSystemService(android.app.NotificationManager::class.java)?.cancel(n.id.hashCode())
        if (n.repeat == Repeat.NONE) {
            n.remindAt = at
            Store.put(ctx, n, touch = false)
            Reminders.schedule(ctx, n)
        } else Reminders.again(ctx, n, at)
    }
}

/** After a restart, or the time or time zone changing, every reminder is booked again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val pending = goAsync()
        Reminders.scheduleAll(ctx.applicationContext)
        Capsule.scheduleAll(ctx.applicationContext)
        Store.whenLoaded {
            Shade.showAll(ctx.applicationContext)
            pending.finish()
        }
    }
}

/** A time in a note as a new event in the phone's calendar app (it opens filled in; nothing is added until you save it there). */
object Calendars {
    private fun intent(): Intent = Intent(Intent.ACTION_INSERT).setDataAndType(android.provider.CalendarContract.Events.CONTENT_URI, "vnd.android.cursor.dir/event")

    /** Is there a calendar app to open? (Asked once a visit.) */
    private var known: Boolean? = null
    fun there(ctx: Context): Boolean = known ?: (intent().resolveActivity(ctx.packageManager) != null).also { known = it }

    /** A new event at [at], an hour long, called [title]. */
    fun add(host: MainActivity, at: Long, title: String) {
        val i = intent()
            .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, at)
            .putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, at + 3600_000L)
            .putExtra(android.provider.CalendarContract.Events.TITLE, title.take(200))
        try { host.startActivity(i) } catch (e: Exception) { known = false; host.note("There's no calendar app to add it to") }
    }
}
