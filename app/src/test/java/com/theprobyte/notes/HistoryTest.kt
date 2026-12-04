package com.theprobyte.notes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A note's history: how versions are joined, started, kept apart and swept (the rules Store follows). */
class HistoryTest {
    private val min = 60_000L

    private fun json(n: Note) = JSONObject(n.toJson().toString())
    private fun v(row: Long, born: Long, key: String, sealed: Boolean = false) = Version(row, "n", born, born, sealed, key, "")

    @Test fun editsWithinTwoMinutesJoinTheNewestVersion() {
        val t = 1_000_000_000L
        assertEquals(History.Step.ADD, History.onSave(null, "a", t))
        assertEquals(History.Step.REPLACE, History.onSave(v(1, t, "a"), "b", t + min))
        // Counted from when the version began, so a long stretch of writing still leaves a version every 2 minutes.
        assertEquals(History.Step.ADD, History.onSave(v(1, t, "a"), "b", t + 2 * min))
        assertEquals(History.Step.ADD, History.onSave(v(1, t, "a"), "b", t + 30 * min))
    }

    @Test fun theSameWordsAreNeverKeptTwice() {
        val t = 1_000_000_000L
        assertEquals(History.Step.SKIP, History.onSave(v(1, t, "a"), "a", t + 10 * min))
        assertEquals(History.Step.SKIP, History.onSave(v(1, t, "a", sealed = true), "a", t + min))
    }

    @Test fun openingANoteClosesOffItsVersion() {
        val t = 1_000_000_000L
        assertEquals(History.Step.ADD, History.onOpen(null, "a"))
        assertEquals(History.Step.SEAL, History.onOpen(v(1, t, "a"), "a"))
        assertEquals(History.Step.SKIP, History.onOpen(v(1, t, "a", sealed = true), "a"))
        assertEquals(History.Step.ADD, History.onOpen(v(1, t, "a"), "b"))
        // Once closed off, the next edit starts a version of its own, even a moment later.
        assertEquals(History.Step.ADD, History.onSave(v(1, t, "a", sealed = true), "b", t + 1000))
    }

    @Test fun versionsGoAfterAWeek() {
        val now = 10_000_000_000L
        assertFalse(History.expired(now - 6 * 24 * 60 * min, now))
        assertTrue(History.expired(now - 7 * 24 * 60 * min - 1, now))
    }

    @Test fun onlyWordsAndFilesCountAsChanges() {
        val n = Note(title = "Plan", body = "Market at 9")
        val k = History.key(json(n))
        n.pinned = true; n.color = 3; n.labels.add("Home"); n.remindAt = 123L; n.edited += 5000
        assertEquals(k, History.key(json(n)))
        n.blocks[0].text = "Market at 10"
        assertNotEquals(k, History.key(json(n)))
    }

    @Test fun aLockedNotesFingerprintIsKeyed() {
        val n = Note(title = "PIN")
        n.blocks[0].text = "4821"
        val plain = History.key(json(n))
        val a = History.lockedKey(plain, ByteArray(32) { 1 })
        assertTrue(History.isLockedKey(a))
        assertFalse(a.contains(plain.drop(2)))
        assertEquals(a, History.lockedKey(plain, ByteArray(32) { 1 }))
        assertNotEquals(a, History.lockedKey(plain, ByteArray(32) { 2 }))
    }

    @Test fun versionsKnowTheirFiles() {
        val n = Note(title = "Walk")
        n.attachments.add(Attachment(kind = Attachment.IMAGE, file = "a.jpg", w = 10, h = 10))
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "b.m4a", ms = 1000))
        assertEquals(listOf("a.jpg", "b.m4a"), History.files(json(n)))
    }

    @Test fun earlierVersionsLeaveOutTheNoteAsItIsNow() {
        val list = listOf(v(1, 1, "a"), v(2, 2, "a"), v(3, 3, "b"), v(4, 4, "c"))
        assertEquals(listOf(1L, 3L), History.earlier(list, "c").map { it.row })
        assertEquals(listOf(1L, 3L, 4L), History.earlier(list, "d").map { it.row })
    }
}
