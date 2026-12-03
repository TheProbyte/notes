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
        n.blocks[0].spans.add(Span(0, 8, Span.BOLD))
        n.blocks[0].spans.add(Span(0, 4, Span.H1))
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "a.m4a", ms = 4200, wave = floatArrayOf(0.1f, 0.5f, 1f)))
        n.attachments.add(Attachment(kind = Attachment.IMAGE, file = "b.jpg", w = 800, h = 600))
        val back = Note.fromJson(JSONObject(n.toJson().toString()))
        assertEquals(n.id, back.id)
        assertEquals("Groceries", back.title)
        assertEquals(n.text, back.text)
        val spans = back.blocks.first { it.kind == Block.TEXT }.spans
        assertEquals(2, spans.size)
        assertEquals(Span.BOLD, spans[0].kind)
        assertEquals(8, spans[0].end)
        // Its photo sits on a canvas.
        assertEquals(back.images[0].id, back.blocks.first { it.kind == Block.CANVAS }.pics[0].id)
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
        val n = Note(title = "Trip")
        n.blocks = arrayListOf(Block.list(listOf(Item(text = "Tent"), Item(text = "Pegs", checked = true, indent = 1))))
        val back = Note.fromJson(n.toJson())
        assertTrue(back.isList)
        assertEquals(2, back.allItems.size)
        assertTrue(back.allItems[1].checked)
        assertEquals(1, back.allItems[1].indent)
        assertEquals(n.allItems[1].id, back.allItems[1].id)
    }

    @Test fun spansPastTheTextAreDropped() {
        val o = JSONObject().put("id", "x").put("body", "short")
        o.put("spans", org.json.JSONArray().put(org.json.JSONArray().put(2).put(99).put(Span.BOLD)))
        val back = Note.fromJson(o)
        val b = back.blocks.first()
        assertTrue(b.spans.all { it.end <= b.text.length })
    }

    @Test fun olderNotesBecomeBlocks() {
        // A list note from before notes could mix words and lists, with 2 photos (one wide).
        val o = JSONObject("""{"id":"n1","title":"Old","list":true,"items":[{"id":"i1","t":"Milk","c":false,"i":0},{"id":"i2","t":"Eggs","c":true,"i":1}],
            "files":[{"id":"p1","kind":"image","file":"a.jpg","w":800,"h":600,"size":1},{"id":"p2","kind":"image","file":"b.jpg","w":600,"h":600}],
            "created":1,"edited":2}""")
        val n = Note.fromJson(o)
        assertEquals(listOf(Block.CANVAS, Block.LIST), n.blocks.map { it.kind })
        assertEquals(listOf("Milk", "Eggs"), n.allItems.map { it.text })
        val c = n.blocks[0]
        assertEquals(listOf("p1", "p2"), c.pics.map { it.id })
        assertEquals(1f, c.pics[0].w, 0.001f)
        // The small one sits under the wide one.
        assertTrue(c.pics[1].y >= 0.75f)
        // And it reads back the same.
        val back = Note.fromJson(n.toJson())
        assertEquals(n.toJson().toString(), back.toJson().toString())
    }

    @Test fun mixedNotesAndDrawingsSurviveJson() {
        val n = Note(title = "Mixed")
        n.blocks = arrayListOf(Block.text("Before"), Block.list(listOf(Item(text = "One"))), Block.text("After"),
            Block.canvas(0.5f).apply {
                drawings.add(Drawing(x = 0.2f, y = 0.1f, s = 0.5f, strokes = mutableListOf(Stroke(0xFF112233.toInt(), 0.01f, Stroke.MARKER, floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f)))))
                captions.add(Caption(x = 0.1f, y = 0.3f, text = "Here"))
            }, Block.rule(), Block.styled(Block.QUOTE, "Said"))
        val back = Note.fromJson(JSONObject(n.toJson().toString()))
        assertEquals(listOf(Block.TEXT, Block.LIST, Block.TEXT, Block.CANVAS, Block.RULE, Block.TEXT), back.blocks.map { it.kind })
        assertEquals(Block.QUOTE, back.blocks[5].style)
        assertEquals("Before\nAfter\nSaid", back.text)
        assertEquals("Here", back.blocks[3].captions[0].text)
        assertFalse(back.isList)
        assertTrue(back.hasList)
        val dr = back.blocks[3].drawings[0]
        assertEquals(0.5f, dr.s, 0.0002f)
        val k = dr.strokes[0]
        assertEquals(Stroke.MARKER, k.pen)
        assertEquals(0.3f, k.pts[2], 0.0002f)
        // Where it reaches on the canvas: its own space moved and halved.
        val b = dr.bounds()
        assertEquals(0.2f + 0.5f * (0.1f - 0.005f), b[0], 0.0002f)
        assertTrue(back.drawn)
        assertTrue(back.plain().contains("☐ One"))
    }

    @Test fun photosAlwaysSitOnACanvas() {
        val n = Note(body = "Text")
        val a = Attachment(kind = Attachment.IMAGE, file = "a.jpg", w = 400, h = 300)
        val b = Attachment(kind = Attachment.IMAGE, file = "b.jpg", w = 300, h = 400)
        n.attachments.add(a)
        n.tidyPics()
        assertEquals(Block.CANVAS, n.blocks[0].kind)
        assertEquals(1f, n.blocks[0].pics[0].w, 0.001f)
        n.attachments.add(b)
        n.tidyPics()
        assertEquals(2, n.blocks[0].pics.size)
        // Gone from the note, gone from the canvas.
        n.attachments.remove(a)
        n.tidyPics()
        assertEquals(listOf(b.id), n.blocks[0].pics.map { it.id })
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
        val l = Note().apply { blocks = arrayListOf(Block.list(listOf(Item(text = "Tomatoes")))) }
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
        for (p in Filter.SMART) assertEquals(p, Filter.fromKey(Filter(p).key(), labels).place)
    }

    @Test fun smartPlacesGatherByWhatsInside() {
        val photo = Note(title = "p").apply { attachments.add(Attachment(kind = Attachment.IMAGE, file = "a.jpg")) }
        val voice = Note(title = "v").apply { attachments.add(Attachment(kind = Attachment.AUDIO, file = "a.m4a")) }
        val list = Note(title = "l", isList = true)
        val drawn = Note(title = "d").apply { blocks.add(Block.canvas().also { it.drawings.add(Drawing(strokes = mutableListOf(Stroke(0, 0.01f, 0, floatArrayOf(0f, 0f, 1f, 1f))))) }) }
        val old = Note(title = "o", archived = true, isList = true)
        val all = listOf(photo, voice, list, drawn, old)
        fun at(p: Filter.Place) = Search.board(all, Filter(p)).map { it.title }
        assertEquals(listOf("p"), at(Filter.Place.PHOTOS))
        assertEquals(listOf("v"), at(Filter.Place.VOICE))
        assertEquals(listOf("l"), at(Filter.Place.LISTS))
        assertEquals(listOf("d"), at(Filter.Place.DRAWINGS))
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
        assertEquals(2, n.allItems.size)
        assertTrue(n.allItems[1].checked)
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

    @Test fun olderDrawingsBecomeOneDrawing() {
        val o = JSONObject("""{"id":"n","title":"","blocks":[{"id":"c","t":"canvas","tall":0.5,"ink":[{"c":1,"w":0.01,"k":0,"p":[1000,2000,3000,4000]}]}]}""")
        val n = Note.fromJson(o)
        val c = n.blocks[0]
        assertEquals(1, c.drawings.size)
        assertEquals(0f, c.drawings[0].x, 0f)
        assertEquals(1f, c.drawings[0].s, 0f)
        assertEquals(0.4f, c.drawings[0].strokes[0].pts[3], 0.0002f)
        assertTrue(n.drawn)
    }

    @Test fun lockedOrderAndTranscriptsSurviveJson() {
        val n = Note(title = "Secret")
        n.locked = true
        n.order = 42L
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "a.m4a", ms = 3000, transcript = "hello there", words = longArrayOf(0, 900)))
        val back = Note.fromJson(JSONObject(n.toJson().toString()))
        assertTrue(back.locked)
        assertEquals(42L, back.order)
        assertEquals("hello there", back.voices[0].transcript)
        assertEquals(900L, back.voices[0].words[1])
    }

    @Test fun boardSortsFourWays() {
        val now = System.currentTimeMillis()
        val a = Note(title = "Banana", created = now - 3000, edited = now - 3000)
        val b = Note(title = "", body = "apple pie", created = now - 1000, edited = now - 2000)
        val c = Note(title = "Cherry", created = now - 2000, edited = now)
        val p = Note(title = "Zed", pinned = true, created = now - 9000, edited = now - 9000)
        val all = listOf(a, b, c, p)
        fun order(s: Int) = Search.board(all, Filter(), s).map { it.title.ifEmpty { "-" } }
        assertEquals(listOf("Zed", "Cherry", "-", "Banana"), order(Sort.EDITED))
        assertEquals(listOf("Zed", "-", "Cherry", "Banana"), order(Sort.CREATED))
        // A note with no title goes by its first line.
        assertEquals(listOf("Zed", "-", "Banana", "Cherry"), order(Sort.TITLE))
        a.order = 3000; b.order = 1000; c.order = 2000
        assertEquals(listOf("Zed", "Banana", "Cherry", "-"), order(Sort.HAND))
    }

    @Test fun droppingByHandMovesOnlyWhatItMust() {
        val a = Note(title = "a", order = 3000)
        val b = Note(title = "b", order = 2000)
        val c = Note(title = "c", order = 1000)
        // c dropped between a and b: only c changes, to between them.
        val ch = Order.drop(listOf(a, c, b), c, renumber = false)
        assertEquals(1, ch.size)
        assertEquals(2500L, ch[0].second)
        // To the top and the bottom.
        assertEquals(4000L, Order.drop(listOf(c, a, b), c, false)[0].second)
        val w = Note(title = "w", order = 5000)
        assertEquals(1000L, Order.drop(listOf(a, b, w), w, false)[0].second)
        // No room between them: all of them are numbered afresh, in the order they now sit.
        val x = Note(title = "x", order = 5); val y = Note(title = "y", order = 4); val z = Note(title = "z", order = 0)
        val fresh = Order.drop(listOf(x, z, y), z, false).associate { it.first.title to it.second }
        assertEquals(3000L, fresh["x"]); assertEquals(2000L, fresh["z"]); assertEquals(1000L, fresh["y"])
        // Switched to By hand: what's on the board now is kept as it is.
        val r = Order.drop(listOf(a, c, b), c, renumber = true).associate { it.first.title to it.second }
        assertEquals(2000L, r["c"]); assertEquals(1000L, r["b"]); assertFalse("a" in r)
    }

    @Test fun mergingPoursOneNoteIntoAnother() {
        val into = Note(title = "Trip", body = "Pack light", labels = mutableListOf("Travel"))
        val from = Note(title = "Packing", isList = true, labels = mutableListOf("Home", "travel"), remindAt = 1_800_000_000_000L)
        from.blocks[0].items = mutableListOf(Item(text = "Boots"), Item(text = "Hat", checked = true))
        from.attachments.add(Attachment(kind = Attachment.IMAGE, file = "p.jpg", w = 10, h = 10))
        from.tidyPics()
        val before = from.toJson().toString()
        Merge.into(into, from, 42L)
        assertEquals("Trip", into.title)
        val kinds = into.blocks.map { it.kind }
        assertEquals(listOf(Block.TEXT, Block.RULE, Block.TEXT, Block.CANVAS, Block.LIST), kinds)
        assertEquals("Packing", into.blocks[2].text)
        assertEquals(Block.H1, into.blocks[2].style)
        assertEquals(listOf("Boots", "Hat"), into.allItems.map { it.text })
        assertEquals(1, into.images.size)
        assertEquals(into.images[0].id, into.blocks[3].pics[0].id)
        // Labels joined once each, whatever their case.
        assertEquals(listOf("Travel", "Home"), into.labels)
        assertEquals(1_800_000_000_000L, into.remindAt)
        assertEquals(42L, from.trashed)
        // The dropped note itself is untouched but for going to the trash.
        from.trashed = 0L
        assertEquals(before, from.toJson().toString())
        // Into a note with nothing in it: no divider, and its title taken.
        val blank = Note()
        Merge.into(blank, Note(title = "Idea", body = "Paint the fence"), 1L)
        assertEquals("Idea", blank.title)
        assertEquals(listOf(Block.TEXT), blank.blocks.map { it.kind })
        assertEquals("Paint the fence", blank.text)
    }

    @Test fun lockedNotesAreFoundByTitleOnly() {
        val n = Note(title = "Bank", body = "PIN is under the plant", isList = false, labels = mutableListOf("Home"))
        n.attachments.add(Attachment(kind = Attachment.IMAGE, file = "card.jpg"))
        n.locked = true
        assertTrue(Search.matches(n, "bank"))
        assertFalse(Search.matches(n, "plant"))
        assertFalse(Search.matches(n, "home"))
        assertTrue(Search.board(listOf(n), Filter(Filter.Place.PHOTOS)).isEmpty())
        assertTrue(Search.board(listOf(n), Filter(kinds = setOf(Filter.Kind.PHOTOS))).isEmpty())
        // Untitled, it's sorted with no name at all (its first line stays hidden).
        assertEquals("", Sort.name(Note(body = "secret").apply { locked = true }))
    }
}
