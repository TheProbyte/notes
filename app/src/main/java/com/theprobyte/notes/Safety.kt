package com.theprobyte.notes

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A copy of every note exactly as it was kept, made the first time a new version of Notes opens and
 * before it reads or changes anything, so an update can never cost a note. The last [KEEP] are kept in
 * Notes' own storage (never in backups or anywhere else); locked notes are in them sealed, as in notes.db.
 * Settings › Backups › Notes from before an update brings back any note missing since.
 */
object Safety {
    const val KEEP = 3
    private const val PREFIX = "before-"

    fun dir(files: File) = File(files, "safety")

    /** The copy's JSON: the notes' rows as stored (not read by this version), labels, and which files they use. */
    fun snapshot(rows: List<String>, labels: String?, colors: String?, from: Long, to: Long, at: Long): String {
        val files = sortedSetOf<String>()
        val a = JSONArray()
        for (r in rows) {
            a.put(r)
            try {
                val o = JSONObject(r)
                files.addAll(History.files(o))
                files.addAll(Seal.names(o.optJSONObject("sealed")?.toString()))
            } catch (e: Exception) { }
        }
        val o = JSONObject().put("from", from).put("to", to).put("at", at).put("notes", a).put("files", JSONArray(files.toList()))
        if (labels != null) o.put("labels", labels)
        if (colors != null) o.put("labelColors", colors)
        return o.toString()
    }

    /** Writes [text] as the copy made for version [to] (whole, or not at all), keeping only the newest [KEEP]. */
    fun write(files: File, to: Long, text: String): Boolean {
        val d = dir(files)
        d.mkdirs()
        val f = File(d, "$PREFIX$to.json")
        val tmp = File(d, "$PREFIX$to.json.tmp")
        return try {
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { tmp.delete(); return false }
            prune(d)
            true
        } catch (e: Exception) { tmp.delete(); false }
    }

    private fun prune(d: File) {
        val all = copies(d)
        for (f in all.drop(KEEP)) f.delete()
    }

    /** The copies, newest first (by the version each was made for: builds only count up). */
    fun copies(d: File): List<File> = (d.listFiles() ?: emptyArray())
        .filter { it.isFile && it.name.startsWith(PREFIX) && it.name.endsWith(".json") }
        .sortedByDescending { it.name.removePrefix(PREFIX).removeSuffix(".json").toLongOrNull() ?: 0L }

    /** The notes' rows (as stored) in a copy, and the files they use. */
    class Copy(val at: Long, val rows: List<JSONObject>, val files: Set<String>)

    fun read(f: File): Copy? = try {
        val o = JSONObject(f.readText())
        val a = o.getJSONArray("notes")
        val rows = (0 until a.length()).mapNotNull { try { JSONObject(a.getString(it)) } catch (e: Exception) { null } }
        val fa = o.optJSONArray("files")
        Copy(o.optLong("at"), rows, (0 until (fa?.length() ?: 0)).map { fa!!.getString(it) }.toSet())
    } catch (e: Exception) { null }

    /** Every file any copy still uses (so tidying photos never takes one a copy would bring back). */
    fun files(files: File): Set<String> = copies(dir(files)).flatMap { read(it)?.files ?: emptySet() }.toSet()
}
