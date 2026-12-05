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

    /**
     * Each label's colour, an index into [NoteColor.ALL] (none if missing). Replaced whole on every
     * change, so a backup being written on another thread reads it safely.
     */
    @Volatile var labelColors: Map<String, Int> = emptyMap()
        private set
    /** Goes up when a label's colour changes, so cards know to repaint. */
    var labelRev = 0
        private set

    /**
     * The key locked notes are sealed with on the phone (the Keystore's; a plain one in tests). Sealing
     * and opening happen on the writer, so the board never waits for it.
     */
    var lockKey: KeySource = DeviceKey

    /** Whether each note was locked when last kept, so its history follows a lock put on or taken off. */
    private val lockedAs = HashMap<String, Boolean>()

    fun all(): Collection<Note> = notes.values
    fun get(id: String?): Note? = if (id == null) null else notes[id]

    fun media(ctx: Context): File = File(ctx.filesDir, "media").also { it.mkdirs() }

    /** Reads everything in the background; [whenLoaded] runs (on the main thread) once it's there. */
    fun load(ctx: Context) {
        val app = ctx.applicationContext
        filesDir = app.filesDir
        writer.execute {
            val d = Db(app)
            db = d
            beforeUpdate(app, d)
            val read = ArrayList<Note>()
            val lost = ArrayList<String>()
            val names = ArrayList<String>()
            val colors = HashMap<String, Int>()
            var rows = 0
            // Locked notes kept readable (from before they were sealed, or while the key couldn't be had): sealed now.
            val reseal = ArrayList<Note>()
            // Not every row could even be counted: photos are then never swept (they'd look unused).
            var broken = false
            try {
                for ((id, json) in storedRows(d.readableDatabase)) {
                    rows++
                    try {
                        val stored = org.json.JSONObject(json ?: throw IllegalStateException())
                        val n = Note.fromJson(unseal(stored))
                        read.add(n)
                        if (n.locked && !Seal.isSealed(stored)) reseal.add(n)
                    } catch (e: Exception) {
                        // Kept in the file just as it is (nothing here writes over it), and said so.
                        lost.add(id)
                    }
                }
            } catch (e: Exception) { broken = true }
            try {
                d.readableDatabase.rawQuery("SELECT value FROM meta WHERE key = 'labels'", null).use { c ->
                    if (c.moveToFirst()) JSONArray(c.getString(0)).let { a -> for (i in 0 until a.length()) names.add(a.getString(i)) }
                }
                d.readableDatabase.rawQuery("SELECT value FROM meta WHERE key = 'labelColors'", null).use { c ->
                    if (c.moveToFirst()) colors.putAll(readColors(org.json.JSONObject(c.getString(0))))
                }
            } catch (e: Exception) {
            }
            sweepHistory(d, System.currentTimeMillis())
            migrateLocks(d, read, reseal)
            main.post {
                notes.clear()
                for (n in read) notes[n.id] = n
                lockedAs.clear()
                for (n in read) lockedAs[n.id] = n.locked
                labelList.clear()
                labelList.addAll(names)
                labelColors = colors
                unreadable = lost
                // Labels a note has that aren't in the list (an import, say) join it.
                for (n in read) for (l in n.labels) if (labelList.none { it.equals(l, true) }) labelList.add(l)
                loaded = true
                version++
                purgeTrash(app)
                // Only when every note was read: a note that couldn't be would look as if its photos were unused.
                if (!broken && rows == read.size) sweepMedia(app)
                val w = ArrayList(waiting)
                waiting.clear()
                for (f in w) f()
                changed()
            }
        }
    }

    /** Notes kept in the file that this version couldn't read: left exactly as they are (Settings › Help says so). */
    @Volatile var unreadable: List<String> = emptyList()
        private set

    /**
     * Every note's row as stored (its id, and its JSON, or null if even that couldn't be read). One very large
     * note (a long drawing) can be too big for a single read, which used to stop every note after it from
     * loading: then each note is read on its own, a big one in pieces.
     */
    private fun storedRows(w: SQLiteDatabase): List<Pair<String, String?>> {
        try {
            val out = ArrayList<Pair<String, String?>>()
            w.rawQuery("SELECT id, json FROM notes", null).use { c -> while (c.moveToNext()) out.add((c.getString(0) ?: "") to c.getString(1)) }
            return out
        } catch (e: Exception) { }
        val ids = ArrayList<Pair<String, Long>>()
        w.rawQuery("SELECT id, length(json) FROM notes", null).use { c -> while (c.moveToNext()) ids.add((c.getString(0) ?: "") to c.getLong(1)) }
        val step = 200_000L
        return ids.map { (id, len) ->
            id to try {
                val sb = StringBuilder()
                var at = 1L
                while (at <= len) {
                    w.rawQuery("SELECT substr(json, ?, ?) FROM notes WHERE id = ?", arrayOf(at.toString(), step.toString(), id)).use { c -> if (c.moveToFirst()) sb.append(c.getString(0)) }
                    at += step
                }
                sb.toString()
            } catch (e: Exception) { null }
        }
    }

    /**
     * On the writer, before anything is read: the first time a new version of Notes opens, a copy of every
     * note just as it was kept ([Safety]). If it can't be written, nothing is marked, so the next start tries again.
     */
    private fun beforeUpdate(app: Context, d: Db) {
        val now = BuildInfo.build(app)
        try {
            val w = d.writableDatabase
            fun meta(k: String): String? = w.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(k)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
            val was = meta("app")?.toLongOrNull()
            if (was == now) return
            val rows = storedRows(w).mapNotNull { it.second }
            if (rows.isNotEmpty()) {
                // A locked note still readable in the file (from before sealing) goes into the copy sealed, or not at all.
                val safe = rows.mapNotNull { r ->
                    try {
                        val o = org.json.JSONObject(r)
                        if (!o.optBoolean("locked") || Seal.isSealed(o)) r else seal(r, true).takeIf { Seal.isSealed(org.json.JSONObject(it)) }
                    } catch (e: Exception) { r }
                }
                if (!Safety.write(app.filesDir, now, Safety.snapshot(safe, meta("labels"), meta("labelColors"), was ?: 0L, now, System.currentTimeMillis()))) return
            }
            w.insertWithOnConflict("meta", null, ContentValues().apply { put("key", "app"); put("value", now.toString()) }, SQLiteDatabase.CONFLICT_REPLACE)
        } catch (e: Exception) { }
    }

    /**
     * Settings › Backups › Notes from before an update: every note in the newest copy ([Safety]) that isn't
     * here now comes back as it was (nothing here is written over). [done] gets them, on the main thread.
     */
    fun bringBack(ctx: Context, done: (List<Note>) -> Unit) {
        val files = ctx.applicationContext.filesDir
        writer.execute {
            val copy = Safety.copies(Safety.dir(files)).firstOrNull()?.let { Safety.read(it) }
            val found = copy?.rows?.mapNotNull { o -> try { Note.fromJson(unseal(o)) } catch (e: Exception) { null } } ?: emptyList()
            main.post {
                val back = found.filter { it.id !in notes && it.id !in unreadable }
                for (n in back) put(ctx, n, touch = false)
                done(back)
            }
        }
    }

    /** When the newest copy from before an update was made, or 0 if there's none. */
    fun safetyAt(ctx: Context): Long = Safety.copies(Safety.dir(ctx.filesDir)).firstOrNull()?.lastModified() ?: 0L

    fun whenLoaded(f: () -> Unit) { if (loaded) f() else waiting.add(f) }

    fun listen(f: () -> Unit) { listeners.add(f) }
    fun unlisten(f: () -> Unit) { listeners.remove(f) }

    private fun changed() {
        version++
        for (f in ArrayList(listeners)) f()
    }

    /** When any note last changed in any way (kept in Prefs too, at most once a minute, for after a restart). */
    var changedAt = 0L
        private set
    private var stamped = 0L

    /** Something changed: the next automatic backup is due. */
    private fun stamp(ctx: Context) {
        if (!loaded) return
        val now = System.currentTimeMillis()
        changedAt = now
        if (now - stamped < 60_000L) return
        stamped = now
        NotesApp.prefs(ctx).changedAt = now
    }

    /** Keeps [n] (new or changed). [touch]: it counts as an edit (its "Edited" time moves). */
    fun put(ctx: Context, n: Note, touch: Boolean = true) {
        stamp(ctx)
        // A new note (made, shared in, imported) with no colour gets one when Colourful notes is on.
        if (n.color == 0 && !n.colourSet && !n.inTrash && n.id !in notes && loaded) n.color = NoteColor.forNew(ctx)
        if (touch) n.edited = System.currentTimeMillis()
        n.rev++
        notes[n.id] = n
        for (l in n.labels) if (labelList.none { it.equals(l, true) }) { labelList.add(l); writeLabels() }
        val json = n.toJson().toString()
        val id = n.id
        val edited = n.edited
        val locked = n.locked
        val was = lockedAs.put(id, locked)
        writer.execute {
            // A locked note's words are sealed before they reach the disk; taking the lock off keeps them plainly again.
            val stored = seal(json, locked)
            if (touch) db?.let { keepVersion(it, id, json, stored, edited, locked) }
            try {
                db?.writableDatabase?.insertWithOnConflict("notes", null, ContentValues().apply {
                    put("id", id); put("json", stored); put("edited", edited)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            } catch (e: Exception) {
                main.post { onWriteFailed?.invoke() }
            }
            // Its earlier versions follow the lock.
            if (was != null && was != locked) db?.let { resealHistory(it, id, locked) }
        }
        Widget.refresh(ctx)
        if (loaded) Shade.changed(ctx, n)
        changed()
    }

    fun putAll(ctx: Context, list: List<Note>) {
        for (n in list) put(ctx, n, touch = false)
    }

    /** Gone for good: the note and its photos and voice notes (the trash's "Delete forever"). */
    fun deleteForever(ctx: Context, n: Note) {
        stamp(ctx)
        Shade.gone(ctx, n.id)
        notes.remove(n.id)
        Reminders.cancel(ctx, n)
        val dir = media(ctx)
        val files = (n.attachments.map { it.file } + Seal.names(n.sealed)).filter { f -> notes.values.none { o -> o.attachments.any { it.file == f } || f in Seal.names(o.sealed) } }
        lockedAs.remove(n.id)
        val id = n.id
        writer.execute {
            try { db?.writableDatabase?.delete("notes", "id = ?", arrayOf(id)) } catch (e: Exception) { }
            db?.let { forgetHistory(it, id) }
            // A photo an earlier version of another note still shows stays, for as long as that version does.
            val kept = db?.let { historyFiles(it) }
            if (kept != null) for (f in files) if (f !in kept) File(dir, f).delete()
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
        for (n in notes.values) { for (a in n.attachments) used.add(a.file); used.addAll(Seal.names(n.sealed)) }
        val dir = media(ctx)
        val cut = System.currentTimeMillis() - 24 * 3600 * 1000L
        writer.execute {
            // Files an earlier version uses are kept too, so bringing that version back brings its photos.
            used.addAll(db?.let { historyFiles(it) } ?: return@execute)
            // And files a copy from before an update uses, so bringing a note back brings its photos.
            used.addAll(Safety.files(ctx.filesDir))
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

    /** A label's colour as an index into [NoteColor.ALL] (0: none). */
    fun labelColor(name: String): Int = (labelColors[name] ?: labelColors.entries.firstOrNull { it.key.equals(name, true) }?.value ?: 0)
        .coerceIn(0, NoteColor.ALL.size - 1)

    /** A label's colour itself, or 0 if it has none. */
    fun labelTint(name: String): Int = NoteColor.ALL[labelColor(name)]

    fun setLabelColor(name: String, color: Int) {
        val m = HashMap(labelColors)
        m.keys.removeAll { it.equals(name, true) }
        if (color != 0) m[name] = color
        labelColors = m
        labelRev++
        writeLabelColors()
        changed()
    }

    private fun writeLabelColors() {
        val json = org.json.JSONObject(labelColors as Map<*, *>).toString()
        writer.execute {
            try {
                db?.writableDatabase?.insertWithOnConflict("meta", null, ContentValues().apply { put("key", "labelColors"); put("value", json) },
                    SQLiteDatabase.CONFLICT_REPLACE)
            } catch (e: Exception) { }
        }
    }

    fun readColors(o: org.json.JSONObject?): Map<String, Int> {
        val out = HashMap<String, Int>()
        if (o == null) return out
        for (k in o.keys()) { val v = o.optInt(k); if (v in 1 until NoteColor.ALL.size) out[k] = v }
        return out
    }

    fun renameLabel(ctx: Context, from: String, to: String) {
        val t = to.trim()
        if (t.isEmpty() || t == from) return
        val i = labelList.indexOf(from)
        if (i < 0) return
        // Its colour goes with it (onto one that's there already, only if that one has none).
        val col = labelColor(t).takeIf { labelList.any { l -> l.equals(t, true) && l != from } && it != 0 } ?: labelColor(from)
        val m = HashMap(labelColors)
        m.keys.removeAll { it.equals(from, true) || it.equals(t, true) }
        if (col != 0) m[t] = col
        labelColors = m
        labelRev++
        writeLabelColors()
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

    /** Takes [name] off every note. Its colour is remembered, so Undo brings it back as it was. */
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

    // ---- History: each note's earlier versions, 7 days of them (the rules are in History) ----

    private var lastHistorySweep = 0L

    /** A note was opened to write in: the version it has now is closed off, so this visit's edits start a new one. */
    fun opened(n: Note) {
        if (n.inTrash || n.isEmpty || !loaded) return
        val id = n.id
        val json = n.toJson().toString()
        val edited = n.edited
        val locked = n.locked
        writer.execute {
            val d = db ?: return@execute
            try {
                val o = org.json.JSONObject(json)
                val key = historyKey(o, locked)
                val newest = newestVersion(d, id)
                when (History.onOpen(newest, key)) {
                    History.Step.ADD -> addVersion(d, id, edited, System.currentTimeMillis(), true, key, seal(json, locked), o)
                    History.Step.SEAL -> d.writableDatabase.execSQL("UPDATE history SET sealed = 1 WHERE row = ?", arrayOf<Any>(newest!!.row))
                    else -> {}
                }
            } catch (e: Exception) { }
        }
    }

    /** [n]'s earlier versions, oldest first, handed to [done] on the main thread (after every change asked for so far is written). */
    fun history(n: Note, done: (List<Version>) -> Unit) {
        val id = n.id
        writer.execute {
            val out = ArrayList<Version>()
            try {
                db?.readableDatabase?.rawQuery("SELECT row, note, at, born, sealed, key, json FROM history WHERE note = ? ORDER BY row", arrayOf(id))?.use { c ->
                    while (c.moveToNext()) {
                        // A locked note's versions are opened here; one that can't be is left out.
                        val o = try { unseal(org.json.JSONObject(c.getString(6))) } catch (e: Exception) { null } ?: continue
                        if (Seal.isSealed(o)) continue
                        out.add(Version(c.getLong(0), c.getString(1), c.getLong(2), c.getLong(3), c.getInt(4) != 0, c.getString(5), o.toString()))
                    }
                }
            } catch (e: Exception) { }
            main.post { done(out) }
        }
    }

    /**
     * Every note's earlier versions, for a backup: each as its note's id, when it was and began, and the
     * note as it was. Called on a backup's own thread; waits for everything asked so far to be written.
     */
    fun versionsForBackup(): List<org.json.JSONObject> {
        val out = ArrayList<org.json.JSONObject>()
        val l = CountDownLatch(1)
        writer.execute {
            try {
                db?.readableDatabase?.rawQuery("SELECT note, at, born, json FROM history ORDER BY row", null)?.use { c ->
                    while (c.moveToNext()) try {
                        val o = unseal(org.json.JSONObject(c.getString(3)))
                        if (Seal.isSealed(o)) continue
                        out.add(org.json.JSONObject().put("note", c.getString(0)).put("at", c.getLong(1)).put("born", c.getLong(2)).put("json", o))
                    } catch (e: Exception) { }
                }
            } catch (e: Exception) { }
            l.countDown()
        }
        l.await()
        return out
    }

    /**
     * Earlier versions from a backup (see [versionsForBackup]) join the history of notes that are here
     * and have none yet, oldest first; ones past the 7 days are left out.
     */
    fun restoreVersions(versions: List<org.json.JSONObject>) {
        if (versions.isEmpty()) return
        val now = System.currentTimeMillis()
        val rows = versions.filter { notes.containsKey(it.optString("note")) && !History.expired(it.optLong("born"), now) }
            .sortedBy { it.optLong("born") }
        val locked = rows.map { it.optString("note") }.filter { notes[it]?.locked == true }.toHashSet()
        if (rows.isEmpty()) return
        writer.execute {
            val d = db ?: return@execute
            val has = HashMap<String, Boolean>()
            for (v in rows) try {
                val id = v.getString("note")
                val fresh = has.getOrPut(id) {
                    d.readableDatabase.rawQuery("SELECT 1 FROM history WHERE note = ? LIMIT 1", arrayOf(id)).use { !it.moveToFirst() }
                }
                if (!fresh) continue
                val o = v.getJSONObject("json")
                if (Seal.isSealed(o)) continue
                addVersion(d, id, v.optLong("at"), v.optLong("born"), true, historyKey(o, id in locked), seal(o.toString(), id in locked), o)
            } catch (e: Exception) { }
        }
    }

    /** How much room the history takes in the database, and how many versions it holds; [done] on the main thread. */
    fun historyRoom(done: (Long, Int) -> Unit) {
        writer.execute {
            var bytes = 0L
            var count = 0
            try {
                db?.readableDatabase?.rawQuery("SELECT COUNT(*), COALESCE(SUM(LENGTH(json)), 0) FROM history", null)?.use { c ->
                    if (c.moveToFirst()) { count = c.getInt(0); bytes = c.getLong(1) }
                }
            } catch (e: Exception) { }
            main.post { done(bytes, count) }
        }
    }

    /**
     * Settings › Storage › Clear old history: every version started before [before] goes. [done] gets
     * them (on the main thread), so the pill can put them back with [putBackHistory].
     */
    fun clearHistory(before: Long, done: (List<ContentValues>) -> Unit) {
        writer.execute {
            val gone = ArrayList<ContentValues>()
            try {
                val d = db?.writableDatabase
                d?.rawQuery("SELECT row, note, at, born, sealed, key, json, files FROM history WHERE born < ?", arrayOf(before.toString()))?.use { c ->
                    while (c.moveToNext()) gone.add(ContentValues().apply {
                        put("row", c.getLong(0)); put("note", c.getString(1)); put("at", c.getLong(2)); put("born", c.getLong(3))
                        put("sealed", c.getInt(4)); put("key", c.getString(5)); put("json", c.getString(6)); put("files", c.getString(7))
                    })
                }
                d?.delete("history", "born < ?", arrayOf(before.toString()))
            } catch (e: Exception) { }
            main.post { done(gone) }
        }
    }

    /** The versions [clearHistory] took, back where they were (the pill's undo). */
    fun putBackHistory(rows: List<ContentValues>) {
        writer.execute {
            for (r in rows) try { db?.writableDatabase?.insertWithOnConflict("history", null, r, SQLiteDatabase.CONFLICT_IGNORE) } catch (e: Exception) { }
        }
    }

    /** Keeps [n] as it is now as one of its earlier versions, from [at] (the demo notes' history). */
    fun rememberVersion(n: Note, at: Long) {
        val id = n.id
        val json = n.toJson().toString()
        val locked = n.locked
        writer.execute {
            val d = db ?: return@execute
            try {
                val o = org.json.JSONObject(json)
                addVersion(d, id, at, at, true, historyKey(o, locked), seal(json, locked), o)
            } catch (e: Exception) { }
        }
    }

    /** On the writer: [json] was just kept for note [id]; it joins the newest version, or starts the next one. */
    private fun keepVersion(d: Db, id: String, json: String, stored: String, edited: Long, locked: Boolean) {
        try {
            val now = System.currentTimeMillis()
            var newest = newestVersion(d, id)
            if (newest == null) {
                // No history yet (a note last written more than a week ago, say): how it was before this edit comes first.
                d.readableDatabase.rawQuery("SELECT json, edited FROM notes WHERE id = ?", arrayOf(id)).use { c ->
                    if (c.moveToFirst()) {
                        val was = unseal(org.json.JSONObject(c.getString(0)))
                        if (!Seal.isSealed(was)) {
                            addVersion(d, id, c.getLong(1), now, true, historyKey(was, locked), seal(was.toString(), locked), was)
                            newest = newestVersion(d, id)
                        }
                    }
                }
            }
            val o = org.json.JSONObject(json)
            val key = historyKey(o, locked)
            when (History.onSave(newest, key, now)) {
                History.Step.ADD -> addVersion(d, id, edited, now, false, key, stored, o)
                History.Step.REPLACE -> d.writableDatabase.update("history", ContentValues().apply {
                    put("at", edited); put("key", key); put("json", stored); put("files", History.files(o).joinToString("/"))
                }, "row = ?", arrayOf(newest!!.row.toString()))
                else -> {}
            }
            if (now - lastHistorySweep > 6 * 3600_000L) sweepHistory(d, now)
        } catch (e: Exception) { }
    }

    private fun newestVersion(d: Db, id: String): Version? =
        d.readableDatabase.rawQuery("SELECT row, at, born, sealed, key FROM history WHERE note = ? ORDER BY row DESC LIMIT 1", arrayOf(id)).use { c ->
            if (c.moveToFirst()) Version(c.getLong(0), id, c.getLong(1), c.getLong(2), c.getInt(3) != 0, c.getString(4), "") else null
        }

    private fun addVersion(d: Db, id: String, at: Long, born: Long, sealed: Boolean, key: String, json: String, o: org.json.JSONObject) {
        d.writableDatabase.insert("history", null, ContentValues().apply {
            put("note", id); put("at", at); put("born", born); put("sealed", if (sealed) 1 else 0)
            put("key", key); put("json", json); put("files", History.files(o).joinToString("/"))
        })
    }

    private fun forgetHistory(d: Db, id: String) {
        try { d.writableDatabase.delete("history", "note = ?", arrayOf(id)) } catch (e: Exception) { }
    }

    /** Versions started more than 7 days ago go. */
    private fun sweepHistory(d: Db, now: Long) {
        lastHistorySweep = now
        try { d.writableDatabase.delete("history", "born < ?", arrayOf((now - History.KEEP).toString())) } catch (e: Exception) { }
    }

    /** Every file an earlier version still uses (null if the history couldn't be read: then nothing is swept). */
    private fun historyFiles(d: Db): Set<String>? = try {
        val out = HashSet<String>()
        d.readableDatabase.rawQuery("SELECT files FROM history", null).use { c ->
            while (c.moveToNext()) for (f in c.getString(0).split('/')) if (f.isNotEmpty()) out.add(f)
        }
        out
    } catch (e: Exception) { null }

    // ---- Locked notes, sealed on the disk (see Seal) ----

    private var filesDir: File? = null
    @Volatile private var historySecret: ByteArray? = null

    /**
     * The secret a locked note's history fingerprints are keyed with: 32 random bytes, kept on the disk only
     * sealed with the phone's key. Null if that key can't be had now (fingerprints stay plain until it can).
     */
    @Synchronized private fun historySecret(): ByteArray? {
        historySecret?.let { return it }
        val dir = filesDir ?: return null
        val k = lockKey.key() ?: return null
        val f = File(dir, "history.secret")
        val aad = "com.theprobyte.notes/history-secret/v1".toByteArray()
        val got = try {
            if (f.exists()) Seal.decrypt(k, f.readBytes(), aad)
            else {
                val fresh = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                val tmp = File(dir, "history.secret.tmp")
                tmp.writeBytes(Seal.encrypt(k, fresh, aad))
                if (!tmp.renameTo(f)) return null
                fresh
            }
        } catch (e: Exception) { null } ?: return null
        historySecret = got
        return got
    }

    /** What counts as a change to [o], as History keeps it: for a locked note, keyed so its words can't be guessed from it. */
    fun historyKey(o: org.json.JSONObject, locked: Boolean): String {
        val plain = History.key(o)
        if (!locked) return plain
        val secret = historySecret() ?: return plain
        return History.lockedKey(plain, secret)
    }

    /** On the writer: a note's JSON as it's kept on the disk: sealed if it's locked (kept readable only if the key can't be had now). */
    private fun seal(json: String, locked: Boolean): String {
        if (!locked) return json
        return try {
            val o = org.json.JSONObject(json)
            if (Seal.isSealed(o)) return json
            val k = lockKey.key() ?: return json
            Seal.close(o, k, Seal.DEVICE).toString()
        } catch (e: Exception) { json }
    }

    /** On the writer: a note's JSON from the disk, opened if it was sealed on this phone (as it was if it can't be). */
    private fun unseal(o: org.json.JSONObject): org.json.JSONObject {
        if (Seal.kind(o) != Seal.DEVICE) return o
        val k = lockKey.key() ?: return o
        return Seal.open(o, k) ?: o
    }

    /** On the writer: [id]'s earlier versions sealed (or kept plainly again), as the note now is. */
    private fun resealHistory(d: Db, id: String, locked: Boolean) {
        try {
            val rows = ArrayList<Pair<Long, String>>()
            d.readableDatabase.rawQuery("SELECT row, json FROM history WHERE note = ?", arrayOf(id)).use { c ->
                while (c.moveToNext()) rows.add(c.getLong(0) to c.getString(1))
            }
            for ((row, json) in rows) {
                val stored = org.json.JSONObject(json)
                // Already as it should be: left alone.
                if (Seal.isSealed(stored) == locked) continue
                val o = unseal(stored)
                if (Seal.isSealed(o)) continue
                val now = seal(o.toString(), locked)
                if (now != json) d.writableDatabase.update("history", ContentValues().apply { put("json", now) }, "row = ?", arrayOf(row.toString()))
            }
        } catch (e: Exception) { }
    }

    /**
     * On the writer, after reading: locked notes (and their history) still kept readable on the disk are
     * sealed, and history kept sealed for a note no longer locked is kept plainly. What was overwritten is
     * wiped from the database file (secure delete), and the journal emptied into it.
     */
    private fun migrateLocks(d: Db, read: List<Note>, reseal: List<Note>) {
        // No key now (the Keystore busy, say): everything stays as it is, and this is tried again next time.
        if (lockKey.key() == null) return
        try {
            for (n in reseal) {
                val json = n.toJson().toString()
                d.writableDatabase.update("notes", ContentValues().apply { put("json", seal(json, true)) }, "id = ?", arrayOf(n.id))
            }
            val locked = read.filter { it.locked }.map { it.id }.toHashSet()
            val ids = HashSet<String>()
            d.readableDatabase.rawQuery("SELECT DISTINCT note FROM history", null).use { c -> while (c.moveToNext()) ids.add(c.getString(0)) }
            var changed = reseal.isNotEmpty()
            for (id in ids) {
                // Only notes whose history doesn't match: a locked one with a readable version, or an unlocked one with a sealed version.
                val like = if (id in locked) "NOT LIKE" else "LIKE"
                val off = d.readableDatabase.rawQuery("SELECT 1 FROM history WHERE note = ? AND json $like '%\"sealed\":{%' LIMIT 1", arrayOf(id)).use { it.moveToFirst() }
                if (off) { resealHistory(d, id, id in locked); changed = true }
            }
            // Locked notes' history fingerprints kept as plain hashes (from before) are keyed now.
            historySecret()?.let { secret ->
                val rows = ArrayList<Pair<Long, String>>()
                d.readableDatabase.rawQuery("SELECT row, note, key FROM history WHERE key NOT LIKE 'h:%'", null).use { c ->
                    while (c.moveToNext()) if (c.getString(1) in locked) rows.add(c.getLong(0) to c.getString(2))
                }
                for ((row, k) in rows) d.writableDatabase.update("history", ContentValues().apply { put("key", History.lockedKey(k, secret)) }, "row = ?", arrayOf(row.toString()))
                if (rows.isNotEmpty()) changed = true
            }
            if (changed) d.readableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        } catch (e: Exception) { }
    }

    /** Waits until everything asked for so far has been written (before a backup reads the files, say). */
    fun drain() {
        val l = CountDownLatch(1)
        writer.execute { l.countDown() }
        l.await()
    }

    /** Set by the screen: a write didn't make it (a full phone, say). */
    var onWriteFailed: (() -> Unit)? = null

    /**
     * If SQLite ever finds notes.db damaged, Android's own way is to delete it. Here it's moved aside whole
     * (with its journal), so nothing is thrown away and it can still be got back from.
     */
    private val keepAside = android.database.DatabaseErrorHandler { db ->
        val path = db.path
        try { db.close() } catch (e: Exception) { }
        val stamp = System.currentTimeMillis()
        for (end in listOf("", "-wal", "-shm", "-journal")) File(path + end).let { f -> if (f.exists()) f.renameTo(File("$path.damaged-$stamp$end")) }
    }

    private class Db(ctx: Context) : SQLiteOpenHelper(ctx, "notes.db", null, 1, keepAside) {
        init { setWriteAheadLoggingEnabled(true) }
        override fun onOpen(db: SQLiteDatabase) {
            // Each note's earlier versions (see History): made here, so an older database gets it too.
            // What's overwritten or deleted (a locked note's words before they were sealed) is wiped, not left in free pages.
            try { db.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() } } catch (e: Exception) { }
            if (!db.isReadOnly) try {
                db.execSQL("CREATE TABLE IF NOT EXISTS history (row INTEGER PRIMARY KEY AUTOINCREMENT, note TEXT NOT NULL, at INTEGER NOT NULL, " +
                    "born INTEGER NOT NULL, sealed INTEGER NOT NULL, key TEXT NOT NULL, json TEXT NOT NULL, files TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS history_note ON history (note, row)")
            } catch (e: Exception) { }
        }
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY, json TEXT NOT NULL, edited INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }
}
