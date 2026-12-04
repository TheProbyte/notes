package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Test

/** Struck through, highlighted and code: kept with the note and written out as Markdown. */
class FormatTest {
    @Test fun newKindsAreKept() {
        val b = Block.text("old new mark code", listOf(Span(0, 3, Span.STRIKE), Span(8, 12, Span.HIGHLIGHT), Span(13, 17, Span.CODE)))
        val back = Block.fromJson(b.toJson())
        assertEquals(listOf(Span.STRIKE, Span.HIGHLIGHT, Span.CODE), back.spans.map { it.kind })
        assertEquals(listOf(13, 17), back.spans.last().let { listOf(it.start, it.end) })
    }

    @Test fun markdownMarks() {
        val b = Block.text("old new mark a_b*c", listOf(Span(0, 3, Span.STRIKE), Span(8, 12, Span.HIGHLIGHT), Span(13, 18, Span.CODE)))
        assertEquals("~~old~~ new ==mark== `a_b*c`", Export.inline(b))
        val both = Block.text("very", listOf(Span(0, 4, Span.BOLD), Span(0, 4, Span.STRIKE)))
        assertEquals("**~~very~~**", Export.inline(both))
    }
}
