package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalcTest {
    @Test fun linesWorkThemselvesOut() {
        assertEquals("20.50", Calc.answer("12.50 + 8 "))
        assertEquals("20.50", Calc.answer("Dinner 12.50 + 8"))
        assertEquals("12", Calc.answer("3 x 4"))
        assertEquals("14", Calc.answer("2 + 3 × 4"))
        assertEquals("20", Calc.answer("(2 + 3) * 4"))
        assertEquals("$25", Calc.answer("split $100 / 4"))
        assertEquals("$8.25", Calc.answer("$33 / 4"))
        assertEquals("15", Calc.answer("20% * 75"))
        assertEquals("3.33333333333", Calc.answer("10 / 3"))
    }

    @Test fun wordsAreNotSums() {
        assertNull(Calc.answer("Bring a jacket"))
        assertNull(Calc.answer("-5"))
        assertNull(Calc.answer("room 12"))
        assertNull(Calc.answer("8 / 0"))
    }

    @Test fun pricesAddUp() {
        assertEquals("$12.75", Calc.total(listOf("Bread $3.50", "Milk $2.25", "Cheese $7", "Eggs"))!!.first)
        assertEquals("10.50", Calc.total(listOf("Tea 4.00", "Jam 6.50"))!!.first)
        assertNull(Calc.total(listOf("Bread $3.50", "Milk")))
    }
}
