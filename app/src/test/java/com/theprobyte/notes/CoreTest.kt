package com.theprobyte.notes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** The parts that must never lose a note: how notes are written and read back, found, reminded and brought over from Keep. */
class CoreTest {

    @Test fun noteSurvivesJson() {
        val n = Note(title = "Groceries", body = "Bold bit and the rest", color = 4, pinned = true, labels = mutableListOf("Home", "Weekly"),
            remindAt = 1_800_000_000_000L, repeat = Repeat.WEEKLY)
        n.spans.add(Span(0, 8, Span.BOLD))
        n.spans.add(Span(0, 4, Span.H1))
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "a.m4a", ms = 4200, wave = floatArrayOf(0.1f, 0.5f, 1f)))
        n.attachments.add(Attachment(kind = Attachment.IMAGE, file = "b.jpg", w = 800, h = 600))
        val back = Note.fromJson(JSONObject(n.toJson().toString()))
        assertEquals(n.id, back.id)
        assertEquals("Groceries", back.title)
        assertEquals(n.body, back.body)
        assertEquals(2, back.spans.size)
        assertEquals(Span.BOLD, back.spans[0].kind)
        assertEquals(8, back.spans[0].end)
        assertEquals(4, back.color)
        assertTrue(back.pinned)
        assertEquals(listOf("Home", "Weekly"), back.labels)
        assertEquals(1_800_000_000_000L, back.remindAt)
        assertEquals(Repeat.WEEKLY, back.repeat)
        assertEquals(2, back.attachments.size)
        assertEquals(4200L, back.voices[0].ms)
        assertEquals(0.5f, back.voices[0].wave[1], 0.01f)
        assertEquals(600, back.images[0].h)
    }

    @Test fun listSurvivesJson() {
        val n = Note(title = "Trip", isList = true)
        n.items.add(Item(text = "Tent"))
        n.items.add(Item(text = "Pegs", checked = true, indent = 1))
        val back = Note.fromJson(n.toJson())
        assertTrue(back.isList)
        assertEquals(2, back.items.size)
        assertTrue(back.items[1].checked)
        assertEquals(1, back.items[1].indent)
        assertEquals(n.items[1].id, back.items[1].id)
    }

    @Test fun spansPastTheTextAreDropped() {
        val o = Note(body = "short").toJson()
        o.put("spans", org.json.JSONArray().put(org.json.JSONArray().put(2).put(99).put(Span.BOLD)))
        val back = Note.fromJson(o)
        assertTrue(back.spans.all { it.end <= back.body.length })
    }

    @Test fun listAndTextTurnIntoEachOther() {
        val n = Note(body = "Milk\nBread\n\nEggs")
        n.toggleList()
        assertTrue(n.isList)
        assertEquals(listOf("Milk", "Bread", "Eggs"), n.items.map { it.text })
        n.items[1].checked = true
        n.toggleList()
        assertFalse(n.isList)
        assertTrue(n.body.contains("Milk"))
        assertTrue(n.body.contains("Eggs"))
    }

    @Test fun emptyNotesAreEmpty() {
        assertTrue(Note().isEmpty)
        assertTrue(Note(title = "  ").isEmpty)
        assertFalse(Note(body = "x").isEmpty)
        assertFalse(Note().apply { attachments.add(Attachment(kind = Attachment.IMAGE, file = "x.jpg")) }.isEmpty)
    }

    @Test fun repeatsLandInTheFuture() {
        val c = Calendar.getInstance().apply { set(2026, Calendar.JANUARY, 31, 9, 0, 0); set(Calendar.MILLISECOND, 0) }
        val at = c.timeInMillis
        val now = at + 3 * 86_400_000L + 1000
        val daily = Repeat.next(at, Repeat.DAILY, now)
        assertTrue(daily > now)
        assertTrue(daily - now <= 86_400_000L)
        // Monthly from the 31st: the end of February, then back to the 31st in March.
        val feb = Calendar.getInstance().apply { timeInMillis = Repeat.next(at, Repeat.MONTHLY, at + 1000) }
        assertEquals(Calendar.FEBRUARY, feb.get(Calendar.MONTH))
        assertEquals(28, feb.get(Calendar.DAY_OF_MONTH))
        val mar = Calendar.getInstance().apply { timeInMillis = Repeat.next(at, Repeat.MONTHLY, feb.timeInMillis + 1000) }
        assertEquals(31, mar.get(Calendar.DAY_OF_MONTH))
        // Once: left as it is.
        assertEquals(at, Repeat.next(at, Repeat.NONE, now))
    }

    @Test fun searchForgivesCaseAndAccents() {
        val n = Note(title = "Crème brûlée", body = "Sugar on top")
        assertTrue(Search.matches(n, "creme"))
        assertTrue(Search.matches(n, "BRULEE sugar"))
        assertFalse(Search.matches(n, "custard"))
        val l = Note(isList = true).apply { items.add(Item(text = "Tomatoes")) }
        assertTrue(Search.matches(l, "tomato"))
    }

    @Test fun boardShowsTheRightPlace() {
        val now = System.currentTimeMillis()
        val a = Note(title = "a", pinned = true, edited = now - 5000)
        val b = Note(title = "b", edited = now)
        val c = Note(title = "c", archived = true)
        val d = Note(title = "d", trashed = now)
        val e = Note(title = "e", remindAt = now + 1000, labels = mutableListOf("Home"))
        val all = listOf(a, b, c, d, e)
        val main = Search.board(all, Filter()).map { it.title }
        assertEquals("a", main.first())
        assertFalse("c" in main)
        assertFalse("d" in main)
        assertEquals(listOf("c"), Search.board(all, Filter(Filter.Place.ARCHIVE)).map { it.title })
        assertEquals(listOf("d"), Search.board(all, Filter(Filter.Place.TRASH)).map { it.title })
        assertEquals(listOf("e"), Search.board(all, Filter(Filter.Place.REMINDERS)).map { it.title })
        assertEquals(listOf("e"), Search.board(all, Filter(Filter.Place.LABEL, "Home")).map { it.title })
        assertEquals(listOf("e"), Search.board(all, Filter(kinds = setOf(Filter.Kind.REMINDERS))).map { it.title })
    }

    @Test fun filtersAreRemembered() {
        val labels = listOf("Home")
        assertEquals(Filter.Place.LABEL, Filter.fromKey(Filter(Filter.Place.LABEL, "Home").key(), labels).place)
        assertEquals(Filter.Place.ALL, Filter.fromKey("label:Gone", labels).place)
        assertEquals(Filter.Place.TRASH, Filter.fromKey("trash", labels).place)
    }

    @Test fun keepNotesComeOver() {
        val o = JSONObject("""{"title":"Packing","color":"TEAL","isPinned":true,"isArchived":false,"isTrashed":false,
            "createdTimestampUsec":1700000000000000,"userEditedTimestampUsec":1700000500000000,
            "labels":[{"name":"Travel"}],
            "listContent":[{"text":"Passport","isChecked":false},{"text":"Charger","isChecked":true}]}""")
        val n = KeepImport.parse(o)
        assertNotNull(n)
        n!!
        assertEquals("Packing", n.title)
        assertTrue(n.isList)
        assertEquals(2, n.items.size)
        assertTrue(n.items[1].checked)
        assertTrue(n.pinned)
        assertEquals(listOf("Travel"), n.labels)
        assertEquals(1_700_000_500_000L, n.edited)
        assertTrue(n.color != 0)
        assertNull(KeepImport.parse(JSONObject("""{"textContent":"   ","title":""}""")))
    }

    @Test fun releaseTagsAreRead() {
        assertEquals(42L, Updater.buildOf("build-42"))
        assertEquals(0L, Updater.buildOf("v1.0"))
        assertEquals(0L, Updater.buildOf(""))
    }

    @Test fun waveformsSquashToFit() {
        val w = Voice.squash(List(400) { if (it == 200) 0.5f else 0.1f }, 40)
        assertEquals(40, w.size)
        assertEquals(1f, w.max(), 0.001f)
        assertTrue(w.all { it in 0f..1f })
        assertEquals(10, Voice.squash(emptyList(), 10).size)
    }
}
