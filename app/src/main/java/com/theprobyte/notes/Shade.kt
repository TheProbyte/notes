package com.theprobyte.notes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/**
 * Notes pinned to the shade (the note panel's Shade tile): each stays in the notification shade, quietly,
 * with a list's items to tick right there. It follows the note as it changes, comes back after a restart,
 * and goes when the note is locked or moved to the trash, when you tap Take off, or when you swipe it away.
 * Never a locked note: nothing of one is shown outside Notes.
 */
object Shade {
    private const val CHANNEL = "pinned"
    const val ACTION_TICK = "com.theprobyte.notes.SHADE_TICK"
    const val ACTION_OFF = "com.theprobyte.notes.SHADE_OFF"
    const val EXTRA_ITEM = "item"

    private val main = Handler(Looper.getMainLooper())
    /** Notes whose shade card is waiting to catch up (typing changes a note many times a second). */
    private val due = HashMap<String, Runnable>()

    private fun id(noteId: String) = ("shade:$noteId").hashCode()

    fun has(ctx: Context, n: Note) = n.id in NotesApp.prefs(ctx).shade

    /** Whether [n] can be pinned there at all. */
    fun can(n: Note) = !n.locked && n.sealed == null && !n.inTrash

    /** Puts [n] in the shade, or takes it off. */
    fun pin(ctx: Context, n: Note, on: Boolean) {
        val p = NotesApp.prefs(ctx)
        p.shade = if (on && can(n)) p.shade + n.id else p.shade - n.id
        if (n.id in p.shade) show(ctx, n) else cancel(ctx, n.id)
    }

    /** [n] changed: its card follows (a moment later, once), or goes if it can't be shown now. */
    fun changed(ctx: Context, n: Note) {
        if (n.id !in NotesApp.prefs(ctx).shade) return
        if (!can(n)) { pin(ctx, n, false); return }
        due.remove(n.id)?.let { main.removeCallbacks(it) }
        val app = ctx.applicationContext
        val r = Runnable { due.remove(n.id); Store.get(n.id)?.let { if (has(app, it) && can(it)) show(app, it) } }
        due[n.id] = r
        main.postDelayed(r, 350)
    }

    /** [noteId] is gone for good. */
    fun gone(ctx: Context, noteId: String) {
        val p = NotesApp.prefs(ctx)
        if (noteId in p.shade) p.shade = p.shade - noteId
        cancel(ctx, noteId)
    }

    /** Every pinned note back in the shade (Notes starting, the phone restarting). */
    fun showAll(ctx: Context) {
        val p = NotesApp.prefs(ctx)
        if (p.shade.isEmpty()) return
        val keep = HashSet<String>()
        for (id in p.shade) {
            val n = Store.get(id) ?: continue
            if (!can(n)) { cancel(ctx, id); continue }
            keep.add(id)
            show(ctx, n)
        }
        if (keep != p.shade) p.shade = keep
    }

    private fun cancel(ctx: Context, noteId: String) {
        due.remove(noteId)?.let { main.removeCallbacks(it) }
        ctx.getSystemService(NotificationManager::class.java)?.cancel(id(noteId))
    }

    private fun channel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, "Notes in the shade", NotificationManager.IMPORTANCE_LOW)
        ch.description = "Notes you pinned to the shade, kept there quietly"
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }

    /** [n]'s card again, at once. */
    fun refresh(ctx: Context, n: Note) = show(ctx, n)

    private fun show(ctx: Context, n: Note) {
        channel(ctx)
        val open = PendingIntent.getActivity(ctx, id(n.id),
            Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN).putExtra(Reminders.EXTRA_NOTE, n.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun act(action: String, code: Int, item: String? = null) = PendingIntent.getBroadcast(ctx, id(n.id) + code + (item?.hashCode() ?: 0),
            Intent(ctx, ShadeReceiver::class.java).setAction(action).putExtra(Reminders.EXTRA_NOTE, n.id).putExtra(EXTRA_ITEM, item),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(NoteColor.ALL.getOrNull(n.color)?.takeIf { n.color > 0 } ?: Retro.MUSTARD)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            // Swiped away (the phone lets you, even for a card that stays): it's taken off.
            .setDeleteIntent(act(ACTION_OFF, 1))
            .addAction(Notification.Action.Builder(null, "Open", open).build())
            .addAction(Notification.Action.Builder(null, "Take off", act(ACTION_OFF, 2)).build())
        Reminders.fill(ctx, b, n, open, "A note") { item -> act(ACTION_TICK, 3, item.id) }
        try { ctx.getSystemService(NotificationManager::class.java)?.notify(id(n.id), b.build()) } catch (e: SecurityException) { }
    }
}

/** Taps on a note in the shade: an item ticked, or Take off (and swiping it away). */
class ShadeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val id = i.getStringExtra(Reminders.EXTRA_NOTE) ?: return
        val pending = goAsync()
        Store.whenLoaded {
            try {
                val n = Store.get(id)
                when {
                    n == null -> Shade.gone(ctx, id)
                    i.action == Shade.ACTION_OFF -> Shade.pin(ctx, n, false)
                    i.action == Shade.ACTION_TICK -> {
                        // Ticked from the shade: kept like a tick in the note, and the card shows what's left.
                        val item = n.allItems.firstOrNull { it.id == i.getStringExtra(Shade.EXTRA_ITEM) }
                        if (item != null && !item.checked && Shade.can(n)) { item.checked = true; Store.put(ctx, n) }
                        if (Shade.has(ctx, n) && Shade.can(n)) Shade.refresh(ctx, n)
                    }
                }
            } finally { pending.finish() }
        }
    }
}
