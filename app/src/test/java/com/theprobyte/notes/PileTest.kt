package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Test

class PileTest {
    private val now = 1_800_000_000_000L
    private val month = 31L * 24 * 3600_000L

    private fun note(title: String, age: Long, f: Note.() -> Unit = {}) = Note().apply {
        this.title = title; blocks[0].text = "Words"; edited = now - age; f()
    }

    @Test fun onlyOldLooseNotesOldestFirst() {
        val notes = listOf(
            note("Old", month * 2),
            note("Older", month * 5),
            note("Fresh", 3600_000L),
            note("Labelled", month * 3) { labels.add("Home") },
            note("Pinned", month * 3) { pinned = true },
            note("Archived", month * 3) { archived = true },
            note("Reminder", month * 3) { remindAt = now + 1000 },
            note("Kept", month * 3),
        )
        val kept = setOf(notes.last().id)
        assertEquals(listOf("Older", "Old"), Pile.of(notes, kept, now).map { it.title })
    }
}
