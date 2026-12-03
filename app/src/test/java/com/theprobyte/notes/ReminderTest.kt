package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Test

/** Putting a reminder off from its notification. */
class ReminderTest {
    @Test fun tomorrowKeepsTheTimeOfDay() {
        val due = java.util.Calendar.getInstance().apply { set(2026, 11, 3, 9, 30, 0) }.timeInMillis
        val now = java.util.Calendar.getInstance().apply { set(2026, 11, 3, 22, 5, 0) }.timeInMillis
        val t = java.util.Calendar.getInstance().apply { timeInMillis = Reminders.tomorrow(due, now) }
        assertEquals(4, t.get(java.util.Calendar.DAY_OF_MONTH))
        assertEquals(9, t.get(java.util.Calendar.HOUR_OF_DAY))
        assertEquals(30, t.get(java.util.Calendar.MINUTE))
    }
}
