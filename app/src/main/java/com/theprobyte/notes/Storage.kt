package com.theprobyte.notes

import android.content.Context
import java.io.File

/**
 * Settings › Storage: how much room Notes takes on the phone (photos, GIFs, voice notes, the notes
 * themselves and their history) and which notes take the most. Counted on a background thread.
 */
object Storage {
    /** What takes room, in bytes, and the biggest notes (id and size). */
    class Room(val photos: Long, val gifs: Long, val voice: Long, val leftovers: Long, val db: Long, val history: Long, val versions: Int,
               val biggest: List<Pair<String, Long>>, val photoCount: Int, val gifCount: Int, val voiceCount: Int)

    /** Counts it all (background), then [done] on the main thread. */
    fun count(ctx: Context, done: (Room) -> Unit) {
        val notes = Store.all().map { it.copy() }
        val app = ctx.applicationContext
        Store.historyRoom { historyBytes, versions ->
            Thread {
                val dir = Store.media(app)
                val sizes = HashMap<String, Long>()
                for (f in dir.listFiles() ?: emptyArray()) if (f.isFile) sizes[f.name] = f.length()
                val r = measure(notes, sizes, dbBytes(app), historyBytes, versions)
                android.os.Handler(android.os.Looper.getMainLooper()).post { done(r) }
            }.start()
        }
    }

    private fun dbBytes(ctx: Context): Long {
        val db = ctx.getDatabasePath("notes.db")
        return listOf(db, File(db.path + "-wal"), File(db.path + "-shm"), File(db.path + "-journal")).sumOf { if (it.exists()) it.length() else 0L }
    }

    /** The sums, from each file's size in Notes' media ([sizes]). Plain Kotlin, so it's tested off the phone. */
    fun measure(notes: Collection<Note>, sizes: Map<String, Long>, db: Long, history: Long, versions: Int): Room {
        val counted = HashSet<String>()
        var photos = 0L; var gifs = 0L; var voice = 0L
        var pc = 0; var gc = 0; var vc = 0
        val per = ArrayList<Pair<String, Long>>()
        for (n in notes) {
            var mine = n.toJson().toString().length.toLong()
            for (a in n.attachments) {
                val s = sizes[a.file] ?: continue
                mine += s
                if (!counted.add(a.file)) continue
                when {
                    a.kind == Attachment.AUDIO -> { voice += s; vc++ }
                    a.file.endsWith(".gif") || a.file.endsWith(".webp") -> { gifs += s; gc++ }
                    else -> { photos += s; pc++ }
                }
            }
            per.add(n.id to mine)
        }
        // Files only earlier versions use, and ones waiting to be swept.
        val leftovers = sizes.filterKeys { it !in counted }.values.sum()
        return Room(photos, gifs, voice, leftovers, db, history, versions, per.sortedByDescending { it.second }.take(10), pc, gc, vc)
    }

    /** A size in plain words: "820 KB", "4.2 MB", "1.3 GB". */
    fun words(bytes: Long): String {
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        fun one(v: Double) = if (v < 10) String.format(java.util.Locale.US, "%.1f", v).removeSuffix(".0") else Math.round(v).toString()
        return when {
            bytes < 1024 -> "$bytes bytes"
            kb < 1000 -> one(kb) + " KB"
            mb < 1000 -> one(mb) + " MB"
            else -> one(gb) + " GB"
        }
    }
}
