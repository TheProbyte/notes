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

    /** Writes everything to [out]. Runs on a background thread. */
    fun write(ctx: Context, notes: List<Note>, labels: List<String>, out: OutputStream) {
        Store.drain()
        ZipOutputStream(out.buffered()).use { z ->
            val root = JSONObject().put("app", "notes").put("version", 1).put("labels", JSONArray(labels))
                .put("labelColors", JSONObject(Store.labelColors.filterKeys { k -> labels.any { it.equals(k, true) } } as Map<*, *>))
            val arr = JSONArray()
            for (n in notes) arr.put(n.toJson())
            root.put("notes", arr)
            z.putNextEntry(ZipEntry("notes.json"))
            z.write(root.toString().toByteArray())
            z.closeEntry()
            val dir = Store.media(ctx)
            val done = HashSet<String>()
            for (n in notes) for (a in n.attachments) {
                if (!done.add(a.file)) continue
                val f = File(dir, a.file)
                if (!f.exists()) continue
                z.putNextEntry(ZipEntry("media/" + a.file))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }

    class Restored(val added: Int, val updated: Int)

    /** The labels' colours from the backup [read] last, for [merge] to put in place. */
    @Volatile private var readColors: Map<String, Int> = emptyMap()

    /** Reads a backup; notes newer here are kept, missing ones added, files copied in. Background thread. */
    fun read(ctx: Context, uri: Uri): Pair<List<Note>, List<String>> {
        readColors = emptyMap()
        val notes = ArrayList<Note>()
        val labels = ArrayList<String>()
        val dir = Store.media(ctx)
        ctx.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    when {
                        e.name == "notes.json" -> {
                            val o = JSONObject(z.readBytes().toString(Charsets.UTF_8))
                            o.optJSONArray("labels")?.let { a -> for (i in 0 until a.length()) labels.add(a.getString(i)) }
                            readColors = Store.readColors(o.optJSONObject("labelColors"))
                            o.optJSONArray("notes")?.let { a -> for (i in 0 until a.length()) notes.add(Note.fromJson(a.getJSONObject(i))) }
                        }
                        e.name.startsWith("media/") -> {
                            val name = e.name.removePrefix("media/")
                            if (name.isEmpty() || name.contains('/') || name.startsWith(".")) continue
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
        if (notes.isEmpty() && labels.isEmpty()) throw IllegalStateException("not a backup")
        return notes to labels
    }

    /** Puts a restored backup in place (main thread): adds what's missing, keeps the newer of two copies. */
    fun merge(ctx: Context, notes: List<Note>, labels: List<String>): Restored {
        var added = 0
        var updated = 0
        for (l in labels) Store.addLabel(l)
        // A label's colour comes over only if it has none here.
        for ((l, c) in readColors) if (Store.labelColor(l) == 0) Store.setLabelColor(l, c)
        readColors = emptyMap()
        for (n in notes) {
            val have = Store.get(n.id)
            if (have == null) { Store.put(ctx, n, touch = false); added++; Reminders.schedule(ctx, n) }
            else if (n.edited > have.edited) { Store.put(ctx, n, touch = false); updated++; Reminders.schedule(ctx, n) }
        }
        return Restored(added, updated)
    }

    fun fileName(now: Long = System.currentTimeMillis()) = PREFIX + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now)) + ".zip"

    /**
     * The automatic backup, when Notes goes to the background: at most once a day, and only when
     * something changed since the last one. [done] hears whether it worked (or null if nothing was due).
     */
    fun auto(ctx: Context, force: Boolean = false, done: ((Boolean?) -> Unit)? = null) {
        val p = NotesApp.prefs(ctx)
        val folder = p.backupFolder?.let { Uri.parse(it) }
        if (folder == null || !Store.loaded) { done?.invoke(null); return }
        val newest = Store.all().maxOfOrNull { maxOf(it.edited, it.trashed) } ?: 0L
        val now = System.currentTimeMillis()
        if (!force && (newest <= p.lastBackup || now - p.lastBackup < 20 * 3600_000L)) { done?.invoke(null); return }
        val notes = Store.all().map { it.copy() }
        val labels = ArrayList(Store.labels)
        val app = ctx.applicationContext
        Thread {
            val ok = try {
                val cr = app.contentResolver
                val dirDoc = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
                val name = fileName(now)
                val existing = list(app, folder)
                val target = existing.firstOrNull { it.first == name }?.second
                    ?: DocumentsContract.createDocument(cr, dirDoc, "application/zip", name)
                    ?: throw IllegalStateException("no file")
                cr.openOutputStream(target, "wt")?.use { write(app, notes, labels, it) } ?: throw IllegalStateException("no stream")
                // Only the newest 7 days are kept.
                val old = existing.filter { it.first.startsWith(PREFIX) && it.first != name }.sortedByDescending { it.first }.drop(KEEP - 1)
                for (o in old) try { DocumentsContract.deleteDocument(cr, o.second) } catch (e: Exception) { }
                true
            } catch (e: Exception) { false }
            main.post {
                if (ok) p.lastBackup = now
                done?.invoke(ok)
            }
        }.start()
    }

    /** The files in the backup folder: name and address. */
    private fun list(ctx: Context, tree: Uri): List<Pair<String, Uri>> {
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = ArrayList<Pair<String, Uri>>()
        ctx.contentResolver.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) out.add(c.getString(1) to DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)))
        }
        return out
    }

    /** The folder's name, for Settings. */
    fun folderName(ctx: Context): String? {
        val s = NotesApp.prefs(ctx).backupFolder ?: return null
        return try {
            val tree = Uri.parse(s)
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            ctx.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) { null }
    }
}
