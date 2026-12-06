package com.theprobyte.notes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** Reminders made as reminders: when they first come round, how often they're said to, and that they're kept as one. */
class QuickReminderTest {
    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int = 0): Long =
        Calendar.getInstance().apply { set(y, m, d, h, min, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    private fun cal(t: Long) = Calendar.getInstance().apply { timeInMillis = t }

    @Test fun everyDayIsTodayIfItsStillAhead() {
        // Sunday 6 December 2026.
        val morning = at(2026, Calendar.DECEMBER, 6, 7)
        assertEquals(at(2026, Calendar.DECEMBER, 6, 8), QuickReminder.firstRepeat(QuickReminder.DAILY, 8 * 60, morning))
        val noon = at(2026, Calendar.DECEMBER, 6, 12)
        assertEquals(at(2026, Calendar.DECEMBER, 7, 8), QuickReminder.firstRepeat(QuickReminder.DAILY, 8 * 60, noon))
    }

    @Test fun weekdaysSkipTheWeekend() {
        // Saturday 5 December 2026 at noon: the next weekday is Monday the 7th.
        val sat = at(2026, Calendar.DECEMBER, 5, 12)
        val t = cal(QuickReminder.firstRepeat(QuickReminder.WEEKDAYS, 8 * 60, sat))
        assertEquals(7, t.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, t.get(Calendar.HOUR_OF_DAY))
    }

    @Test fun aWeeklyDayIsTheNextOne() {
        val sun = at(2026, Calendar.DECEMBER, 6, 22)
        assertEquals(at(2026, Calendar.DECEMBER, 8, 21), QuickReminder.onDay(sun, Calendar.TUESDAY, 21 * 60))
        // Sunday's has gone by tonight: a week on.
        assertEquals(at(2026, Calendar.DECEMBER, 13, 21), QuickReminder.onDay(sun, Calendar.SUNDAY, 21 * 60))
        assertEquals(at(2026, Calendar.DECEMBER, 6, 23), QuickReminder.onDay(sun, Calendar.SUNDAY, 23 * 60))
    }

    @Test fun howOftenIsReadBack() {
        val now = at(2026, Calendar.DECEMBER, 6, 7)
        for (often in listOf(QuickReminder.ONCE, QuickReminder.DAILY, QuickReminder.WEEKDAYS, QuickReminder.WEEKLY)) {
            val n = Note(title = "Bins out")
            QuickReminder.put(n, often, if (often == QuickReminder.ONCE) now + 3_600_000L else QuickReminder.firstRepeat(often, 8 * 60, now))
            assertEquals(often, QuickReminder.oftenOf(n))
        }
        // Every 2 weeks is more than the quick sheet says: it leaves it to the whole sheet.
        val n = Note(title = "Bins out", remindAt = now, repeat = Repeat.WEEKLY).apply { repeatEvery = 2 }
        assertEquals(-1, QuickReminder.oftenOf(n))
    }

    @Test fun keptAsAReminder() {
        val n = Note(title = "Take vitamins").apply { isReminder = true }
        assertTrue(Note.fromJson(JSONObject(n.toJson().toString())).isReminder)
        assertFalse(Note.fromJson(JSONObject(Note(title = "Shopping").toJson().toString())).isReminder)
        assertFalse(Note(title = "Shopping").toJson().has("reminder"))
    }
}
