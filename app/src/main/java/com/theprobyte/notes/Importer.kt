package com.theprobyte.notes

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream

/**
 * Bringing your Google Keep notes in, from a Google Takeout download (the .zip, as it comes): every
 * note with its text or checklist, colour, labels, pin, archive and trash, its times, and its photos
 * and voice recordings. Nothing is sent anywhere; the zip is read on the phone.
 */
object KeepImport {
    class Result(val notes: List<Note>, val skipped: Int)

    /** One of Takeout's Keep notes (its .json), as a note here; [files] maps its attachment paths to what was stored. */
    fun parse(o: JSONObject, files: Map<String, Attachment> = emptyMap()): Note? {
        if (!o.has("textContent") && !o.has("listContent") && !o.has("title")) return null
        val created = (o.optLong("createdTimestampUsec") / 1000).takeIf { it > 0 } ?: System.currentTimeMillis()
        val edited = (o.optLong("userEditedTimestampUsec") / 1000).takeIf { it > 0 } ?: created
        val n = Note(created = created, edited = edited)
        n.title = o.optString("title")
        val list = o.optJSONArray("listContent")
        if (list != null) {
            val b = Block.list(emptyList())
            for (i in 0 until list.length()) {
                val j = list.getJSONObject(i)
                b.items.add(Item(text = j.optString("text"), checked = j.optBoolean("isChecked")))
            }
            n.blocks = arrayListOf(b)
        } else {
            n.blocks = arrayListOf(Block.text(o.optString("textContent")))
        }
        n.color = NoteColor.fromKeep(o.optString("color"))
        n.pinned = o.optBoolean("isPinned")
        n.archived = o.optBoolean("isArchived")
        if (o.optBoolean("isTrashed")) n.trashed = System.currentTimeMillis()
        o.optJSONArray("labels")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).optString("name").takeIf { it.isNotBlank() }?.let { n.labels.add(it) } }
        o.optJSONArray("attachments")?.let { a ->
            for (i in 0 until a.length()) {
                val path = a.getJSONObject(i).optString("filePath")
                files[path]?.let { n.attachments.add(it) }
            }
        }
        n.tidyPics()
        // Links Keep found in the note are already in its text; nothing else to bring.
        return if (n.isEmpty) null else n
    }

    /** Reads the Takeout zip at [uri] (on a background thread). Notes already brought in before are skipped. */
    fun read(ctx: Context, uri: Uri): Result {
        // First pass: the notes' json and which files they need; second: the files themselves.
        val jsons = ArrayList<JSONObject>()
        val wanted = HashSet<String>()
        ctx.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val name = e.name
                    if (!e.isDirectory && name.contains("Keep/") && name.endsWith(".json")) {
                        try {
                            val o = JSONObject(z.readBytes().toString(Charsets.UTF_8))
                            jsons.add(o)
                            o.optJSONArray("attachments")?.let { a -> for (i in 0 until a.length()) wanted.add(a.getJSONObject(i).optString("filePath")) }
                        } catch (x: Exception) { }
                    }
                }
            }
        } ?: throw IllegalStateException("unreadable")
        val files = HashMap<String, Attachment>()
        if (wanted.isNotEmpty()) ctx.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val short = e.name.substringAfterLast('/')
                    if (e.isDirectory || short !in wanted) continue
                    try {
                        val bytes = z.readBytes()
                        val lower = short.lowercase()
                        files[short] = if (lower.endsWith(".3gp") || lower.endsWith(".m4a") || lower.endsWith(".amr") || lower.endsWith(".mp3") || lower.endsWith(".aac")) {
                            val ext = lower.substringAfterLast('.')
                            val keep = newId() + "." + ext
                            File(Store.media(ctx), keep).writeBytes(bytes)
                            Attachment(kind = Attachment.AUDIO, file = keep, ms = audioMs(Media.file(ctx, keep)), wave = FloatArray(0))
                        } else Media.readImage(ctx, ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
                    } catch (x: Exception) { }
                }
            }
        }
        // Skips notes brought in before (same title, text and creation time).
        val seen = Store.all().map { fingerprint(it) }.toHashSet()
        val out = ArrayList<Note>()
        var skipped = 0
        for (o in jsons) {
            val n = parse(o, files) ?: continue
            if (fingerprint(n) in seen) { skipped++; continue }
            out.add(n)
        }
        return Result(out, skipped)
    }

    private fun fingerprint(n: Note) = "${n.created / 1000}|${n.title}|${n.text.take(200)}|${n.allItems.joinToString { it.text }.take(200)}"

    private fun audioMs(f: File): Long = try {
        val r = android.media.MediaMetadataRetriever()
        r.setDataSource(f.absolutePath)
        val ms = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        r.release()
        ms
    } catch (e: Exception) { 0L }
}
