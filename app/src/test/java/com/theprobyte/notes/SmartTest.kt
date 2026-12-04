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

    /** Day, month (1 to 12), year and time. */
    private fun full(t: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = t }
        return "%d/%d/%d %02d:%02d".format(c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1, c.get(Calendar.YEAR), c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    private fun one(t: String, dayFirst: Boolean = true) = Smart.times(t, now, dayFirst).single()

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

    @Test fun datesWithMonths() {
        assertEquals("12/3/2026 09:00", full(one("dinner on 12 March").at))
        assertEquals("12/3/2026 09:00", full(one("March 12").at))
        assertEquals("12/3/2026 15:00", full(one("12th Mar 3pm").at))
        assertEquals("24/12/2025 19:30", full(one("Dec 24 at 7:30pm").at))
        // Later this month is this year; gone already, next year.
        assertEquals("1/12/2026 09:00", full(one("1 December").at))
        assertEquals("Dec 24 at 7:30pm", one("Dec 24 at 7:30pm").value)
        assertTrue(Smart.times("you may 2 go", now).isEmpty())
        assertTrue(Smart.times("31 February", now).isEmpty())
    }

    @Test fun slashDatesByTheLocale() {
        assertEquals("12/3/2026 09:00", full(one("on 12/3", dayFirst = true).at))
        assertEquals("3/12/2025 09:00", full(one("on 12/3", dayFirst = false).at))
        assertEquals("5/1/2027 10:00", full(one("5/1/27 10am").at))
        // A half cup is not the 1st of February; with a time or "by" it's a date.
        assertTrue(Smart.times("1/2 cup", now, true).isEmpty())
        assertEquals("1/2/2026 09:00", full(one("pay it by 1/2", dayFirst = true).at))
        assertEquals("1/2/2026 15:00", full(one("1/2 at 3pm", dayFirst = true).at))
        assertTrue(Smart.times("version 1.12/3", now, true).isEmpty())
    }

    @Test fun inSomeTime() {
        assertEquals("3 16:00", at(one("in 2 hours").at))
        assertEquals("3 14:30", at(one("in 30 minutes").at))
        assertEquals("3 15:00", at(one("in an hour").at))
        assertEquals("6 09:00", at(one("in 3 days").at))
        assertEquals("6 17:00", at(one("in 3 days at 5pm").at))
        assertEquals("17 09:00", at(one("in 2 weeks").at))
    }

    @Test fun nextWeekAndThisEvening() {
        // The Monday after this week.
        assertEquals("8 09:00", at(one("next week").at))
        assertEquals("3 19:00", at(one("this evening").at))
        assertEquals("3 20:30", at(one("this evening 8:30").at))
    }

    @Test fun everyWeekNeedsATime() {
        val f = one("gym every monday 8am")
        assertEquals("8 08:00", at(f.at))
        assertEquals(Repeat.WEEKLY, f.repeat)
        assertEquals("every monday 8am", f.value)
        val d = one("every day at 7:15")
        assertEquals(Repeat.DAILY, d.repeat)
        assertEquals("4 07:15", at(d.at))
        assertTrue(Smart.times("every monday", now).isEmpty())
        assertEquals(Repeat.NONE, one("monday 8am").repeat)
    }
}
