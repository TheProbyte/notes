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

    /** Where a locked note's files wait, still sealed, until their backup password is typed. */
    fun sealedDir(ctx: Context): File = File(ctx.filesDir, "sealed").also { it.mkdirs() }

    /** Thrown when a backup password is set but its key can't be had now: the backup isn't written readable instead. */
    class NoPasswordKey : Exception("no key")

    /**
     * What a backup holds, taken on the main thread ([take]): every note, the labels and their colours,
     * and the settings worth carrying; each note's 7-day history and the backup password's key are
     * read on the backup's own thread ([load]).
     */
    class Snapshot(val notes: List<Note>, val labels: List<String>, val colors: Map<String, Int>, val settings: JSONObject, private val wantsKey: Boolean) {
        /** Every note's earlier versions (see [Store.versionsForBackup]). */
        var versions: List<JSONObject> = emptyList()
            private set
        /** The backup password's key: locked notes and their files are sealed with it. Null: none set. */
        var pw: PasswordKey? = null
            private set
        /** Which files go plainly, which sealed, and which are still waiting for their password. */
        lateinit var files: BackupFormat.Files
            private set

        /** Background thread: waits for what's being written, then reads the history and the key. */
        fun load(ctx: Context): Snapshot {
            versions = Store.versionsForBackup()
            if (wantsKey) pw = passwordKey(ctx) ?: throw NoPasswordKey()
            files = BackupFormat.plan(notes, versions, pw != null)
            return this
        }
    }

    /** Main thread: what goes in a backup now. */
    fun take(ctx: Context): Snapshot {
        val labels = ArrayList(Store.labels)
        val p = NotesApp.prefs(ctx)
        return Snapshot(Store.all().map { it.copy() }, labels, Store.labelColors.filterKeys { k -> labels.any { it.equals(k, true) } },
            SettingsCarry.pack(p.all()), p.backupKey != null)
    }

    /**
     * Writes [s] (loaded) to [out] (a background thread). [withMedia]: the photos and voice notes go in
     * the zip too (a backup saved by hand, all in one file); otherwise they're in the [MEDIA] folder
     * beside it (the daily ones) and the zip holds only the words, the settings and the history.
     */
    fun write(ctx: Context, s: Snapshot, out: OutputStream, withMedia: Boolean = true) {
        ZipOutputStream(out.buffered()).use { z ->
            val root = BackupFormat.root(s.notes, s.labels, s.colors, if (withMedia) BackupFormat.MEDIA_IN_ZIP else BackupFormat.MEDIA_IN_FOLDER, s.pw)
            entry(z, "notes.json", root.toString())
            entry(z, "settings.json", s.settings.toString())
            entry(z, "history.json", BackupFormat.history(s.versions, s.notes, s.pw).toString())
            if (!withMedia) return@use
            val dir = Store.media(ctx)
            for (name in s.files.plain) {
                val f = File(dir, name)
                if (!f.exists()) continue
                z.putNextEntry(ZipEntry("$MEDIA/$name"))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
            val pw = s.pw
            if (pw != null) for (name in s.files.sealed) {
                val f = File(dir, name)
                if (!f.exists()) continue
                z.putNextEntry(ZipEntry("$MEDIA/" + pw.fileName(name)))
                z.write(Seal.sealFile(pw.key, pw.salt, pw.iterations, name, f.readBytes()))
                z.closeEntry()
            }
            for (f in waitingFiles(ctx, s.files.waiting)) {
                z.putNextEntry(ZipEntry("$MEDIA/" + f.name))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }

    /** The sealed files kept on the phone for notes still waiting for their password. */
    private fun waitingFiles(ctx: Context, names: Set<String>): List<File> {
        if (names.isEmpty()) return emptyList()
        return (sealedDir(ctx).listFiles() ?: emptyArray()).filter { f -> Seal.plainName(f.name)?.let { it in names } == true }
    }

    private fun entry(z: ZipOutputStream, name: String, text: String) {
        z.putNextEntry(ZipEntry(name))
        z.write(text.toByteArray())
        z.closeEntry()
    }

    /** "Save a backup…": everything in one zip at [uri]; [done] hears how many notes went (null if it couldn't be written). */
    fun saveCopy(ctx: Context, uri: Uri, done: (Int?) -> Unit) {
        val s = take(ctx)
        val app = ctx.applicationContext
        Thread {
            val ok = try {
                s.load(app)
                app.contentResolver.openOutputStream(uri, "wt")?.use { write(app, s, it) } != null
            } catch (e: Exception) { false }
            main.post { done(if (ok) s.notes.size else null) }
        }.start()
    }

    // ---- The backup password ----

    private val WRAP = "com.theprobyte.notes/backup-key/v1".toByteArray()
    @Volatile private var cachedPw: PasswordKey? = null

    /** Whether a backup password is set. */
    fun hasPassword(ctx: Context) = NotesApp.prefs(ctx).backupKey != null

    /** Background thread: the backup password's key (opened with the phone's own key), or null if none is set or it can't be had. */
    fun passwordKey(ctx: Context): PasswordKey? {
        val p = NotesApp.prefs(ctx)
        val wrapped = p.backupKey ?: return null
        val salt = p.backupSalt?.let { try { Seal.unb64(it) } catch (e: Exception) { null } } ?: return null
        cachedPw?.let { if (it.salt.contentEquals(salt)) return it }
        val dk = DeviceKey.key() ?: return null
        val raw = try { Seal.decrypt(dk, Seal.unb64(wrapped), WRAP) } catch (e: Exception) { return null }
        return PasswordKey(javax.crypto.spec.SecretKeySpec(raw, "AES"), salt, p.backupIter).also { cachedPw = it }
    }

    /**
     * Sets the backup password (background thread: making its key takes a moment). Only its key is
     * kept, sealed with the phone's own key; the password itself is never stored. False if the phone's
     * key can't be had.
     */
    fun setPassword(ctx: Context, password: CharArray): Boolean {
        val salt = Seal.salt()
        val k = Seal.passwordKey(password, salt)
        password.fill(' ')
        val dk = DeviceKey.key() ?: return false
        val wrapped = try { Seal.encrypt(dk, k.encoded, WRAP) } catch (e: Exception) { return false }
        val p = NotesApp.prefs(ctx)
        p.backupSalt = Seal.b64(salt)
        p.backupIter = Seal.ITERATIONS
        p.backupKey = Seal.b64(wrapped)
        cachedPw = PasswordKey(k, salt, Seal.ITERATIONS)
        return true
    }

    /** No backup password any more (main thread); what it was, for the pill's undo. */
    fun clearPassword(ctx: Context): Triple<String?, String?, Int> {
        val p = NotesApp.prefs(ctx)
        val was = Triple(p.backupKey, p.backupSalt, p.backupIter)
        p.backupKey = null
        p.backupSalt = null
        cachedPw = null
        return was
    }

    fun putPassword(ctx: Context, was: Triple<String?, String?, Int>) {
        val p = NotesApp.prefs(ctx)
        p.backupSalt = was.second
        p.backupIter = was.third
        p.backupKey = was.first
        cachedPw = null
    }

    /** Keys a password makes for each salt in a backup, made once each (background thread). */
    class Keys(private val password: CharArray?, own: PasswordKey?) {
        private val made = HashMap<String, PasswordKey?>()
        init { if (own != null) made[Seal.b64(own.salt)] = own }

        fun forSalt(salt: ByteArray, iterations: Int): PasswordKey? {
            val k = Seal.b64(salt)
            made[k]?.let { return it }
            if (password == null || made.containsKey(k)) return null
            val got = try { PasswordKey(Seal.passwordKey(password, salt, iterations), salt, iterations) } catch (e: Exception) { null }
            made[k] = got
            return got
        }

        fun forNote(sealed: JSONObject): PasswordKey? {
            val salt = Seal.salt(sealed) ?: return null
            return forSalt(salt, Seal.iterations(sealed))
        }

        fun wipe() { password?.fill(' ') }
    }

    /**
     * Opens what [keys] can of [notes] that are sealed with a backup password: each becomes readable
     * (still locked), its files opened into Notes' media. What can't be opened comes back as it was.
     * Background thread.
     */
    fun openSealed(ctx: Context, notes: List<Note>, keys: Keys): List<Note> = notes.map { n ->
        val s = n.sealed?.let { try { JSONObject(it) } catch (e: Exception) { null } }
        if (s == null || s.optString("k") != Seal.PASSWORD) return@map n
        val k = keys.forNote(s) ?: return@map n
        val opened = Seal.open(n.toJson(), k.key) ?: return@map n
        val o = try { Note.fromJson(opened) } catch (e: Exception) { return@map n }
        openFiles(ctx, o.attachments.map { it.file }.toSet(), keys)
        o
    }

    /** Opens the sealed files kept for [names] into Notes' media (where they aren't already), each with its own salt's key. */
    private fun openFiles(ctx: Context, names: Set<String>, keys: Keys) {
        val media = Store.media(ctx)
        for (f in sealedDir(ctx).listFiles() ?: emptyArray()) {
            val name = Seal.plainName(f.name) ?: continue
            if (name !in names || !BackupFormat.safeName(name)) continue
            val out = File(media, name)
            if (out.exists()) { f.delete(); continue }
            try {
                val bytes = f.readBytes()
                val (salt, iter) = Seal.fileSalt(bytes) ?: continue
                val k = keys.forSalt(salt, iter) ?: continue
                val plain = Seal.openFile(k.key, name, bytes) ?: continue
                val tmp = File(media, "$name.part")
                tmp.writeBytes(plain)
                if (tmp.renameTo(out)) f.delete() else tmp.delete()
            } catch (e: Exception) { }
        }
    }

    /** The versions in a backup that [keys] can open, opened (the rest are left out). */
    fun openVersions(versions: List<JSONObject>, keys: Keys): List<JSONObject> = versions.mapNotNull { v ->
        val j = v.optJSONObject("json") ?: return@mapNotNull null
        val s = j.optJSONObject("sealed") ?: return@mapNotNull v
        if (s.optString("k") != Seal.PASSWORD) return@mapNotNull null
        val k = keys.forNote(s) ?: return@mapNotNull null
        val o = Seal.open(j, k.key) ?: return@mapNotNull null
        JSONObject(v.toString()).put("json", o)
    }

    /** Notes here still sealed with a backup password (restored before it was typed). */
    fun waiting(): List<Note> = Store.all().filter { BackupFormat.waitingForPassword(it) }

    /**
     * Settings › Backups: opens the notes still waiting for their backup password with [password]
     * (background), then keeps them (main thread). [done] hears how many opened and how many still wait.
     */
    fun openWaiting(ctx: Context, password: CharArray, done: (Int, Int) -> Unit) {
        val notes = waiting().map { it.copy() }
        val app = ctx.applicationContext
        Thread {
            val keys = Keys(password, null)
            val out = try { openSealed(app, notes, keys) } catch (e: Exception) { notes }
            keys.wipe()
            main.post {
                var opened = 0
                for (n in out) if (n.sealed == null && Store.get(n.id)?.sealed != null) { Store.put(app, n, touch = false); Reminders.schedule(app, n); opened++ }
                done(opened, waiting().size)
            }
        }.start()
    }

    class Restored(val added: Int, val updated: Int)

    /**
     * A backup as read: its notes and labels (and labels' colours), and the photos and voice notes it
     * names that aren't on the phone yet ([missing]: a daily backup keeps them in the folder beside it).
     */
    class Read(var notes: List<Note>, val labels: List<String>, val colors: Map<String, Int>, val inFolder: Boolean) {
        val missing = HashSet<String>()
        /** Its settings (none in a backup from before they were carried). */
        var settings: Map<String, Any> = emptyMap()
        /** Its notes' earlier versions (none in an older backup). */
        var versions: List<JSONObject> = emptyList()
        /** Locked notes in it still sealed with a backup password. */
        val sealed: Int get() = notes.count { BackupFormat.waitingForPassword(it) }
    }

    /** Reads a backup (an all-in-one zip, or a daily one whose files are in its folder); files in it are copied in. Background thread. */
    fun read(ctx: Context, uri: Uri): Read {
        var got: BackupFormat.Parsed? = null
        var settings: Map<String, Any> = emptyMap()
        var versions: List<JSONObject> = emptyList()
        val dir = Store.media(ctx)
        val sealedDir = sealedDir(ctx)
        ctx.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    when {
                        e.name == "notes.json" -> got = BackupFormat.parse(JSONObject(z.readBytes().toString(Charsets.UTF_8)))
                        e.name == "settings.json" -> settings = try { SettingsCarry.unpack(JSONObject(z.readBytes().toString(Charsets.UTF_8))) } catch (x: Exception) { emptyMap() }
                        e.name == "history.json" -> versions = try { BackupFormat.readHistory(JSONObject(z.readBytes().toString(Charsets.UTF_8))) } catch (x: Exception) { emptyList() }
                        e.name.startsWith("$MEDIA/") -> {
                            val name = e.name.removePrefix("$MEDIA/")
                            if (!BackupFormat.safeName(name)) continue
                            // A locked note's sealed file waits beside Notes' media until its password opens it.
                            val f = if (Seal.plainName(name) != null) File(sealedDir, name) else File(dir, name)
                            if (!f.exists()) {
                                val tmp = File(f.parentFile, "$name.part")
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
        r.settings = settings
        r.versions = versions
        val waiting = (sealedDir.list() ?: emptyArray()).mapNotNull { Seal.plainName(it) }.toHashSet()
        for (name in BackupFormat.plan(p.notes, versions, false).plain + BackupFormat.waitingNames(p.notes))
            if (!File(dir, name).exists() && name !in waiting) r.missing.add(name)
        // Sealed with this phone's own backup password: opened at once.
        val own = passwordKey(ctx)
        if (own != null && r.sealed > 0) {
            val keys = Keys(null, own)
            r.notes = openSealed(ctx, r.notes, keys)
            r.versions = openVersions(r.versions, keys)
        }
        return r
    }

    /** Opens what [password] can of [r]'s sealed notes and versions (background thread); true if any opened. */
    fun openRead(ctx: Context, r: Read, password: CharArray): Boolean {
        val before = r.sealed
        val keys = Keys(password, passwordKey(ctx))
        r.notes = openSealed(ctx, r.notes, keys)
        r.versions = openVersions(r.versions, keys)
        keys.wipe()
        return r.sealed < before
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
            val sealedDir = sealedDir(ctx)
            for (doc in Docs.list(ctx, tree, media)) {
                if (doc.dir || !BackupFormat.safeName(doc.name)) continue
                val plain = Seal.plainName(doc.name)
                val name = plain ?: doc.name
                if (name !in r.missing) continue
                try {
                    val into = if (plain != null) sealedDir else dir
                    val tmp = File(into, doc.name + ".part")
                    ctx.contentResolver.openInputStream(doc.uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } } ?: continue
                    if (tmp.renameTo(File(into, doc.name))) r.missing.remove(name) else tmp.delete()
                } catch (e: Exception) { }
            }
            // Files of notes opened with this phone's own password, fetched just now.
            val own = passwordKey(ctx)
            if (own != null) openFiles(ctx, r.notes.flatMap { n -> n.attachments.map { it.file } }.toSet(), Keys(null, own))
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
            // A note still sealed never takes the place of one that can be read.
            else if (n.edited > have.edited && (n.sealed == null || have.sealed != null)) { Store.put(ctx, n, touch = false); updated++; Reminders.schedule(ctx, n) }
        }
        // Earlier versions come back for notes with no history here yet (a new phone, say).
        Store.restoreVersions(r.versions)
        return Restored(added, updated)
    }

    /** The backup's settings put in place (main thread); true if any changed. */
    fun restoreSettings(ctx: Context, r: Read): Boolean = r.settings.isNotEmpty() && NotesApp.prefs(ctx).restore(r.settings)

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
        val newest = maxOf(Store.all().maxOfOrNull { maxOf(it.edited, it.trashed) } ?: 0L, p.changedAt, Store.changedAt)
        val now = System.currentTimeMillis()
        if (!force && p.backupProblem.isEmpty() && (newest <= p.lastBackup || now - p.lastBackup < 20 * 3600_000L)) { done?.invoke(null); return }
        val snap = take(ctx)
        val app = ctx.applicationContext
        running = true
        Thread {
            val problem = try {
                toFolder(app, folder, snap.load(app), now)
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
    private fun toFolder(app: Context, tree: Uri, s: Snapshot, now: Long) {
        val root = Docs.root(tree)
        val media = Docs.dir(app, tree, root, MEDIA)
        val there = Docs.list(app, tree, media)
        val byName = there.associateBy { it.name }
        val local = Store.media(app)
        // Every file a note or its history needs is kept in the folder, here on the phone or not
        // (the folder's copy may be the only one left).
        val used = HashSet<String>(s.files.plain + s.files.sealed + s.files.waiting)
        for (name in s.files.plain) {
            val f = File(local, name)
            if (!f.exists()) continue
            val have = byName[name]
            // Each file is written once (a file's name never changes what's in it).
            // (A size the folder's app doesn't report counts as written; a copy that really is empty is written again.)
            if (have != null && (have.size == f.length() || have.size < 0L)) continue
            Docs.write(app, media, name, Media.mime(name), there) { o -> f.inputStream().use { it.copyTo(o) } }
        }
        // A locked note's files, with a backup password: sealed with it, and no readable copy left beside them.
        val pw = s.pw
        if (pw != null) for (name in s.files.sealed) {
            val f = File(local, name)
            if (!f.exists()) continue
            val sealedName = pw.fileName(name)
            byName[name]?.let { Docs.delete(app, it.uri) }
            if (byName[sealedName] != null) continue
            Docs.write(app, media, sealedName, "application/octet-stream", there) { o -> o.write(Seal.sealFile(pw.key, pw.salt, pw.iterations, name, f.readBytes())) }
        }
        // Notes still waiting for their password: their sealed files, as they came.
        for (f in waitingFiles(app, s.files.waiting)) {
            if (byName[f.name] != null) continue
            Docs.write(app, media, f.name, "application/octet-stream", there) { o -> f.inputStream().use { it.copyTo(o) } }
        }
        val name = fileName(now)
        val existing = Docs.list(app, tree, root)
        Docs.write(app, root, name, "application/zip", existing) { write(app, s, it, withMedia = false) }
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
        // A sealed copy counts as the file it stands for.
        val inUse = there.map { it.name }.filter { (Seal.plainName(it) ?: it) in used }.toSet()
        val (keep, gone) = MediaSweep.plan(seen, there.map { it.name }, inUse, now)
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
            val newest = maxOf(Store.all().maxOfOrNull { maxOf(it.edited, it.trashed) } ?: 0L, p.changedAt, Store.changedAt)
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
    /** A backup password is set, but its key couldn't be had: nothing is written readable instead. */
    const val KEY = "key"

    const val STALE = 3 * 24 * 3600_000L
    const val NAG_GAP = 24 * 3600_000L

    /** What [e] means for the person. */
    fun of(e: Throwable): String {
        val msg = (e.message ?: "") + " " + (e.cause?.message ?: "")
        return when {
            e is Backup.NoPasswordKey -> KEY
            msg.contains("ENOSPC") || msg.contains("No space", ignoreCase = true) -> FULL
            e is SecurityException || e is java.io.FileNotFoundException || e is IllegalArgumentException -> FOLDER
            else -> WRITE
        }
    }

    fun words(problem: String): String = when (problem) {
        OK -> "Worked"
        FOLDER -> "Couldn't reach the folder. Pick it again"
        FULL -> "The folder's storage is full. Make some room there"
        KEY -> "Couldn't seal locked notes for it. Set the backup password again"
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

    /**
     * The backup's notes.json. With a backup password ([pw]), a locked note's words go in sealed with it
     * (see [Seal]); without one they go in readable, as Settings › Backups says.
     */
    fun root(notes: Collection<Note>, labels: List<String>, colors: Map<String, Int>, media: String, pw: PasswordKey? = null): JSONObject {
        val root = JSONObject().put("app", "notes").put("version", VERSION).put("media", media).put("labels", JSONArray(labels))
            .put("labelColors", JSONObject(colors as Map<*, *>))
        val arr = JSONArray()
        for (n in notes) arr.put(seal(n.toJson(), n.locked, pw))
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

    /** A note's JSON as it goes in a backup: sealed with the password if it's locked and there is one. */
    private fun seal(o: JSONObject, locked: Boolean, pw: PasswordKey?): JSONObject =
        if (locked && pw != null && !Seal.isSealed(o)) Seal.close(o, pw.key, Seal.PASSWORD, pw.salt, pw.iterations) else o

    /** A backup's history: every note's earlier versions (from [Store.versionsForBackup]), a locked note's sealed like the note. */
    fun history(versions: List<JSONObject>, notes: Collection<Note> = emptyList(), pw: PasswordKey? = null): JSONObject {
        val locked = notes.filter { it.locked }.map { it.id }.toHashSet()
        val out = JSONArray()
        for (v in versions) {
            val j = v.optJSONObject("json") ?: continue
            out.put(if (pw != null && v.optString("note") in locked) JSONObject(v.toString()).put("json", seal(j, true, pw)) else v)
        }
        return JSONObject().put("versions", out)
    }

    /** A note restored from a backup still sealed with its backup password (not typed yet). */
    fun waitingForPassword(n: Note): Boolean = n.sealed?.let { try { JSONObject(it).optString("k") == Seal.PASSWORD } catch (e: Exception) { false } } == true

    /** The files of notes still waiting for their password. */
    fun waitingNames(notes: Collection<Note>): Set<String> = notes.filter { waitingForPassword(it) }.flatMap { Seal.names(it.sealed) }.filter { safeName(it) }.toSet()

    /**
     * Which files a backup holds: [plain] as they are, [sealed] (a locked note's, with a password) sealed
     * with it, [waiting] (notes still sealed with a password) as they came.
     */
    class Files(val plain: Set<String>, val sealed: Set<String>, val waiting: Set<String>)

    fun plan(notes: Collection<Note>, versions: List<JSONObject>, password: Boolean): Files {
        val lockedIds = notes.filter { it.locked }.map { it.id }.toHashSet()
        val open = LinkedHashSet<String>()
        val locked = LinkedHashSet<String>()
        for (n in notes) {
            if (waitingForPassword(n)) continue
            val into = if (n.locked) locked else open
            for (a in n.attachments) if (safeName(a.file)) into.add(a.file)
            // A note sealed on another phone (its key isn't here): its files are still kept.
            for (f in Seal.names(n.sealed)) if (safeName(f)) into.add(f)
        }
        for (v in versions) {
            val j = v.optJSONObject("json") ?: continue
            val into = if (v.optString("note") in lockedIds) locked else open
            for (f in History.files(j)) if (safeName(f)) into.add(f)
        }
        val waiting = waitingNames(notes)
        if (!password) return Files(LinkedHashSet(open + locked), emptySet(), waiting)
        return Files(open, LinkedHashSet(locked - open), waiting)
    }

    fun readHistory(o: JSONObject): List<JSONObject> {
        val a = o.optJSONArray("versions") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.takeIf { v -> v.has("note") && v.optJSONObject("json") != null } }
    }

    /** The files earlier versions use. */
    fun historyFiles(versions: List<JSONObject>): Set<String> {
        val out = LinkedHashSet<String>()
        for (v in versions) v.optJSONObject("json")?.let { j -> for (f in History.files(j)) if (safeName(f)) out.add(f) }
        return out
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

/**
 * Which settings a backup carries (how Notes looks and feels: colours, font, columns, sort, compact,
 * lists, vibration, snooze and the like), as JSON with their kinds. Where backups go, how they're
 * going, the backup password's key and update checks belong to this phone and stay out.
 */
object SettingsCarry {
    private val STAY = setOf("backupFolder", "lastBackup", "backupTried", "backupProblem", "backupSince", "backupNagged",
        "backupKey", "backupSalt", "backupIter", "lastUpdateCheck", "boardFilter")

    fun carried(key: String): Boolean = key !in STAY && !key.startsWith("backup") && !key.startsWith("_")

    fun pack(all: Map<String, *>): JSONObject {
        val o = JSONObject()
        for ((k, v) in all.toSortedMap()) {
            if (!carried(k)) continue
            val kind = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is String -> "s"; else -> continue }
            o.put(k, JSONObject().put("t", kind).put("v", if (v is Float) v.toDouble() else v))
        }
        return o
    }

    fun unpack(o: JSONObject?): Map<String, Any> {
        val out = HashMap<String, Any>()
        if (o == null) return out
        for (k in o.keys()) {
            if (!carried(k)) continue
            val j = o.optJSONObject(k) ?: continue
            val v: Any = when (j.optString("t")) {
                "b" -> j.optBoolean("v")
                "i" -> j.optInt("v")
                "l" -> j.optLong("v")
                "f" -> j.optDouble("v").toFloat()
                "s" -> j.optString("v")
                else -> continue
            }
            out[k] = v
        }
        return out
    }
}
