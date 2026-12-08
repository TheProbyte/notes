package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding notes: where the words were, a letter forgiven, what ranks first. */
class SearchTest {
    private fun note(title: String, vararg blocks: Block) = Note(title = title).also { it.blocks = blocks.toMutableList() }

    @Test fun somethingNewGoesOnTopSortedByHand() {
        // Three placed by hand, then one shared in from the browser: it's first, not under them all.
        val placed = (1..3).map { i -> Note(title = "Placed $i").also { it.order = i * Order.STEP; it.edited = 1000L * i } }
        val shared = Note(title = "From the web").also { it.order = Order.top(placed); it.edited = 0L }
        assertEquals(shared, (placed + shared).sortedWith(Sort.by(Sort.HAND)).first())
    }

    @Test fun accentsAndCaseAreForgiven() {
        val n = note("Café list", Block.text("Crème brûlée"))
        assertTrue(Search.matches(n, "cafe"))
        assertTrue(Search.matches(n, "BRULEE creme"))
        assertFalse(Search.matches(n, "tea"))
    }

    @Test fun saysWhereItMatched() {
        val n = note("Sunday", Block.text("Market at 9\nthen the long walk along the river"),
            Block.list(listOf(Item(text = "Call Mum"), Item(text = "Book the table", checked = true))))
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "v.m4a", transcript = "bring the picnic rug"))
        assertEquals(Search.WORDS, Search.match(n, "river")!!.first!!.field.where)
        val item = Search.match(n, "table")!!.first!!
        assertEquals(Search.ITEM, item.field.where)
        assertTrue(item.field.checked)
        assertEquals(Search.VOICE, Search.match(n, "picnic")!!.first!!.field.where)
        // Only in the title: nothing in the words to show.
        assertNull(Search.match(n, "sunday")!!.first)
        assertEquals(1, Search.match(n, "sunday")!!.inTitle.size)
    }

    @Test fun readsWordsOnACanvas() {
        val n = note("Trip", Block.canvas().apply { captions.add(Caption(text = "The cabin by the lake")) })
        val m = Search.match(n, "lake")
        assertNotNull(m)
        assertEquals(Search.CAPTION, m!!.first!!.field.where)
    }

    @Test fun snippetIsTheLineWithTheWordsLit() {
        val n = note("", Block.text("First line\nA very long line that goes on and on before the river comes, and after"))
        val s = Search.snippet(Search.match(n, "river")!!)!!
        assertTrue(s.text, s.text.startsWith("…"))
        assertFalse(s.text.contains("First line"))
        val lit = s.lit.single()
        assertEquals("river", s.text.substring(lit[0], lit[1]))
    }

    @Test fun oneLetterIsForgivenInLongWordsOnly() {
        val n = note("", Block.text("Tomatoes and basil, a little garlic"))
        assertTrue(Search.matches(n, "tomatos"))   // a letter missing
        assertTrue(Search.matches(n, "garlick"))   // a letter extra
        assertTrue(Search.matches(n, "garlix"))    // a letter wrong
        assertFalse(Search.matches(n, "garlxx"))   // two wrong
        assertTrue(Search.matches(n, "basel"))     // five letters, one wrong
        assertFalse(Search.matches(n, "bosil x"))
        assertFalse(Search.matches(n, "bsl"))      // short words must be as typed
        assertFalse(Search.matches(n, "ane"))
        assertEquals(1, Search.match(n, "tomatos")!!.fuzzy)
        assertEquals(0, Search.match(n, "tomato")!!.fuzzy)
    }

    @Test fun nearFindsThePlace() {
        val out = ArrayList<IntArray>()
        Search.near("we went to the markte early", "market", out)
        val p = out.single()
        assertEquals("markte", "we went to the markte early".substring(p[0], p[1]).trim())
    }

    @Test fun exactFirstThenTitles() {
        val a = note("Notes", Block.text("garlick bread"))
        val b = note("Garlic", Block.text("Roast it"))
        val c = note("Dinner", Block.text("garlic and oil"))
        for ((i, n) in listOf(a, b, c).withIndex()) n.edited = 1000L + i
        val list = Search.board(listOf(a, b, c), Filter(query = "garlic"))
        assertEquals(listOf(b, c, a), list)
    }

    @Test fun lockedNotesOnlyByTitle() {
        val n = note("Bank", Block.text("pin 1234 secret")).also { it.locked = true }
        assertTrue(Search.matches(n, "bank"))
        assertFalse(Search.matches(n, "secret"))
    }

    @Test fun changesAreSeen() {
        val n = note("", Block.text("apples"))
        assertTrue(Search.matches(n, "apples"))
        n.blocks[0].text = "pears"
        n.rev++
        assertFalse(Search.matches(n, "apples"))
        assertTrue(Search.matches(n, "pears"))
    }

    @Test fun findInNoteSpots() {
        val t = "The river walk, then the Rivers café"
        assertEquals(listOf("river walk"), Search.spots(t, "River Walk").map { t.substring(it[0], it[1]) })
        assertEquals(listOf("river", "walk", "River"), Search.spots(t, "walk river").map { t.substring(it[0], it[1]) })
        assertEquals(listOf("café"), Search.spots(t, "cafe").map { t.substring(it[0], it[1]) })
    }

    @Test fun kindsAndColour() {
        val now = 100L * 24 * 3600_000L
        val link = note("Trip", Block.text("Book at example.com/cabins")).also { it.edited = now - 3600_000L }
        val drawn = note("Sketch", Block.canvas().apply { drawings.add(Drawing(strokes = mutableListOf(Stroke(0, 0.01f, Stroke.PEN, floatArrayOf(0f, 0f, 1f, 1f))))) })
            .also { it.edited = now - 9 * 24 * 3600_000L; it.color = 3 }
        val mail = note("Write", Block.text("sam@mail.org")).also { it.edited = now }
        fun shown(f: Filter) = listOf(link, drawn, mail).filter { Search.shows(it, f, now) }
        assertEquals(listOf(link), shown(Filter(kinds = setOf(Filter.Kind.LINKS))))
        assertEquals(listOf(drawn), shown(Filter(kinds = setOf(Filter.Kind.DRAWINGS))))
        assertEquals(listOf(link, mail), shown(Filter(kinds = setOf(Filter.Kind.WEEK))))
        assertEquals(listOf(drawn), shown(Filter(color = 3)))
        assertEquals("example.com/cabins", Search.links(link).single().shown)
    }
}
