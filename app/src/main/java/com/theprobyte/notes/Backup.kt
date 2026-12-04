package com.theprobyte.notes

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Backups: one .zip with every note (as JSON) and its photos and voice notes. Written by hand
 * (Settings › Back up now) or by itself into a folder you picked, once a day when something changed,
 * keeping the newest 7. Syncthing (or anything that syncs a folder) can carry them to another device.
 * Restoring adds what's missing and keeps the newer copy of a note that's in both.
 */
object Backup {
    private val main = Handler(Looper.getMainLooper())
    private const val KEEP = 7
    private const val PREFIX = "Notes backup "

    /** The folder beside the daily zips that holds every photo, GIF and voice note once. */
    const val MEDIA = "media"

    /**
     * Writes everything to [out] (a background thread). [withMedia]: the photos and voice notes go in
     * the zip too (a backup saved by hand, all in one file); otherwise they're in the [MEDIA] folder
     * beside it (the daily ones) and the zip holds only the words.
     */
    fun write(ctx: Context, notes: List<Note>, labels: List<String>, out: OutputStream, withMedia: Boolean = true) {
        Store.drain()
        ZipOutputStream(out.buffered()).use { z ->
            val colors = Store.labelColors.filterKeys { k -> labels.any { it.equals(k, true) } }
            val root = BackupFormat.root(notes, labels, colors, if (withMedia) BackupFormat.MEDIA_IN_ZIP else BackupFormat.MEDIA_IN_FOLDER)
            z.putNextEntry(ZipEntry("notes.json"))
            z.write(root.toString().toByteArray())
            z.closeEntry()
            if (!withMedia) return@use
            val dir = Store.media(ctx)
            for (name in BackupFormat.files(notes)) {
                val f = File(dir, name)
                if (!f.exists()) continue
                z.putNextEntry(ZipEntry("$MEDIA/$name"))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }

    class Restored(val added: Int, val updated: Int)

    /**
     * A backup as read: its notes and labels (and labels' colours), and the photos and voice notes it
     * names that aren't on the phone yet ([missing]: a daily backup keeps them in the folder beside it).
     */
    class Read(val notes: List<Note>, val labels: List<String>, val colors: Map<String, Int>, val inFolder: Boolean) {
        val missing = HashSet<String>()
    }

    /** Reads a backup (an all-in-one zip, or a daily one whose files are in its folder); files in it are copied in. Background thread. */
    fun read(ctx: Context, uri: Uri): Read {
        var got: BackupFormat.Parsed? = null
        val dir = Store.media(ctx)
        ctx.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    when {
                        e.name == "notes.json" -> got = BackupFormat.parse(JSONObject(z.readBytes().toString(Charsets.UTF_8)))
                        e.name.startsWith("$MEDIA/") -> {
                            val name = e.name.removePrefix("$MEDIA/")
                            if (!BackupFormat.safeName(name)) continue
                            val f = File(dir, name)
                            if (!f.exists()) {
                                val tmp = File(dir, "$name.part")
                                tmp.outputStream().use { z.copyTo(it) }
                                tmp.renameTo(f)
                            }
                        }
                    }
                }
            }
        } ?: throw IllegalStateException("unreadable")
        val p = got ?: throw IllegalStateException("not a backup")
        if (p.notes.isEmpty() && p.labels.isEmpty()) throw IllegalStateException("not a backup")
        val r = Read(p.notes, p.labels, p.colors, p.media == BackupFormat.MEDIA_IN_FOLDER)
        for (name in BackupFormat.files(p.notes)) if (!File(dir, name).exists()) r.missing.add(name)
        return r
    }

    /**
     * Copies the files [r] still misses from the backup folder [tree] (its [MEDIA] folder, or [tree]
     * itself if it is one): background thread. What can't be found stays in [Read.missing].
     */
    fun fetchMedia(ctx: Context, tree: Uri, r: Read) {
        if (r.missing.isEmpty()) return
        try {
            val root = Docs.root(tree)
            val media = Docs.findDir(ctx, tree, root, MEDIA) ?: root
            val dir = Store.media(ctx)
            for (doc in Docs.list(ctx, tree, media)) {
                if (doc.dir || doc.name !in r.missing) continue
                try {
                    val tmp = File(dir, doc.name + ".part")
                    ctx.contentResolver.openInputStream(doc.uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } } ?: continue
                    if (tmp.renameTo(File(dir, doc.name))) r.missing.remove(doc.name) else tmp.delete()
                } catch (e: Exception) { }
            }
        } catch (e: Exception) { }
    }

    /** Puts a restored backup in place (main thread): adds what's missing, keeps the newer of two copies. */
    fun merge(ctx: Context, r: Read): Restored {
        var added = 0
        var updated = 0
        for (l in r.labels) Store.addLabel(l)
        // A label's colour comes over only if it has none here.
        for ((l, c) in r.colors) if (Store.labelColor(l) == 0) Store.setLabelColor(l, c)
        for (n in r.notes) {
            val have = Store.get(n.id)
            if (have == null) { Store.put(ctx, n, touch = false); added++; Reminders.schedule(ctx, n) }
            else if (n.edited > have.edited) { Store.put(ctx, n, touch = false); updated++; Reminders.schedule(ctx, n) }
        }
        return Restored(added, updated)
    }

    fun fileName(now: Long = System.currentTimeMillis()) = PREFIX + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now)) + ".zip"

    /** True while an automatic backup is being written (one at a time). */
    @Volatile private var running = false

    /**
     * The automatic backup, when Notes goes to the background: at most once a day, and only when
     * something changed since the last one. [done] hears whether it worked (or null if nothing was due).
     * How it went is kept (Settings › Backups says it, and opening Notes says when backups have stopped).
     */
    fun auto(ctx: Context, force: Boolean = false, done: ((Boolean?) -> Unit)? = null) {
        val p = NotesApp.prefs(ctx)
        val folder = p.backupFolder?.let { Uri.parse(it) }
        if (folder == null || !Store.loaded || running) { done?.invoke(null); return }
        val newest = Store.all().maxOfOrNull { maxOf(it.edited, it.trashed) } ?: 0L
        val now = System.currentTimeMillis()
        if (!force && p.backupProblem.isEmpty() && (newest <= p.lastBackup || now - p.lastBackup < 20 * 3600_000L)) { done?.invoke(null); return }
        val notes = Store.all().map { it.copy() }
        val labels = ArrayList(Store.labels)
        val app = ctx.applicationContext
        running = true
        Thread {
            val problem = try {
                toFolder(app, folder, notes, labels, now)
                BackupStatus.OK
            } catch (e: Throwable) { BackupStatus.of(e) }
            main.post {
                running = false
                p.backupTried = now
                p.backupProblem = problem
                if (problem == BackupStatus.OK) p.lastBackup = now
                done?.invoke(problem == BackupStatus.OK)
            }
        }.start()
    }

    /**
     * The daily backup into the picked folder: first each photo, GIF and voice note not already in its
     * [MEDIA] folder (whole files only), then the day's zip with the words, then the old zips past the
     * newest 7 and media no backup has needed for 30 days are swept. Background thread.
     */
    private fun toFolder(app: Context, tree: Uri, notes: List<Note>, labels: List<String>, now: Long) {
        val root = Docs.root(tree)
        val media = Docs.dir(app, tree, root, MEDIA)
        val there = Docs.list(app, tree, media)
        val byName = there.associateBy { it.name }
        val local = Store.media(app)
        val used = BackupFormat.files(notes)
        for (name in used) {
            val f = File(local, name)
            if (!f.exists()) continue
            val have = byName[name]
            // Each file is written once (a file's name never changes what's in it).
            if (have != null && (have.size == f.length() || have.size == 0L)) continue
            Docs.write(app, media, name, Media.mime(name), there) { o -> f.inputStream().use { it.copyTo(o) } }
        }
        val name = fileName(now)
        val existing = Docs.list(app, tree, root)
        Docs.write(app, root, name, "application/zip", existing) { write(app, notes, labels, it, withMedia = false) }
        // Only the newest 7 days are kept.
        val old = existing.filter { !it.dir && it.name.startsWith(PREFIX) && it.name.endsWith(".zip") && it.name != name }
            .sortedByDescending { it.name }.drop(KEEP - 1)
        for (o in old) Docs.delete(app, o.uri)
        sweep(app, tree, media, used, now)
    }

    /**
     * Media in the backup folder no backup has needed for 30 days goes (the 7 daily zips only ever
     * need the last week's). When each file was last needed is kept on the phone.
     */
    private fun sweep(app: Context, tree: Uri, media: Uri, used: Set<String>, now: Long) {
        val book = File(app.filesDir, "backup-media.json")
        val seen = HashMap<String, Long>()
        try { JSONObject(book.readText()).let { o -> for (k in o.keys()) seen[k] = o.optLong(k) } } catch (e: Exception) { }
        val there = Docs.list(app, tree, media).filter { !it.dir }
        val (keep, gone) = MediaSweep.plan(seen, there.map { it.name }, used, now)
        for (d in there) if (d.name in gone) Docs.delete(app, d.uri)
        try {
            val tmp = File(app.filesDir, "backup-media.json.part")
            tmp.writeText(JSONObject(keep as Map<*, *>).toString())
            tmp.renameTo(book)
        } catch (e: Exception) { }
    }

    /**
     * Opening Notes: if the automatic backups have stopped (the last one failed, or none has worked for
     * 3 days though notes changed), the pill says so, at most once a day; FIX opens Settings › Backups.
     */
    fun nag(host: MainActivity) {
        Store.whenLoaded {
            val p = NotesApp.prefs(host)
            val newest = Store.all().maxOfOrNull { maxOf(it.edited, it.trashed) } ?: 0L
            val now = System.currentTimeMillis()
            if (!BackupStatus.stopped(p.backupFolder != null, p.lastBackup, p.backupSince, p.backupProblem, newest, now)) return@whenLoaded
            if (!BackupStatus.nagDue(p.backupNagged, now)) return@whenLoaded
            p.backupNagged = now
            host.undo.show("Backups have stopped", "FIX", Retro.BRICK, forMs = 9000L) {
                host.push(SettingsPageScreen(host, SettingsPage.BACKUP))
            }
        }
    }

    /** How the automatic backups are going, in a few plain words (for Settings › Backups). */
    fun lastResult(ctx: Context): String? {
        val p = NotesApp.prefs(ctx)
        if (p.backupFolder == null) return null
        val problem = p.backupProblem
        return when {
            problem.isNotEmpty() -> BackupStatus.words(problem)
            p.lastBackup > 0 -> "Worked " + SettingsUi.ago(p.lastBackup)
            else -> "Not tried yet"
        }
    }

    /** Debug builds' screenshots only: a made-up folder's name, so Settings › Backups shows backups on. */
    @Volatile var demoFolder: String? = null

    /** The folder's name, for Settings. */
    fun folderName(ctx: Context): String? {
        val s = NotesApp.prefs(ctx).backupFolder ?: return null
        demoFolder?.let { return it }
        return try {
            val tree = Uri.parse(s)
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            ctx.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) { null }
    }
}

