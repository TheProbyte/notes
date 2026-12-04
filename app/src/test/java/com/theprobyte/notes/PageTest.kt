package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page over a note's words: photos, drawings, videos and voice notes where they were put. */
class PageTest {
    private fun note(): Note {
        val n = Note()
        n.blocks = mutableListOf(Block.text("Shopping\nmilk"))
        n.attachments.add(Attachment("p1", Attachment.IMAGE, "p1.jpg", 400, 300))
        n.attachments.add(Attachment("v1", Attachment.AUDIO, "v1.m4a", ms = 3000))
        n.page.pics.add(Pic("p1", 0.55f, 0.1f, 0.4f, 15f))
        n.page.captions.add(Caption(x = 0.6f, y = 0.5f, text = "the good one"))
        n.page.floats.add(Block.video("https://youtu.be/dQw4w9WgXcQ").also { it.x = 0.1f; it.w = 0.5f; it.y = 1.2f })
        n.page.floats.add(Block.voice("v1").also { it.y = 2f; it.w = 0.6f })
        return n
    }

    @Test fun thePageIsKept() {
        val back = Note.fromJson(note().toJson())
        assertEquals(1, back.page.pics.size)
        val p = back.page.pics[0]
        assertEquals(0.55f, p.x, 1e-4f)
        assertEquals(0.1f, p.y, 1e-4f)
        assertEquals(0.4f, p.w, 1e-4f)
        assertEquals(15f, p.r, 0.05f)
        assertEquals("the good one", back.page.captions.single().text)
        val v = back.page.floats.first { it.kind == Block.VIDEO }
        assertEquals(0.1f, v.x, 1e-4f)
        assertEquals(0.5f, v.w, 1e-4f)
        assertEquals(1.2f, v.y, 1e-4f)
        assertEquals(2f, back.page.floats.first { it.kind == Block.VOICE }.y, 1e-4f)
        // Placed on the page: not put among the blocks as well.
        assertTrue(back.blocks.none { it.kind == Block.CANVAS || it.kind == Block.VOICE })
    }

    @Test fun anEmptyPageIsNotWritten() {
        val n = Note()
        assertFalse(n.toJson().has("page"))
        assertTrue(n.page.isBlank)
        assertTrue(n.isEmpty)
    }

    @Test fun aPhotoOnlyOnThePageIsSomething() {
        val n = Note()
        n.page.pics.add(Pic("x", 0f, 0f, 1f))
        assertFalse(n.page.isBlank)
    }

    @Test fun thingsUnderAChangeMoveWithTheWords() {
        val n = note()
        n.page.shiftBelow(0.5f, 0.25f)
        assertEquals(0.1f, n.page.pics[0].y, 1e-4f)
        assertEquals(0.75f, n.page.captions[0].y, 1e-4f)
        assertEquals(1.45f, n.page.floats[0].y, 1e-4f)
        assertEquals(2.25f, n.page.floats[1].y, 1e-4f)
    }

    @Test fun undoPutsThePageBackInTheSameBlock() {
        val n = note()
        val page = n.page
        val was = Block.fromJson(n.page.toJson())
        n.page.pics.clear()
        n.page.floats.clear()
        page.assign(was)
        assertTrue(n.page === page)
        assertEquals(1, n.page.pics.size)
        assertEquals(2, n.page.floats.size)
    }

    @Test fun aGonePhotoOrVoiceNoteLeavesThePage() {
        val n = note()
        n.attachments.removeAll { it.id == "p1" || it.id == "v1" }
        n.tidyPics()
        n.tidyVoices()
        assertTrue(n.page.pics.isEmpty())
        assertTrue(n.page.floats.none { it.kind == Block.VOICE })
    }

    @Test fun aLoosePhotoGoesOnACanvas() {
        val n = Note()
        n.attachments.add(Attachment("p2", Attachment.IMAGE, "p2.jpg", 100, 100))
        n.tidyPics()
        assertEquals(1, n.canvases.sumOf { it.pics.size })
    }

    @Test fun thePageAsBlocksStartsAtTheTop() {
        val bs = note().pageBlocks()
        val c = bs.first()
        assertEquals(Block.CANVAS, c.kind)
        assertEquals(0f, c.pics[0].y, 1e-4f)
        assertEquals(0.4f, c.captions[0].y, 1e-4f)
        assertEquals(listOf(Block.VIDEO, Block.VOICE), bs.drop(1).map { it.kind })
    }

    @Test fun mergingBringsThePageAlong() {
        val into = Note().also { it.blocks = mutableListOf(Block.text("Trip")) }
        Merge.into(into, note(), 1L)
        assertTrue(into.blocks.any { it.kind == Block.CANVAS && it.pics.any { p -> p.id == "p1" } })
        assertTrue(into.blocks.any { it.kind == Block.VIDEO })
        assertTrue(into.blocks.any { it.kind == Block.VOICE && it.text == "v1" })
    }

    @Test fun searchFindsWordsOnThePage() {
        val fields = Search.fields(note())
        assertTrue(fields.any { it.text == "the good one" })
        assertTrue(fields.any { it.text.contains("youtu.be") })
    }
}
