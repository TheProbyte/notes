package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class CapsuleTest {
    private val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 5, 15, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    @Test fun keptInTheNote() {
        val n = Note(title = "To me, later")
        n.locked = true; n.opensAt = now + 86_400_000L; n.capsuleLocked = true
        val back = Note.fromJson(n.toJson())
        assertEquals(n.opensAt, back.opensAt)
        assertTrue(back.capsuleLocked)
        assertTrue(back.locked)
        // An ordinary note writes nothing about capsules.
        assertFalse(Note(title = "Plain").toJson().has("opens"))
    }

    @Test fun closedThenReady() {
        val n = Note().apply { opensAt = now + 2 * 86_400_000L }
        assertTrue(Capsule.closed(n, now))
        assertFalse(Capsule.ready(n, now))
        assertEquals("2 days to go", Capsule.left(n, now))
        assertTrue(Capsule.ready(n, n.opensAt + 1))
    }

    @Test fun choicesOpenAtNineOnTheDay() {
        val c = Capsule.choices(now)
        assertEquals(listOf("In a month", "In 6 months", "In a year", "In 5 years", "In 10 years"), c.map { it.first })
        val year = Calendar.getInstance().apply { timeInMillis = c[2].second }
        assertEquals(2027, year.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, year.get(Calendar.MONTH))
        assertEquals(5, year.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, year.get(Calendar.HOUR_OF_DAY))
    }
}
