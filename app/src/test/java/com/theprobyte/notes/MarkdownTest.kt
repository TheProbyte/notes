package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Markdown and text brought in as notes: the inverse of saving a note as Markdown. */
class MarkdownTest {
    private fun read(md: String, name: String = "File name", resolve: (String) -> Attachment? = { null }) =
        MarkdownImport.build(MarkdownImport.parse(md, name), resolve)

    @Test fun headingsListsQuotesAndDividers() {
        val n = read("# Trip\n\n## Plan\n\nTrain at 8\nthen the walk\n\n- [ ] Boots\n- [x] Charger\n  - [ ] Socks\n\n> Pack light\n> and early\n\n---\n\n### Later\n\n- Milk\n* Eggs\n1. Bread")
        assertEquals("Trip", n.title)
        val kinds = n.blocks.map { b -> if (b.kind == Block.TEXT) "t${b.style}" else b.kind.toString() }
        assertEquals(listOf("t${Block.H1}", "t${Block.PLAIN}", "${Block.LIST}", "t${Block.QUOTE}", "${Block.RULE}", "t${Block.H2}", "${Block.LIST}"), kinds)
        assertEquals("Plan", n.blocks[0].text)
        assertEquals("Train at 8\nthen the walk", n.blocks[1].text)
        val items = n.blocks[2].items
        assertEquals(listOf("Boots", "Charger", "Socks"), items.map { it.text })
        assertEquals(listOf(false, true, false), items.map { it.checked })
        assertEquals(1, items[2].indent)
        assertEquals("Pack light\nand early", n.blocks[3].text)
        assertEquals(listOf("Milk", "Eggs", "Bread"), n.blocks[6].items.map { it.text })
    }

    @Test fun boldAndItalicBecomeSpans() {
        val (t, spans) = MarkdownImport.inline("**Train** at 8, then *the walk* and ***both*** __too__ snake_case_name \\*star\\*")
        assertEquals("Train at 8, then the walk and both too snake_case_name *star*", t)
        fun has(word: String, kind: Int) = spans.any { it.kind == kind && t.substring(it.start, it.end) == word }
        assertTrue(has("Train", Span.BOLD))
        assertTrue(has("the walk", Span.ITALIC))
        assertTrue(has("both", Span.BOLD) && has("both", Span.ITALIC))
        assertTrue(has("too", Span.BOLD))
        assertEquals(5, spans.size)
    }

    @Test fun withoutATitleLineTheFileNameIsTheTitle() {
        val n = read("Just words\n\n# A heading\n\n# Another", "Shopping")
        assertEquals("Shopping", n.title)
        assertEquals(Block.H1, n.blocks[1].style)
        assertEquals("A heading", n.blocks[1].text)
    }

    @Test fun photosAndVoiceNotesComeFromBesideIt() {
        val pic = Attachment(kind = Attachment.IMAGE, file = "x.jpg", w = 40, h = 30)
        val voice = Attachment(kind = Attachment.AUDIO, file = "y.m4a", ms = 3000)
        val n = read("# Song\n\n![photo](media/a.jpg)\n\n![photo](missing.jpg)\n\nwords\n\n[Voice note, 0:03](media/b.m4a)\n\n*Voice note:* slow verse") { p ->
            when (p) { "media/a.jpg" -> pic; "media/b.m4a" -> voice; else -> null }
        }
        assertEquals(listOf(pic, voice), n.attachments)
        assertEquals("slow verse", voice.transcript)
        val canvas = n.blocks.first { it.kind == Block.CANVAS }
        assertEquals(pic.id, canvas.pics[0].id)
        // One that isn't there stays as words, so nothing is lost.
        assertTrue(n.text.contains("![photo](missing.jpg)"))
    }

    @Test fun frontMatterAndCodeFences() {
        val n = read("---\ntags: [a, b]\ncreated: 2024-01-01\n---\n# Note\n\n```\n- not a list\n# not a heading\n```")
        assertEquals("Note", n.title)
        assertEquals(1, n.blocks.size)
        assertEquals("- not a list\n# not a heading", n.blocks[0].text)
    }

    @Test fun aTextFileIsWordsAsTheyAre() {
        val n = MarkdownImport.build(MarkdownImport.plainText("# not a heading\r\n- not a list\r\n", "todo"), { null })
        assertEquals("todo", n.title)
        assertEquals("# not a heading\n- not a list", n.text)
        assertEquals("todo", MarkdownImport.titleOf("todo.txt"))
        assertEquals("my.notes", MarkdownImport.titleOf("my.notes.md"))
    }

    @Test fun aNoteSavedAsMarkdownComesBackTheSame() {
        val n = Note(title = "Weekend")
        val photo = Attachment(kind = Attachment.IMAGE, file = "p.jpg", w = 100, h = 80)
        val voice = Attachment(kind = Attachment.AUDIO, file = "v.m4a", ms = 3000, transcript = "bring the map")
        n.attachments.add(photo)
        n.attachments.add(voice)
        n.blocks = arrayListOf(
            Block.styled(Block.H1, "Plan"),
            Block.text("Train at 8, then the walk\nback by 6 * 2 o'clock", listOf(Span(0, 5, Span.BOLD), Span(17, 25, Span.ITALIC))),
            Block.styled(Block.QUOTE, "Pack light"),
            Block.rule(),
            Block.list(listOf(Item(text = "Boots"), Item(text = "Charger", checked = true), Item(text = "Socks_2", indent = 1))),
            Block.styled(Block.H2, "After"),
            Block.canvas().apply { pics.add(Pic(photo.id, 0f, 0f, 1f)) },
        )
        val md = Export.markdown(n, "media")
        val files = mapOf("media/p.jpg" to photo, "media/v.m4a" to voice)
        val back = MarkdownImport.build(MarkdownImport.parse(md, "ignored")) { p ->
            files[p]?.let { Attachment(kind = it.kind, file = it.file, w = it.w, h = it.h, ms = it.ms) }
        }
        assertEquals(n.title, back.title)
        assertEquals(n.plainBody(), back.plainBody())
        val words = back.blocks[1]
        assertEquals(n.blocks[1].text, words.text)
        assertEquals(n.blocks[1].spans.map { listOf(it.start, it.end, it.kind) }, words.spans.map { listOf(it.start, it.end, it.kind) })
        assertEquals(n.blocks.map { it.kind to it.style }, back.blocks.map { it.kind to it.style })
        assertEquals(listOf("p.jpg", "v.m4a"), back.attachments.map { it.file })
        assertEquals("bring the map", back.voices[0].transcript)
        assertEquals(1, back.blocks[4].items[2].indent)
        assertFalse(back.isEmpty)
    }
}
