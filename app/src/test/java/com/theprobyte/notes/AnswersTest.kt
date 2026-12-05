package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class AnswersTest {
    /** Thursday 3 December 2026, 10am. */
    private val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 3, 10, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    @Test fun sums() {
        assertEquals("= 14", Answers.find("2 + 3 * 4", now)!!.text)
        assertEquals("= 144", Answers.find("12 squared", now)!!.text)
        assertEquals("= 9", Answers.find("square root of 81", now)!!.text)
        assertEquals("25% of 17,000 = 4,250", Answers.find("25 percent of 17000", now)!!.text)
        assertEquals("= 19,550", Answers.find("17000 + 15%", now)!!.text)
        assertEquals("Tip 9.77 · total 64.07", Answers.find("18% tip on 54.30", now)!!.text)
        assertEquals("25 is 12.5% of 200", Answers.find("25 is what percent of 200", now)!!.text)
        assertEquals("4250", Answers.find("what's 17k / 4", now)!!.copy)
    }

    @Test fun conversions() {
        assertEquals("100 °F = 37.78 °C", Answers.find("100 f to c", now)!!.text)
        assertEquals("5 mi = 8.05 km", Answers.find("5 mi", now)!!.text)
        assertEquals("2 cups = 473.2 ml", Answers.find("2 cups in ml", now)!!.text)
        assertEquals("1 acres = 0.405 ha", Answers.find("1 acre", now)!!.text)
        assertEquals("8.05 km", Answers.find("5 mi", now)!!.copy)
        assertEquals("30 mpg = 7.84 L/100km", Answers.find("30 mpg", now)!!.text)
    }

    @Test fun timers() {
        val a = Answers.find("timer 10 min", now)!!
        assertEquals(Answers.Kind.TIMER, a.kind)
        assertEquals(600, a.seconds)
        assertEquals(5400, Answers.find("1h30m timer", now)!!.seconds)
    }

    @Test fun dates() {
        Answers.find("days until christmas", now)!!.text.let { assertTrue(it, it.startsWith("22 days until Christmas · Fri 25 Dec")) }
        assertEquals("1", Answers.find("days until friday", now)!!.copy)
        Answers.find("days since 1 jan", now)!!.text.let { assertTrue(it, it.startsWith("336 days since")) }
        Answers.find("90 days from now", now)!!.text.let { assertTrue(it, it.startsWith("90 days from now: Wed 3 Mar 2027")) }
        Answers.find("what day is 25 dec", now)!!.text.let { assertTrue(it, it.startsWith("25 dec is a Friday")) }
    }

    @Test fun clocks() {
        assertEquals("Asia/Tokyo", Answers.zoneFor("tokyo")!!.id)
        assertEquals("America/New_York", Answers.zoneFor("new york")!!.id)
        assertEquals("Europe/London", Answers.zoneFor("uk")!!.id)
        val was = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val a = Answers.clock("time in tokyo", now, h24 = true)!!
            assertTrue(a.text, a.text.startsWith("19:00 in Tokyo"))
            assertTrue(a.text, a.text.endsWith("(+9 hr)"))
        } finally { TimeZone.setDefault(was) }
    }

    @Test fun chance() {
        val r = java.util.Random(1)
        assertTrue(Answers.find("flip a coin", now, random = r)!!.text in setOf("Heads", "Tails"))
        val v = Answers.find("roll a d20", now, random = r)!!.text.toInt()
        assertTrue(v in 1..20)
        val p = Answers.find("pick a number 1 to 50", now, random = r)!!.text.toInt()
        assertTrue(p in 1..50)
    }

    @Test fun inANote() {
        assertEquals("21.11 °C", Answers.inLine("70f to c", now))
        assertEquals("356 °F", Answers.inLine("Oven at 180c to f", now))
        assertEquals("8.05 km", Answers.inLine("Run 5 mi in km", now))
        assertEquals("20", Answers.inLine("25% of 80", now))
        assertEquals("144", Answers.inLine("12 squared", now))
        assertEquals("22 days", Answers.inLine("days until christmas", now))
        assertEquals("60 (saves 20)", Answers.inLine("25% off 80", now))
        // Only after an "=": a lone unit, plain sums.
        assertNull(Answers.inLine("Ran 5 mi", now))
        assertEquals("8.05 km", Answers.inLine("Ran 5 mi", now, loose = true))
        // Already answered, or just words and numbers.
        assertNull(Answers.inLine("70f to c = 21.11 °C", now))
        assertNull(Answers.inLine("Meet at 3-4", now))
        assertNull(Answers.inLine("Room 12", now))
        assertNull(Answers.inLine("Buy milk", now))
        assertNull(Answers.inLine("Page 2", now, loose = true))
        assertNull(Answers.inLine("1/2 cup", now))
        assertNull(Answers.inLine("1/2 cup", now, loose = true))
    }

    @Test fun wordsAreJustWords() {
        assertNull(Answers.find("groceries", now))
        assertNull(Answers.find("trip ideas", now))
        assertNull(Answers.find("-5", now))
        assertNull(Answers.find("12/3", now))
        assertNull(Answers.find("bed time", now))
        assertNull(Answers.find("room 12", now))
        assertNull(Answers.find("5 m", now))
    }
}
