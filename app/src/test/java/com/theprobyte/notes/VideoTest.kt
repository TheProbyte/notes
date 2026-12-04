package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTest {
    private val id = "dQw4w9WgXcQ"

    private fun one(t: String) = YouTube.find(t).single()

    @Test fun everyKindOfLink() {
        val links = listOf(
            "https://www.youtube.com/watch?v=$id",
            "https://youtube.com/watch?v=$id",
            "http://m.youtube.com/watch?v=$id",
            "https://music.youtube.com/watch?v=$id&list=RDAMVM",
            "https://www.youtube.com/watch?feature=share&v=$id",
            "youtube.com/watch?v=$id",
            "https://youtu.be/$id",
            "youtu.be/$id?si=abc123",
            "https://www.youtube.com/shorts/$id",
            "https://www.youtube.com/embed/$id",
            "https://www.youtube.com/live/$id?feature=shared",
            "https://www.youtube-nocookie.com/embed/$id",
            "HTTPS://WWW.YOUTUBE.COM/watch?v=$id",
        )
        for (l in links) assertEquals(l, id, one("see $l later").id)
    }

    @Test fun whereTheLinkSits() {
        val t = "Watch https://youtu.be/$id."
        val c = one(t)
        // The full stop stays with the sentence.
        assertEquals("https://youtu.be/$id", t.substring(c.range.first, c.range.last + 1))
        val u = "(https://www.youtube.com/watch?v=$id&t=5)"
        val k = one(u)
        assertEquals("https://www.youtube.com/watch?v=$id&t=5", u.substring(k.range.first, k.range.last + 1))
    }

    @Test fun startTimes() {
        assertEquals(0, one("https://youtu.be/$id").startSec)
        assertEquals(90, one("https://youtu.be/$id?t=90").startSec)
        assertEquals(90, one("https://youtu.be/$id?t=90s").startSec)
        assertEquals(90, one("https://www.youtube.com/watch?v=$id&t=1m30s").startSec)
        assertEquals(3723, one("https://www.youtube.com/watch?v=$id&t=1h2m3s").startSec)
        assertEquals(42, one("https://www.youtube.com/embed/$id?start=42").startSec)
        assertEquals(15, one("https://www.youtube.com/watch?t=15&v=$id").startSec)
        assertEquals(30, one("https://www.youtube.com/watch?v=$id#t=30").startSec)
        // Not a time: from the start.
        assertEquals(0, one("https://youtu.be/$id?t=soon").startSec)
    }

    @Test fun idsMustBeEleven() {
        assertTrue(YouTube.find("https://youtu.be/dQw4w9WgXc").isEmpty())
        assertTrue(YouTube.find("https://youtu.be/dQw4w9WgXcQQ").isEmpty())
        assertTrue(YouTube.find("https://www.youtube.com/watch?v=short").isEmpty())
        assertTrue(YouTube.find("https://www.youtube.com/watch?v=dQw4w9WgXcQ_x").isEmpty())
    }

    @Test fun otherLinksAreNotVideos() {
        assertTrue(YouTube.find("https://vimeo.com/$id").isEmpty())
        assertTrue(YouTube.find("https://notyoutube.com/watch?v=$id").isEmpty())
        assertTrue(YouTube.find("https://www.youtube.com/channel/UCabcdefghijk").isEmpty())
        assertTrue(YouTube.find("https://www.youtube.com/@someone").isEmpty())
        assertTrue(YouTube.find("https://example.com/?v=$id").isEmpty())
        assertTrue(YouTube.find("I watched youtube today").isEmpty())
    }

    @Test fun twoLinksAndRepeats() {
        val other = "9bZkp7q19f0"
        val t = "First https://youtu.be/$id and then\nhttps://www.youtube.com/watch?v=$other&t=2m, and $id again: youtu.be/$id?t=10"
        val found = YouTube.find(t)
        assertEquals(listOf(id, other), found.map { it.id })
        assertEquals(0, found[0].startSec)
        assertEquals(120, found[1].startSec)
        assertTrue(found[0].range.last < found[1].range.first)
    }

    @Test fun thePlayerGetsOnlyTheId() {
        val c = one("https://www.youtube.com/watch?v=$id&t=90&list=PLsecret&si=tracking")
        assertEquals("https://www.youtube-nocookie.com/embed/$id?autoplay=1&playsinline=1&rel=0&enablejsapi=1&start=90", YouTube.embed(c))
        assertEquals("https://www.youtube.com/watch?v=$id&t=90s", YouTube.watch(c))
        assertEquals("1:30", YouTube.clock(90))
        assertEquals("1:02:03", YouTube.clock(3723))
    }

    /** What a piece of words is, as text; a link, as "[id]". */
    private fun cut(t: String, take: (YouTube.Clip) -> Boolean = { true }): List<String> = YouTube.pieces(t, take).map {
        when (it) {
            is YouTube.Piece.Words -> t.substring(it.start, it.end)
            is YouTube.Piece.Link -> "[" + it.clip.id + "]"
        }
    }

    @Test fun aLinkBecomesAVideoWhereItIs() {
        // On a line of its own: the words above and below stay, without the line breaks around it.
        assertEquals(listOf("Watch this", "[$id]", "Then this"), cut("Watch this\nhttps://youtu.be/$id\nThen this"))
        // Mid-sentence: the sentence is cut there, the spaces go.
        assertEquals(listOf("Look", "[$id]", "later."), cut("Look https://youtu.be/$id later."))
        // Only a link: only a video.
        assertEquals(listOf("[$id]"), cut("https://youtu.be/$id"))
        // The same video twice: two videos.
        assertEquals(listOf("[$id]", "and", "[$id]"), cut("youtu.be/$id and youtu.be/$id"))
        // No link, or none taken: nothing to cut.
        assertTrue(cut("Plain words").isEmpty())
        assertTrue(cut("https://youtu.be/$id") { false }.isEmpty())
    }
}
