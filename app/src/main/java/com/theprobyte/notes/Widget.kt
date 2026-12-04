package com.theprobyte.notes

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import android.widget.RemoteViewsService

/**
 * The home screen widget: your pinned notes, then the newest, on dark glass; tap one to open it,
 * + for a new note, the list mark for a new list. It shows titles and first lines only (a locked
 * note: just that it's locked).
 */
object Widget {
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private val later = Runnable { app?.let { now(it) } }

    /** Notes changed: the widget catches up a moment later (once, however many changes came). */
    fun refresh(ctx: Context) {
        app = ctx.applicationContext
        main.removeCallbacks(later)
        main.postDelayed(later, 800)
    }

    private fun now(ctx: Context) {
        val m = AppWidgetManager.getInstance(ctx) ?: return
        val ids = try { m.getAppWidgetIds(ComponentName(ctx, NotesWidget::class.java)) } catch (e: Exception) { return }
        if (ids.isEmpty()) return
        @Suppress("DEPRECATION")
        m.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
    }

    /** What the widget lists: pinned first, then by last edit; never the archive or the trash. */
    fun notes(): List<Note> = Search.board(Store.all(), Filter()).take(30)
}

class NotesWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, m: AppWidgetManager, ids: IntArray) {
        for (id in ids) {
            val v = RemoteViews(ctx.packageName, R.layout.widget)
            val svc = Intent(ctx, WidgetService::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            svc.data = android.net.Uri.parse(svc.toUri(Intent.URI_INTENT_SCHEME))
            @Suppress("DEPRECATION")
            v.setRemoteAdapter(R.id.widget_list, svc)
            v.setEmptyView(R.id.widget_list, R.id.widget_empty)
            fun open(action: String, kind: String?, code: Int) = PendingIntent.getActivity(ctx, code,
                Intent(ctx, MainActivity::class.java).setAction(action).apply { if (kind != null) putExtra(MainActivity.EXTRA_KIND, kind) }
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            v.setOnClickPendingIntent(R.id.widget_new, open(MainActivity.ACTION_NEW, "text", 1))
            v.setOnClickPendingIntent(R.id.widget_list_new, open(MainActivity.ACTION_NEW, "list", 2))
            v.setOnClickPendingIntent(R.id.widget_title, open(Intent.ACTION_MAIN, null, 3))
            // Each row fills in which note it is.
            val tmpl = PendingIntent.getActivity(ctx, 4, Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            v.setPendingIntentTemplate(R.id.widget_list, tmpl)
            m.updateAppWidget(id, v)
        }
    }
}

class WidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(applicationContext)

    private class Factory(private val ctx: Context) : RemoteViewsFactory {
        private var list: List<Note> = emptyList()
        override fun onCreate() {}
        override fun onDataSetChanged() {
            // The widget can wake Notes from cold: the notes are read (and only ever touched) on the main thread.
            val got = java.util.concurrent.CountDownLatch(1)
            var out: List<Note> = emptyList()
            Handler(Looper.getMainLooper()).post { Store.whenLoaded { out = Widget.notes().map { it.copy() }; got.countDown() } }
            got.await(4, java.util.concurrent.TimeUnit.SECONDS)
            list = out
        }
        override fun onDestroy() {}
        override fun getCount() = list.size
        override fun getViewAt(i: Int): RemoteViews {
            val n = list.getOrNull(i) ?: return RemoteViews(ctx.packageName, R.layout.widget_row)
            val v = RemoteViews(ctx.packageName, R.layout.widget_row)
            // A locked note shows that it's there, and nothing of what's in it.
            val title = if (n.locked) "Locked note" else n.title.ifBlank { null }
            val body = if (n.locked) "" else n.blocks.flatMap { b ->
                when (b.kind) {
                    Block.TEXT -> b.text.trim().lines().filter { it.isNotBlank() }
                    Block.LIST -> b.items.filter { !it.checked }.map { "○  " + it.text }
                    Block.VIDEO -> listOf("▶  Video")
                    else -> emptyList()
                }
            }.take(4).joinToString("\n")
            v.setTextViewText(R.id.row_title, title ?: body.lineSequence().firstOrNull().orEmpty())
            v.setTextViewText(R.id.row_body, if (title == null) body.lines().drop(1).joinToString("\n") else body)
            v.setViewVisibility(R.id.row_body, if ((if (title == null) body.lines().drop(1).joinToString("") else body).isBlank()) android.view.View.GONE else android.view.View.VISIBLE)
            val c = NoteColor.ALL.getOrElse(n.color) { 0 }
            v.setInt(R.id.row_dot, "setColorFilter", if (c == 0) 0x33F3E7D3 else c)
            v.setViewVisibility(R.id.row_pin, if (n.pinned) android.view.View.VISIBLE else android.view.View.GONE)
            v.setOnClickFillInIntent(R.id.row_root, Intent().putExtra(Reminders.EXTRA_NOTE, n.id))
            return v
        }
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 1
        override fun getItemId(i: Int) = list.getOrNull(i)?.id?.hashCode()?.toLong() ?: i.toLong()
        override fun hasStableIds() = true
    }
}

/** A quick settings tile: a new note from anywhere, even over the lock screen. */
class QuickTile : TileService() {
    override fun onClick() {
        val i = Intent(this, QuickNoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE)
        if (android.os.Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(pi)
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}
