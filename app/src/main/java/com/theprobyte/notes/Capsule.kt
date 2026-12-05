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
 * Time capsules (a quiet line at the foot of a note's panel): a note sealed until a day you pick, a month to
 * 10 years off. Until then it's a locked note that won't open, not even with your fingerprint, unless you
 * hold to break it open early (the card's menu). On the day it says so in the shade, and the first time it
 * opens it goes back to being an ordinary note (or a locked one, if it was).
 */
object Capsule {
    private const val CHANNEL = "capsules"
    private const val ACTION_READY = "com.theprobyte.notes.CAPSULE_READY"

    fun closed(n: Note, now: Long = System.currentTimeMillis()) = n.opensAt > now
    fun ready(n: Note, now: Long = System.currentTimeMillis()) = n.opensAt in 1..now

    /** The ways off it can open: in a month, 6 months, a year, 5 years, 10 years; each at 9am that day. */
    fun choices(now: Long = System.currentTimeMillis()): List<Pair<String, Long>> =
        listOf("In a month" to (Calendar.MONTH to 1), "In 6 months" to (Calendar.MONTH to 6), "In a year" to (Calendar.YEAR to 1),
            "In 5 years" to (Calendar.YEAR to 5), "In 10 years" to (Calendar.YEAR to 10)).map { (name, step) ->
            val c = Calendar.getInstance().apply {
                timeInMillis = now; add(step.first, step.second)
                set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            name to c.timeInMillis
        }

    fun day(at: Long): String = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(at)

    /** "Opens 5 Dec 2027" or "Ready to open". */
    fun describe(n: Note, now: Long = System.currentTimeMillis()): String = if (ready(n, now)) "Ready to open" else "Opens ${day(n.opensAt)}"

    /** How long until it opens: "365 days to go", "Tomorrow". */
    fun left(n: Note, now: Long = System.currentTimeMillis()): String {
        val days = Math.ceil((n.opensAt - now) / 86_400_000.0).toLong()
        return when {
            days <= 0 -> "Ready now"
            days == 1L -> "1 day to go"
            else -> "$days days to go"
        }
    }

    /** [n] sealed until [at]: kept as a locked note is, and booked to say so on the day. */
    fun seal(ctx: Context, n: Note, at: Long) {
        n.capsuleLocked = n.locked
        n.locked = true
        n.opensAt = at
        // Off the shade, its reminder off (it can't be read till then anyway).
        Reminders.cancel(ctx, n)
        n.clearReminder()
        Store.put(ctx, n, touch = false)
        schedule(ctx, n)
    }

    /** Undoing [seal]: as it was. */
    fun unseal(ctx: Context, n: Note) {
        n.locked = n.capsuleLocked
        n.capsuleLocked = false
        n.opensAt = 0L
        Store.put(ctx, n, touch = false)
        schedule(ctx, n)
    }

    private fun alarm(ctx: Context, n: Note): PendingIntent =
        PendingIntent.getBroadcast(ctx, ("capsule:" + n.id).hashCode(),
            Intent(ctx, CapsuleReceiver::class.java).setAction(ACTION_READY).putExtra(Reminders.EXTRA_NOTE, n.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun schedule(ctx: Context, n: Note) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarm(ctx, n)
        if (!closed(n) || n.inTrash) { am.cancel(pi); return }
        try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, n.opensAt, pi) }
        catch (e: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, n.opensAt, pi) }
    }

    /** Which capsules have said they're ready (so one missed while the phone was off says so once). */
    private fun told(ctx: Context) = ctx.getSharedPreferences("capsules", Context.MODE_PRIVATE)

    /** Every capsule booked again (the phone restarting, the clock changing). */
    fun scheduleAll(ctx: Context) {
        Store.whenLoaded {
            for (n in Store.all()) {
                if (n.opensAt <= 0 || n.inTrash) continue
                if (ready(n)) { if (told(ctx).getLong(n.id, 0L) != n.opensAt) tell(ctx, n) } else schedule(ctx, n)
            }
        }
    }

    /** The shade says it's ready: nothing of what's in it, only when it was sealed. */
    fun tell(ctx: Context, n: Note) {
        told(ctx).edit().putLong(n.id, n.opensAt).apply()
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Time capsules", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When a time capsule is ready to open"
            })
        }
        val open = PendingIntent.getActivity(ctx, ("capsule:" + n.id).hashCode(),
            Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN).putExtra(Reminders.EXTRA_NOTE, n.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(Retro.MUSTARD)
            .setContentTitle("A time capsule is ready")
            .setContentText("Sealed on ${day(n.edited)}. Tap to open it")
            .setContentIntent(open)
            .setAutoCancel(true)
        try { nm.notify(("capsule:" + n.id).hashCode(), b.build()) } catch (e: SecurityException) { }
    }

    /** It's opened (its day has come, or it was broken open early): an ordinary note again, or a locked one if it was. */
    fun opened(ctx: Context, n: Note) {
        n.locked = n.capsuleLocked
        n.capsuleLocked = false
        n.opensAt = 0L
        Store.put(ctx, n, touch = false)
        ctx.getSystemService(NotificationManager::class.java)?.cancel(("capsule:" + n.id).hashCode())
        ctx.getSystemService(AlarmManager::class.java)?.cancel(alarm(ctx, n))
    }
}

/** A capsule's day has come. */
class CapsuleReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val id = i.getStringExtra(Reminders.EXTRA_NOTE) ?: return
        val pending = goAsync()
        Store.whenLoaded {
            try { Store.get(id)?.let { n -> if (Capsule.ready(n) && !n.inTrash) Capsule.tell(ctx, n) } }
            finally { pending.finish() }
        }
    }
}
