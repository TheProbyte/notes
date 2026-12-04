package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SmartTest {
    // Wednesday 3 December 2025, 14:00.
    private val now = Calendar.getInstance().apply { set(2025, Calendar.DECEMBER, 3, 14, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    private fun at(t: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = t }
        return "%d %02d:%02d".format(c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    @Test fun linksMailPhonesAndPlaces() {
        val t = "See example.com/menu, write to sam@mail.org, call 0412 345 678 or go to 12 Smith Street, Fitzroy."
        val f = Smart.find(t, now)
        val kinds = f.map { it.kind }
        assertEquals(listOf(Smart.LINK, Smart.MAIL, Smart.PHONE, Smart.PLACE), kinds)
        assertEquals("https://example.com/menu", f[0].value)
        assertEquals("sam@mail.org", f[1].value)
        assertEquals("0412345678", f[2].value)
        assertTrue(f[3].value.startsWith("12 Smith Street"))
    }

    @Test fun datesAreNotPhones() {
        assertTrue(Smart.find("on 2025-12-03 we left", now).none { it.kind == Smart.PHONE })
    }

    @Test fun timesBecomeMoments() {
        assertEquals("4 09:00", at(Smart.times("tomorrow 9am", now).single().at))
        assertEquals("4 09:00", at(Smart.times("9am tomorrow", now).single().at))
        assertEquals("5 15:00", at(Smart.times("call them friday at 3pm", now).single().at))
        assertEquals("3 17:30", at(Smart.times("meet at 17:30", now).single().at))
        assertEquals("4 10:00", at(Smart.times("at 10am", now).single().at))
        assertEquals("3 20:00", at(Smart.times("tonight", now).single().at))
        assertEquals("10 09:00", at(Smart.times("wednesday", now).single().at))
        assertTrue(Smart.times("I sat down today, it was 12 degrees", now).isEmpty())
    }

    @Test fun linksToNotes() {
        val f = Smart.find("See [[Shopping]] and example.com", now)
        assertEquals(listOf(Smart.NOTE, Smart.LINK), f.map { it.kind })
        assertEquals("Shopping", f[0].value)
        // Nothing inside a link to a note is anything else.
        assertEquals(listOf(Smart.NOTE), Smart.find("[[Call Sam tomorrow 9am at site.com]]", now).map { it.kind })
        assertEquals(4 to "Sho", Smart.typingNote("See [[Sho", 9))
        assertEquals(4 to "", Smart.typingNote("See [[", 6))
        assertEquals(null, Smart.typingNote("See [[Shopping]] x", 18))
        assertEquals(null, Smart.typingNote("[[a\nb", 5))
    }
}