/**
 * How the automatic backups are going, in plain Kotlin (so it can be tested off the phone): what went
 * wrong, in words, and when that's worth a pill.
 */
object BackupStatus {
    const val OK = ""
    /** The folder is gone, or Notes may no longer write there (the permission was taken back). */
    const val FOLDER = "folder"
    /** The folder's storage is full. */
    const val FULL = "full"
    /** Anything else that stopped the file being written. */
    const val WRITE = "write"

    const val STALE = 3 * 24 * 3600_000L
    const val NAG_GAP = 24 * 3600_000L

    /** What [e] means for the person. */
    fun of(e: Throwable): String {
        val msg = (e.message ?: "") + " " + (e.cause?.message ?: "")
        return when {
            msg.contains("ENOSPC") || msg.contains("No space", ignoreCase = true) -> FULL
            e is SecurityException || e is java.io.FileNotFoundException || e is IllegalArgumentException -> FOLDER
            else -> WRITE
        }
    }

    fun words(problem: String): String = when (problem) {
        OK -> "Worked"
        FOLDER -> "Couldn't reach the folder. Pick it again"
        FULL -> "The folder's storage is full. Make some room there"
        else -> "Couldn't write to the folder. Pick it again"
    }

    /**
     * Backups are on ([on]) but have stopped: the last one failed, or none has worked for 3 days
     * (counted from the last that did, or from when the folder was picked) though notes changed since.
     */
    fun stopped(on: Boolean, lastOk: Long, since: Long, problem: String, newest: Long, now: Long): Boolean {
        if (!on) return false
        if (problem.isNotEmpty()) return true
        val from = maxOf(lastOk, since)
        return from > 0 && newest > lastOk && now - from > STALE
    }

