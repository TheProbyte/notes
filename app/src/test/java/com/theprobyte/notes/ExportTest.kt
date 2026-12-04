package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A note saved as Markdown. */
class ExportTest {
    @Test fun aNoteBecomesMarkdown() {
        val n = Note(title = "Weekend")
        val photo = Attachment(kind = Attachment.IMAGE, file = "p.jpg", w = 100, h = 80)
        n.attachments.add(photo)
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "v.m4a", ms = 3000, transcript = "bring the map"))
        n.blocks = arrayListOf(
            Block.styled(Block.H1, "Plan"),
            Block.text("Train at 8, then the walk", listOf(Span(0, 5, Span.BOLD), Span(16, 25, Span.ITALIC))),
            Block.styled(Block.QUOTE, "Pack light"),
            Block.rule(),
            Block.list(listOf(Item(text = "Boots"), Item(text = "Charger", checked = true), Item(text = "Socks", indent = 1))),
            Block.canvas().apply { pics.add(Pic(photo.id, 0f, 0f, 1f)) },
        )
        val md = Export.markdown(n)
        assertTrue(md, md.startsWith("# Weekend\n\n## Plan\n\n"))
        assertTrue(md, md.contains("**Train** at 8, then *the walk*"))
        assertTrue(md, md.contains("> Pack light"))
        assertTrue(md, md.contains("\n---\n"))
        assertTrue(md, md.contains("- [ ] Boots\n- [x] Charger\n  - [ ] Socks"))
        assertTrue(md, md.contains("![photo](p.jpg)"))
        assertTrue(md, md.contains("*Voice note:* bring the map"))
    }

    @Test fun marksStayOffTheSpacesAndStarsAreKeptAsWords() {
        val b = Block.text("a bold word *", listOf(Span(1, 7, Span.BOLD)))
        assertEquals("a **bold** word \\*", Export.inline(b))
    }

    @Test fun fileNamesAreTidy() {
        assertEquals("Trip to Rome 2", Export.fileName(Note(title = "Trip: to/Rome *2*").also { it.title = "Trip to/Rome 2" }))
        assertEquals("Note", Export.fileName(Note()))
        assertEquals("Milk", Export.fileName(Note(body = "\nMilk\neggs")))
    }

    @Test fun inAFolderPhotosAndVoiceNotesAreLinkedFromTheMediaFolder() {
        val n = Note(title = "Song")
        val photo = Attachment(kind = Attachment.IMAGE, file = "p.jpg", w = 100, h = 80)
        n.attachments.add(photo)
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "v.m4a", ms = 74_000, transcript = "slow verse"))
        n.tidyPics()
        val md = Export.markdown(n, "media")
        assertTrue(md, md.contains("![photo](media/p.jpg)"))
        assertTrue(md, md.contains("[Voice note, 1:14](media/v.m4a)\n\n*Voice note:* slow verse"))
    }

    @Test fun twoNotesWithOneNameGetTwoFiles() {
        val used = HashSet<String>()
        assertEquals("Plan", Export.uniqueName("Plan", used))
        assertEquals("Plan 2", Export.uniqueName("Plan", used))
        assertEquals("plan 3", Export.uniqueName("plan", used))
    }

    @Test fun sendingPhotosAndVoiceNotesTogetherSaysAnyType() {
        assertEquals("image/*", Send.mimeOf(listOf("image/jpeg", "image/gif")))
        assertEquals("*/*", Send.mimeOf(listOf("image/jpeg", "audio/mp4")))
    }
}
