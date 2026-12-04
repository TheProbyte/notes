package com.theprobyte.notes

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** The day's own note: one a day, called by its date ("Thursday 4 December"), made the first time you open it. */
object Today {
    fun title(now: Long = System.currentTimeMillis()): String = SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(java.util.Date(now))

    /** Today's note, if it's been made (and isn't in the trash). */
    fun find(all: Collection<Note>, now: Long = System.currentTimeMillis()): Note? {
        val t = title(now)
        val start = Calendar.getInstance().apply {
            timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return all.filter { !it.inTrash && it.title == t && it.created >= start }.maxByOrNull { it.created }
    }
}

/**
 * Notes labelled "Template" are offered under + as "New from…": a fresh copy each time, with its lists
 * unticked, no reminder and no Template label.
 */
object Templates {
    const val LABEL = "Template"

    /** Every template, by name (a locked note isn't one: its words aren't handed out). */
    fun all(notes: Collection<Note>): List<Note> = notes
        .filter { n -> !n.inTrash && !n.locked && n.labels.any { it.equals(LABEL, true) } }
        .sortedWith(compareBy<Note> { Search.fold(Sort.name(it)) }.thenByDescending { it.edited })

    /** A fresh note made from [t]. */
    fun copy(t: Note, now: Long = System.currentTimeMillis()): Note {
        val n = t.copy(newId = true)
        n.labels.removeAll { it.equals(LABEL, true) }
        n.clearReminder()
        // Its own blocks and items, so nothing points back at the template's.
        n.blocks = n.blocks.map { Block.fromJson(it.toJson().put("id", newId())) }.toMutableList()
        for (b in n.blocks) if (b.kind == Block.LIST) for (i in b.items) { i.checked = false; i.id = newId() }
        n.pinned = false
        n.archived = false
        n.trashed = 0L
        n.order = 0L
        n.created = now
        n.edited = now
        return n
    }
}
