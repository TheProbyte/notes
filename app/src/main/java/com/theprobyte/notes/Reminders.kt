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
 * due ("Done" or "In 1 hour" right from it), and booked again after a restart. Repeating ones book
 * the next time as soon as one goes off.
 */
object Reminders {
    private const val CHANNEL = "reminders"
    const val ACTION_FIRE = "com.theprobyte.notes.REMIND"
    const val ACTION_DONE = "com.theprobyte.notes.REMIND_DONE"
    const val ACTION_SNOOZE = "com.theprobyte.notes.REMIND_SNOOZE"
    const val ACTION_AGAIN = "com.theprobyte.notes.REMIND_AGAIN"
    const val EXTRA_NOTE = "note"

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

    /** Every reminder booked again (after the phone restarts, or the clock changes). */
    fun scheduleAll(ctx: Context) {
        Store.whenLoaded {
            val now = System.currentTimeMillis()
            for (n in Store.all()) {
                if (n.remindAt <= 0 || n.inTrash) continue
                if (n.remindAt <= now) {
                    // Missed while the phone was off: tell you now; a repeating one moves on to its next time.
                    notify(ctx, n)
                    if (n.repeat != Repeat.NONE) { n.remindAt = Repeat.next(n.remindAt, n.repeat, now); Store.put(ctx, n, touch = false) }
                }
                schedule(ctx, n)
            }
        }
    }

    fun notify(ctx: Context, n: Note) {
        val open = PendingIntent.getActivity(ctx, n.id.hashCode(),
            Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN).putExtra(EXTRA_NOTE, n.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun act(action: String, code: Int) = PendingIntent.getBroadcast(ctx, n.id.hashCode() + code,
            Intent(ctx, ReminderReceiver::class.java).setAction(action).putExtra(EXTRA_NOTE, n.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // A locked note's reminder says only its title: what's in it stays in it.
        val text = if (n.locked) (if (n.title.isBlank()) "Locked note" else "Locked") else if (n.isList) n.allItems.filter { !it.checked }.joinToString(", ") { it.text } else n.plainBody()
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(Retro.MUSTARD)
            .setContentTitle(n.title.ifBlank { text.lineSequence().firstOrNull()?.take(60) ?: "Reminder" })
            .setContentText(if (n.title.isBlank()) null else text.take(200))
            .setStyle(Notification.BigTextStyle().bigText(text.take(1000)))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .addAction(Notification.Action.Builder(null, "Done", act(ACTION_DONE, 1)).build())
            .addAction(Notification.Action.Builder(null, "In 1 hour", act(ACTION_SNOOZE, 2)).build())
        try { ctx.getSystemService(NotificationManager::class.java)?.notify(n.id.hashCode(), b.build()) } catch (e: SecurityException) { }
    }

    /** "Sat, 10:00 am", "Today, 6:00 pm", "Tomorrow, 8:00 am" or "12 Jan 2027, 9:00 am", plus how it repeats. */
    fun describe(at: Long, repeat: Int, now: Long = System.currentTimeMillis()): String {
        val c = Calendar.getInstance().apply { timeInMillis = at }
        val today = Calendar.getInstance().apply { timeInMillis = now }
        val days = dayIndex(c) - dayIndex(today)
        val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(c.time).lowercase()
        val day = when {
            days == 0 -> "Today"
            days == 1 -> "Tomorrow"
            days == -1 -> "Yesterday"
            days in 2..6 -> SimpleDateFormat("EEE", Locale.getDefault()).format(c.time)
            c.get(Calendar.YEAR) == today.get(Calendar.YEAR) -> SimpleDateFormat("d MMM", Locale.getDefault()).format(c.time)
            else -> SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(c.time)
        }
        return "$day, $time" + if (repeat != Repeat.NONE) " · ${Repeat.NAMES[repeat].lowercase()}" else ""
    }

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
                            Reminders.notify(ctx, n)
                            if (n.repeat != Repeat.NONE) {
                                n.remindAt = Repeat.next(n.remindAt, n.repeat, System.currentTimeMillis())
                                Store.put(ctx, n, touch = false)
                                Reminders.schedule(ctx, n)
                            }
                        }
                    }
                    Reminders.ACTION_DONE -> {
                        Reminders.cancel(ctx, n)
                        // A one-off reminder is done with; a repeating one keeps its next time.
                        if (n.repeat == Repeat.NONE) { n.remindAt = 0; Store.put(ctx, n, touch = false) }
                    }
                    Reminders.ACTION_SNOOZE -> {
                        ctx.getSystemService(android.app.NotificationManager::class.java)?.cancel(n.id.hashCode())
                        if (n.repeat == Repeat.NONE) {
                            n.remindAt = System.currentTimeMillis() + 3600_000L
                            Store.put(ctx, n, touch = false)
                            Reminders.schedule(ctx, n)
                        } else Reminders.again(ctx, n, System.currentTimeMillis() + 3600_000L)
                    }
                    Reminders.ACTION_AGAIN -> if (!n.inTrash) Reminders.notify(ctx, n)
                }
            } finally {
                pending.finish()
            }
        }
    }
}

/** After a restart, or the time or time zone changing, every reminder is booked again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val pending = goAsync()
        Reminders.scheduleAll(ctx.applicationContext)
        Store.whenLoaded { pending.finish() }
    }
}
