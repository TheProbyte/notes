package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** Bringing things in: Markdown files, putting a share into a note, templates and the day's note. */
class CaptureTest {
    @Test fun putInAddsAtTheEnd() {
        val into = Note(title = "Reading", body = "Books to find")
        val from = Note(title = "", body = "https://example.com/a-good-book")
        from.attachments.add(Attachment(kind = Attachment.IMAGE, file = "p.jpg", w = 400, h = 300))
        from.tidyPics()
        PutIn.into(into, from)
        assertEquals("Books to find\nhttps://example.com/a-good-book", into.blocks[0].text)
        assertEquals(1, into.images.size)
        val canvas = into.blocks.last()
        assertEquals(Block.CANVAS, canvas.kind)
        assertEquals(listOf(from.images[0].id), canvas.pics.map { it.id })
        // A list comes over as a list.
        val list = Note(isList = true).apply { blocks[0].items = mutableListOf(Item(text = "Milk")) }
        PutIn.into(into, list)
        assertTrue(into.blocks.any { b -> b.kind == Block.LIST && b.items.any { it.text == "Milk" } })
    }

    @Test fun templateCopiesStartFresh() {
        val t = Note(title = "Packing", isList = true, labels = mutableListOf("Template", "Travel"), pinned = true, remindAt = 1_800_000_000_000L, repeat = Repeat.WEEKLY)
        t.blocks[0].items = mutableListOf(Item(text = "Socks", checked = true), Item(text = "Passport"))
        val c = Templates.copy(t, 5L)
        assertFalse(c.id == t.id)
        assertEquals("Packing", c.title)
        assertEquals(listOf("Travel"), c.labels)
        assertEquals(0L, c.remindAt)
        assertFalse(c.pinned)
        assertTrue(c.allItems.none { it.checked })
        assertTrue(t.allItems[0].checked)
        assertFalse(c.blocks[0].id == t.blocks[0].id)
        assertEquals(listOf(t), Templates.all(listOf(t, Note(title = "x"))))
    }

    @Test fun todaysNoteIsFoundAllDay() {
        val noon = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 3, 12, 0, 0) }.timeInMillis
        assertEquals("Thursday 3 December", Today.title(noon))
        val n = Note(title = Today.title(noon)).apply { created = noon - 3 * 3600_000L }
        assertEquals(n, Today.find(listOf(n), noon + 8 * 3600_000L))
        // Yesterday's, with the same name a year on, isn't today's.
        assertNull(Today.find(listOf(n), noon + 365L * 86_400_000L))
    }
}
