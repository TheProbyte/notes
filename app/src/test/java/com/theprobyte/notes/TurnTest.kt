package com.theprobyte.notes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Photos, drawings and words on a canvas keep how far they're turned. */
class TurnTest {
    private fun line() = Drawing(x = 0.1f, y = 0.1f, strokes = mutableListOf(Stroke(0, 0.01f, Stroke.PEN, floatArrayOf(0f, 0f, 0.6f, 0f))))

    @Test fun aTurnIsKept() {
        val b = Block.canvas()
        b.pics.add(Pic("p1", 0.1f, 0.2f, 0.5f, 33.5f))
        b.drawings.add(line().also { it.r = 90f })
        b.captions.add(Caption(x = 0.2f, y = 0.3f, text = "Hello", r = 315f))
        val back = Block.fromJson(b.toJson())
        assertEquals(33.5f, back.pics[0].r, 0.01f)
        assertEquals(90f, back.drawings[0].r, 0.01f)
        assertEquals(315f, back.captions[0].r, 0.01f)
        assertEquals(33.5f, b.pics[0].copy().r, 0.01f)
        assertEquals(90f, b.drawings[0].copy().r, 0.01f)
        assertEquals(315f, b.captions[0].copy().r, 0.01f)
    }

    @Test fun oldNotesAreUnturned() {
        val p = Block.fromJson(JSONObject("""{"t":"canvas","pics":[{"id":"a","x":0,"y":0,"w":1}]}""")).pics.single()
        assertEquals(0f, p.r, 0f)
        assertEquals(0f, Drawing.fromJson(JSONObject("""{"id":"d","x":0,"y":0,"s":1,"k":[]}""")).r, 0f)
        assertEquals(0f, Caption.fromJson(JSONObject("""{"id":"c","x":0,"y":0,"z":0.05,"c":0,"t":"Hi"}""")).r, 0f)
    }

    @Test fun unturnedSavesNoTurn() {
        assertFalse(line().toJson().has("r"))
        assertFalse(Caption(text = "Hi").toJson().has("r"))
        assertTrue(line().also { it.r = 45f }.toJson().has("r"))
        // Turns are kept between 0 and 360.
        assertEquals(270f, Drawing.fromJson(line().also { it.r = -90f }.toJson()).r, 0.01f)
    }

    @Test fun aTurnedLineReachesLower() {
        val b = Block.canvas()
        b.drawings.add(line())
        val n = Note()
        val flat = Arrange.bottom(b, n)
        b.drawings[0].r = 90f
        assertTrue(Arrange.bottom(b, n) > flat + 0.2f)
    }
}
