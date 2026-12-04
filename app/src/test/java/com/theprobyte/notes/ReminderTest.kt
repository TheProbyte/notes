package com.theprobyte.notes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** Putting a reminder off from its notification; how reminders come round and how that's said. */
class ReminderTest {
    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int = 0): Long =
        Calendar.getInstance().apply { set(y, m, d, h, min, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    private fun cal(t: Long) = Calendar.getInstance().apply { timeInMillis = t }
    private val MON = 1; private val WED = 4; private val FRI = 16

    @Test fun weekdaysComeRoundOnTheirDays() {
        // Thursday 3 December 2026, 7:00; on Mon, Wed and Fri.
        val thu = at(2026, Calendar.DECEMBER, 3, 7)
        val days = MON or WED or FRI
        val fri = cal(Repeat.next(thu, Repeat.WEEKLY, thu + 1000, 1, days))
        assertEquals(4, fri.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, fri.get(Calendar.HOUR_OF_DAY))
        val mon = cal(Repeat.next(thu, Repeat.WEEKLY, fri.timeInMillis + 1000, 1, days))
        assertEquals(7, mon.get(Calendar.DAY_OF_MONTH))
        val wed = cal(Repeat.next(thu, Repeat.WEEKLY, mon.timeInMillis + 1000, 1, days))
        assertEquals(9, wed.get(Calendar.DAY_OF_MONTH))
        // A long time after: still on one of its days, at its time, and soon.
        val later = at(2027, Calendar.MARCH, 17, 12)
        val n = cal(Repeat.next(thu, Repeat.WEEKLY, later, 1, days))
        assertTrue(n.timeInMillis > later && n.timeInMillis - later <= 3 * 86_400_000L)
        assertTrue(Repeat.bit(n) and days != 0)
        assertEquals(7, n.get(Calendar.HOUR_OF_DAY))
    }

    @Test fun everyOtherWeekSkipsAWeek() {
        // Monday 7 December 2026, every 2 weeks on Mon and Fri.
        val mon = at(2026, Calendar.DECEMBER, 7, 9)
        val days = MON or FRI
        val a = cal(Repeat.next(mon, Repeat.WEEKLY, mon + 1000, 2, days))
        assertEquals(11, a.get(Calendar.DAY_OF_MONTH))
        val b = cal(Repeat.next(mon, Repeat.WEEKLY, a.timeInMillis + 1000, 2, days))
        assertEquals(21, b.get(Calendar.DAY_OF_MONTH))
        // Plain weekly, every 3 weeks.
        val c = cal(Repeat.next(mon, Repeat.WEEKLY, mon + 1000, 3))
        assertEquals(28, c.get(Calendar.DAY_OF_MONTH))
    }

    @Test fun everyFewDays() {
        val start = at(2026, Calendar.DECEMBER, 1, 8)
        val n = cal(Repeat.next(start, Repeat.DAILY, at(2026, Calendar.DECEMBER, 5, 9), 3))
        assertEquals(7, n.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, n.get(Calendar.HOUR_OF_DAY))
        // Every 1 is the same as before.
        assertEquals(Repeat.next(start, Repeat.DAILY, start + 5000), Repeat.next(start, Repeat.DAILY, start + 5000, 1, 0))
    }

    @Test fun alignedToAChosenDay() {
        val thu = at(2026, Calendar.DECEMBER, 3, 7)
        assertEquals(4, cal(Repeat.align(thu, Repeat.WEEKLY, MON or FRI)).get(Calendar.DAY_OF_MONTH))
        assertEquals(thu, Repeat.align(thu, Repeat.WEEKLY, 0))
        assertEquals(thu, Repeat.align(thu, Repeat.DAILY, MON))
    }

    @Test fun sayingHowItRepeats() {
        val mon = at(2026, Calendar.DECEMBER, 7, 7)
        assertEquals("Every Mon, Wed and Fri at 7:00 am", Reminders.repeating(mon, Repeat.WEEKLY, 1, MON or WED or FRI))
        assertEquals("Every Mon and Fri at 7:00 am", Reminders.repeating(mon, Repeat.WEEKLY, 1, MON or FRI))
        assertEquals("Every weekday at 7:00 am", Reminders.repeating(mon, Repeat.WEEKLY, 1, Repeat.WORK_DAYS))
        assertEquals("Every Mon at 7:00 am", Reminders.repeating(mon, Repeat.WEEKLY))
        assertEquals("Every 2 weeks on Mon at 7:00 am", Reminders.repeating(mon, Repeat.WEEKLY, 2))
        assertEquals("Every 3 days at 7:00 am", Reminders.repeating(mon, Repeat.DAILY, 3))
        assertEquals("Daily at 7:00 am", Reminders.repeating(mon, Repeat.DAILY))
        val now = at(2026, Calendar.DECEMBER, 7, 6)
        // As before for a plain repeat; the weekdays after the dot for chosen ones.
        assertEquals("Today, 7:00 am · weekly", Reminders.describe(mon, Repeat.WEEKLY, now))
        assertEquals("Today, 7:00 am · every Mon, Wed and Fri", Reminders.describe(mon, Repeat.WEEKLY, now, 1, MON or WED or FRI))
        assertEquals("Today, 7:00 am · every 2 weeks on Mon and Fri", Reminders.describe(mon, Repeat.WEEKLY, now, 2, MON or FRI))
        assertEquals("Today, 7:00 am · every 3 days", Reminders.describe(mon, Repeat.DAILY, now, 3))
        assertEquals("Today, 7:00 am", Reminders.describe(mon, Repeat.NONE, now))
    }

    @Test fun olderRemindersReadAsBefore() {
        val o = JSONObject("""{"id":"a","title":"t","blocks":[],"remind":1800000000000,"repeat":2}""")
        val n = Note.fromJson(o)
        assertEquals(Repeat.WEEKLY, n.repeat)
        assertEquals(1, n.repeatEvery)
        assertEquals(0, n.repeatDays)
        assertFalse(n.untick)
        // Written back just as it was.
        val back = n.toJson()
        assertFalse(back.has("every")); assertFalse(back.has("days")); assertFalse(back.has("untick"))
        // And the new ones survive.
        n.repeatEvery = 2; n.repeatDays = MON or FRI; n.untick = true
        val again = Note.fromJson(n.toJson())
        assertEquals(2, again.repeatEvery)
        assertEquals(MON or FRI, again.repeatDays)
        assertTrue(again.untick)
    }

    @Test fun tomorrowKeepsTheTimeOfDay() {
        val due = java.util.Calendar.getInstance().apply { set(2026, 11, 3, 9, 30, 0) }.timeInMillis
        val now = java.util.Calendar.getInstance().apply { set(2026, 11, 3, 22, 5, 0) }.timeInMillis
        val t = java.util.Calendar.getInstance().apply { timeInMillis = Reminders.tomorrow(due, now) }
        assertEquals(4, t.get(java.util.Calendar.DAY_OF_MONTH))
        assertEquals(9, t.get(java.util.Calendar.HOUR_OF_DAY))
        assertEquals(30, t.get(java.util.Calendar.MINUTE))
    }

    @Test fun snoozeLengths() {
        val noon = at(2026, Calendar.DECEMBER, 4, 12)
        assertEquals(noon + 30 * 60_000L, Reminders.snoozeAt(0, noon))
        assertEquals(noon + 3600_000L, Reminders.snoozeAt(1, noon))
        assertEquals(noon + 3 * 3600_000L, Reminders.snoozeAt(2, noon))
        assertEquals(at(2026, Calendar.DECEMBER, 4, 19), Reminders.snoozeAt(3, noon))
        assertEquals("This evening", Reminders.snoozeLabel(3, noon))
        // Too late for this evening: an hour instead, and the button says so.
        val late = at(2026, Calendar.DECEMBER, 4, 18, 50)
        assertEquals(late + 3600_000L, Reminders.snoozeAt(3, late))
        assertEquals("Snooze 1 hour", Reminders.snoozeLabel(3, late))
        assertEquals("Snooze 30 min", Reminders.snoozeLabel(0, noon))
    }
}
