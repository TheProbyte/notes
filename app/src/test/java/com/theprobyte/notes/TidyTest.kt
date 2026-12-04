package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Clean up's rules: capitals, a lone "i", spaces; links and dotted words left alone; formatting kept on its words. */
class TidyTest {
    private fun tidy(t: String) = Tidy.apply(t, Tidy.rules(t))

    @Test fun capitals() {
        assertEquals("Went to the shop. Then home! What now? Not sure", tidy("went to the shop. then home! what now? not sure"))
        assertEquals("First line\nSecond line", tidy("first line\nsecond line"))
        assertEquals("I think I'm done, I'll go", tidy("i think i'm done, i'll go"))
    }

    @Test fun spaces() {
        assertEquals("One two, three. Four", tidy("one  two ,three . four"))
        assertEquals("Ends here\nNext", tidy("ends here   \nnext"))
        assertEquals("In june. I think so", Tidy.tidy("in june .i think so"))
        assertEquals("  Kept indent", tidy("  kept indent"))
    }

    @Test fun leftAlone() {
        assertEquals("See example.com and e.g. this, i.e. that", tidy("see example.com and e.g. this, i.e. that"))
        assertEquals("Ok... maybe later", tidy("ok... maybe later"))
        assertEquals("iPhone is mine", tidy("iPhone is mine"))
        assertEquals("Mail me@here.org now. 3 eggs", tidy("mail me@here.org now. 3 eggs"))
        assertEquals("Open https://a.io/x?q=1 now", tidy("open https://a.io/x?q=1 now"))
        assertEquals("Price is 1,000 :)", tidy("price is 1,000 :)"))
        assertEquals("Page 3. then", tidy("page 3. then"))
    }

    @Test fun spansStayOnTheirWords() {
        val t = "hello  world. bold here"
        val spans = mutableListOf(Span(14, 18, Span.BOLD))
        val out = Tidy.apply(t, Tidy.rules(t), spans)
        assertEquals("Hello world. Bold here", out)
        assertEquals("Bold", out.substring(spans[0].start, spans[0].end))
    }

    @Test fun spelling() {
        assertTrue(Tidy.takes("teh", "the", typo = true, recommended = true))
        assertTrue(Tidy.takes("recieve", "receive", typo = true, recommended = false))
        assertFalse(Tidy.takes("Kade", "Made", typo = true, recommended = false))
        assertFalse(Tidy.takes("gonna", "going", typo = true, recommended = false))
        assertFalse(Tidy.takes("McDonald", "Macdonald", typo = true, recommended = true))
        assertFalse(Tidy.takes("word", "ward", typo = false, recommended = true))
        assertEquals("The", Tidy.cased("Teh", "the"))
        assertEquals(1, Tidy.slips("recieve", "receive"))
    }

    @Test fun wholeNote() {
        val n = Note(title = "groceries", body = "need these  today .")
        n.blocks.add(Block.list(listOf(Item(text = "milk"), Item(text = "iPad case"))))
        assertTrue(Tidy.note(n))
        assertEquals("Groceries", n.title)
        assertEquals("Need these today.", n.blocks[0].text)
        assertEquals(listOf("Milk", "iPad case"), n.blocks[1].items.map { it.text })
        assertFalse(Tidy.note(n))
    }
}
