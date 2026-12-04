package com.theprobyte.notes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Updates never cost a note: a copy of every note as kept, and parts a version doesn't know written back untouched. */
class SafetyTest {
    @Test fun copyBeforeAnUpdate() {
        val dir = Files.createTempDirectory("notes").toFile()
        val a = Note(title = "Shopping", body = "milk")
        a.attachments.add(Attachment(kind = Attachment.IMAGE, file = "p1.jpg"))
        val rows = listOf(a.toJson().toString(), "{not json")
        assertTrue(Safety.write(dir, 7, Safety.snapshot(rows, "[\"Home\"]", null, 6, 7, 1000L)))
        val copy = Safety.read(Safety.copies(Safety.dir(dir)).first())
        assertNotNull(copy)
        assertEquals(1, copy!!.rows.size)
        assertEquals("Shopping", Note.fromJson(copy.rows[0]).title)
        assertEquals(setOf("p1.jpg"), copy.files)
        assertEquals(setOf("p1.jpg"), Safety.files(dir))
        // Only the newest 3 are kept.
        for (v in 8L..11L) Safety.write(dir, v, Safety.snapshot(rows, null, null, v - 1, v, v))
        assertEquals(listOf("before-11.json", "before-10.json", "before-9.json"), Safety.copies(Safety.dir(dir)).map { it.name })
        dir.deleteRecursively()
    }

    @Test fun unknownPartsKept() {
        val o = Note(title = "Trip", body = "pack").toJson()
        o.put("mood", "sunny")
        o.getJSONArray("blocks").getJSONObject(0).put("glow", JSONObject().put("k", 2))
        val n = Note.fromJson(o)
        val back = n.copy().toJson()
        assertEquals("sunny", back.getString("mood"))
        assertEquals(2, back.getJSONArray("blocks").getJSONObject(0).getJSONObject("glow").getInt("k"))
        // What this version writes itself always wins.
        n.title = "Trip 2"
        assertEquals("Trip 2", n.toJson().getString("title"))
        // Older notes' fields become blocks, not leftovers.
        val old = Note.fromJson(JSONObject().put("id", "x").put("title", "Old").put("body", "words"))
        assertTrue(!old.toJson().has("body"))
        assertEquals("words", old.blocks[0].text)
    }
}
