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
