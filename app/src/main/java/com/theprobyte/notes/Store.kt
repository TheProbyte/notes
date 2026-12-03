package com.theprobyte.notes

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * Every note, kept in memory while Notes runs (so the board and search are instant) and in a small
 * SQLite database on the phone. Changes are written by one background writer, in order, as soon as
 * they're made: SQLite's journal means a crash or a dead battery mid-write never loses a note.
 */
object Store {
    private const val TRASH_DAYS = 7L

    private val notes = LinkedHashMap<String, Note>()
    private val labelList = ArrayList<String>()
    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "notes-writer") }
    private var db: Db? = null
    private val waiting = ArrayList<() -> Unit>()
    private val listeners = ArrayList<() -> Unit>()
    @Volatile var loaded = false
        private set
    /** Goes up with every change, so a screen can tell whether it's out of date. */
    var version = 0
        private set

    /** Your labels, in the order you made them. */
    val labels: List<String> get() = labelList

    fun all(): Collection<Note> = notes.values
    fun get(id: String?): Note? = if (id == null) null else notes[id]

    fun media(ctx: Context): File = File(ctx.filesDir, "media").also { it.mkdirs() }

    /** Reads everything in the background; [whenLoaded] runs (on the main thread) once it's there. */
    fun load(ctx: Context) {
        val app = ctx.applicationContext
        writer.execute {
            val d = Db(app)
            db = d
            val read = ArrayList<Note>()
            val names = ArrayList<String>()
            var rows = 0
            try {
                d.readableDatabase.rawQuery("SELECT json FROM notes", null).use { c ->
                    while (c.moveToNext()) {
                        rows++
                        try { read.add(Note.fromJson(org.json.JSONObject(c.getString(0)))) } catch (e: Exception) { }
                    }
                }
                d.readableDatabase.rawQuery("SELECT value FROM meta WHERE key = 'labels'", null).use { c ->
                    if (c.moveToFirst()) JSONArray(c.getString(0)).let { a -> for (i in 0 until a.length()) names.add(a.getString(i)) }
                }
            } catch (e: Exception) {
            }
            main.post {
                notes.clear()
                for (n in read) notes[n.id] = n
                labelList.clear()
                labelList.addAll(names)
                // Labels a note has that aren't in the list (an import, say) join it.
                for (n in read) for (l in n.labels) if (labelList.none { it.equals(l, true) }) labelList.add(l)
                loaded = true
                version++
                purgeTrash(app)
                // Only when every note was read: a note that couldn't be would look as if its photos were unused.
                if (rows == read.size) sweepMedia(app)
                val w = ArrayList(waiting)
                waiting.clear()
                for (f in w) f()
                changed()
            }
        }
    }

    fun whenLoaded(f: () -> Unit) { if (loaded) f() else waiting.add(f) }

    fun listen(f: () -> Unit) { listeners.add(f) }
    fun unlisten(f: () -> Unit) { listeners.remove(f) }

    private fun changed() {
        version++
        for (f in ArrayList(listeners)) f()
    }

    /** Keeps [n] (new or changed). [touch]: it counts as an edit (its "Edited" time moves). */
    fun put(ctx: Context, n: Note, touch: Boolean = true) {
        if (touch) n.edited = System.currentTimeMillis()
        n.rev++
        notes[n.id] = n
        for (l in n.labels) if (labelList.none { it.equals(l, true) }) { labelList.add(l); writeLabels() }
        val json = n.toJson().toString()
        val id = n.id
        val edited = n.edited
        writer.execute {
            try {
                db?.writableDatabase?.insertWithOnConflict("notes", null, ContentValues().apply {
                    put("id", id); put("json", json); put("edited", edited)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            } catch (e: Exception) {
                main.post { onWriteFailed?.invoke() }
            }
        }
        Widget.refresh(ctx)
        changed()
    }

    fun putAll(ctx: Context, list: List<Note>) {
        for (n in list) put(ctx, n, touch = false)
    }

    /** Gone for good: the note and its photos and voice notes (the trash's "Delete forever"). */
    fun deleteForever(ctx: Context, n: Note) {
        notes.remove(n.id)
        Reminders.cancel(ctx, n)
        val dir = media(ctx)
        val files = n.attachments.map { it.file }.filter { f -> notes.values.none { o -> o.attachments.any { it.file == f } } }
        val id = n.id
        writer.execute {
            try { db?.writableDatabase?.delete("notes", "id = ?", arrayOf(id)) } catch (e: Exception) { }
            for (f in files) File(dir, f).delete()
        }
        Widget.refresh(ctx)
        changed()
    }

    /**
     * Photos and recordings no note uses any more (the original of a photo you cropped, once the undo is
     * long past), a day after they were last touched.
     */
    private fun sweepMedia(ctx: Context) {
        val used = HashSet<String>()
        for (n in notes.values) for (a in n.attachments) used.add(a.file)
        val dir = media(ctx)
        val cut = System.currentTimeMillis() - 24 * 3600 * 1000L
        writer.execute {
            for (f in dir.listFiles() ?: emptyArray()) if (f.isFile && f.name !in used && f.lastModified() < cut) f.delete()
        }
    }

    /** Notes in the trash for more than a week are deleted, as in Keep. */
    fun purgeTrash(ctx: Context) {
        val cut = System.currentTimeMillis() - TRASH_DAYS * 24 * 3600 * 1000
        for (n in notes.values.filter { it.inTrash && it.trashed < cut }) deleteForever(ctx, n)
    }

    /** The day a note in the trash goes for good. */
    fun goesOn(n: Note): Long = n.trashed + TRASH_DAYS * 24 * 3600 * 1000

    // ---- Labels ----

    fun addLabel(name: String): String? {
        val t = name.trim()
        if (t.isEmpty()) return null
        labelList.firstOrNull { it.equals(t, true) }?.let { return it }
        labelList.add(t)
        writeLabels()
        changed()
        return t
    }

    fun renameLabel(ctx: Context, from: String, to: String) {
        val t = to.trim()
        if (t.isEmpty() || t == from) return
        val i = labelList.indexOf(from)
        if (i < 0) return
        if (labelList.any { it.equals(t, true) && it != from }) {
            // Renamed onto one that's there already: the two become one.
            labelList.removeAt(i)
        } else labelList[i] = t
        for (n in notes.values.filter { from in it.labels }) {
            n.labels.remove(from)
            if (n.labels.none { it.equals(t, true) }) n.labels.add(labelList.first { it.equals(t, true) })
            put(ctx, n, touch = false)
        }
        writeLabels()
        changed()
    }

    fun deleteLabel(ctx: Context, name: String) {
        labelList.remove(name)
        for (n in notes.values.filter { name in it.labels }) { n.labels.remove(name); put(ctx, n, touch = false) }
        writeLabels()
        changed()
    }

    fun restoreLabel(ctx: Context, name: String, at: Int, had: List<String>) {
        if (labelList.none { it == name }) labelList.add(at.coerceIn(0, labelList.size), name)
        for (id in had) notes[id]?.let { if (name !in it.labels) { it.labels.add(name); put(ctx, it, touch = false) } }
        writeLabels()
        changed()
    }

    private fun writeLabels() {
        val json = JSONArray(labelList).toString()
        writer.execute {
            try {
                db?.writableDatabase?.insertWithOnConflict("meta", null, ContentValues().apply { put("key", "labels"); put("value", json) },
                    SQLiteDatabase.CONFLICT_REPLACE)
            } catch (e: Exception) { }
        }
    }

    /** Waits until everything asked for so far has been written (before a backup reads the files, say). */
    fun drain() {
        val l = CountDownLatch(1)
        writer.execute { l.countDown() }
        l.await()
    }

    /** Set by the screen: a write didn't make it (a full phone, say). */
    var onWriteFailed: (() -> Unit)? = null

    private class Db(ctx: Context) : SQLiteOpenHelper(ctx, "notes.db", null, 1) {
        init { setWriteAheadLoggingEnabled(true) }
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY, json TEXT NOT NULL, edited INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }
}