    /** At most once a day. */
    fun nagDue(lastNag: Long, now: Long): Boolean = now - lastNag >= NAG_GAP || now < lastNag
}

/**
 * What a backup's notes.json holds, in plain Kotlin (so it can be tested off the phone): every note as
 * JSON, the labels and their colours, and where the photos and voice notes are ([MEDIA_IN_ZIP]: in the
 * zip beside it; [MEDIA_IN_FOLDER]: in the media folder beside the zip). Version 1 backups (always all
 * in one zip) read the same.
 */
object BackupFormat {
    const val VERSION = 2
    const val MEDIA_IN_ZIP = "zip"
    const val MEDIA_IN_FOLDER = "folder"

    class Parsed(val notes: List<Note>, val labels: List<String>, val colors: Map<String, Int>, val media: String)

    fun root(notes: Collection<Note>, labels: List<String>, colors: Map<String, Int>, media: String): JSONObject {
        val root = JSONObject().put("app", "notes").put("version", VERSION).put("media", media).put("labels", JSONArray(labels))
            .put("labelColors", JSONObject(colors as Map<*, *>))
        val arr = JSONArray()
        for (n in notes) arr.put(n.toJson())
        root.put("notes", arr)
        return root
    }

    fun parse(o: JSONObject): Parsed {
        val labels = ArrayList<String>()
        o.optJSONArray("labels")?.let { a -> for (i in 0 until a.length()) labels.add(a.getString(i)) }
        val colors = HashMap<String, Int>()
        o.optJSONObject("labelColors")?.let { c -> for (k in c.keys()) { val v = c.optInt(k); if (v in 1 until NoteColor.ALL.size) colors[k] = v } }
        val notes = ArrayList<Note>()
        o.optJSONArray("notes")?.let { a ->
            // One note that can't be read doesn't stop the rest.
            for (i in 0 until a.length()) try { notes.add(Note.fromJson(a.getJSONObject(i))) } catch (e: Exception) { }
        }
        return Parsed(notes, labels, colors, o.optString("media", MEDIA_IN_ZIP))
    }

