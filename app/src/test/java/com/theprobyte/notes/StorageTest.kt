package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Test

/** Settings › Storage: what takes room, said plainly. */
class StorageTest {
    @Test fun roomIsCountedOncePerFileAndTheBiggestComeFirst() {
        val a = Note(title = "Trip").apply {
            attachments.add(Attachment(kind = Attachment.IMAGE, file = "p.jpg"))
            attachments.add(Attachment(kind = Attachment.IMAGE, file = "w.gif"))
        }
        val b = Note(title = "Song").apply { attachments.add(Attachment(kind = Attachment.AUDIO, file = "v.m4a")) }
        val c = Note(title = "Copy of trip").apply { attachments.add(Attachment(kind = Attachment.IMAGE, file = "p.jpg")) }
        val sizes = mapOf("p.jpg" to 1000L, "w.gif" to 5000L, "v.m4a" to 300L, "old.jpg" to 70L)
        val r = Storage.measure(listOf(a, b, c), sizes, 4096L, 900L, 3)
        assertEquals(1000L, r.photos)
        assertEquals(1, r.photoCount)
        assertEquals(5000L, r.gifs)
        assertEquals(300L, r.voice)
        assertEquals(70L, r.leftovers)
        assertEquals(listOf(a.id, c.id, b.id), r.biggest.map { it.first })
    }

    @Test fun sizesInPlainWords() {
        assertEquals("12 bytes", Storage.words(12))
        assertEquals("1.5 KB", Storage.words(1536))
        assertEquals("820 KB", Storage.words(820L * 1024))
        assertEquals("4.2 MB", Storage.words((4.2 * 1024 * 1024).toLong()))
        assertEquals("2 GB", Storage.words(2L * 1024 * 1024 * 1024))
    }
}