    /** Every file the notes use, each once. */
    fun files(notes: Collection<Note>): LinkedHashSet<String> {
        val out = LinkedHashSet<String>()
        for (n in notes) for (a in n.attachments) if (safeName(a.file)) out.add(a.file)
        return out
    }

    /** A plain file name (no folders, nothing hidden), safe to write into Notes' own media folder. */
    fun safeName(name: String): Boolean = name.isNotEmpty() && !name.contains('/') && !name.contains('\\') && !name.startsWith(".") && name.length < 200
}

/**
 * Which files in the backup folder's media go: one no backup has needed for 30 days, and parts left
 * from a write that never finished. [seen] is when each file was last needed; what comes back is the
 * book to keep and the names to delete.
 */
object MediaSweep {
    const val KEEP = 30 * 24 * 3600_000L

    fun plan(seen: Map<String, Long>, there: Collection<String>, used: Set<String>, now: Long): Pair<Map<String, Long>, Set<String>> {
        val keep = HashMap<String, Long>()
        val gone = HashSet<String>()
        for (name in there) {
            if (name.endsWith(".part")) { gone.add(name); continue }
            // First seen now: it counts from today (a file from another phone, say).
            val last = if (name in used) now else seen[name] ?: now
            if (now - last > KEEP) gone.add(name) else keep[name] = last
        }
        return keep to gone
    }
}
