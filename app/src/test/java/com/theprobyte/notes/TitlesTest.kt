package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitlesTest {
    @Test fun fromTheFirstSentence() {
        assertEquals("Call the bank about the card", Titles.fromWords("need to call the bank about the card. then lunch"))
        assertEquals("Shopping", Titles.fromWords("Shopping: milk, eggs"))
        assertEquals("Ideas for the garden", Titles.fromWords("\n\n  so ideas for the garden\nmore here"))
        assertEquals("Book the dentist", Titles.fromWords("Remember to book the dentist!"))
    }

    @Test fun longLinesAreCutWhereTheyReadWell() {
        // 6 words at most, and not ending on "the" or "to".
        assertEquals("Pick up the parcel", Titles.fromWords("Pick up the parcel from the post office before 5"))
        assertEquals("Lots of little things", Titles.fromWords("Lots of little things to sort out this week"))
    }

    @Test fun markdownAndLinks() {
        assertEquals("Trip plan", Titles.fromWords("## Trip plan"))
        assertEquals("Milk", Titles.fromWords("- milk"))
        assertEquals("theatlantic.com", Titles.fromWords("https://www.theatlantic.com/long-read"))
        assertNull(Titles.fromWords("  \n \n"))
    }

    @Test fun fromAList() {
        assertEquals("Milk", Titles.fromItems(listOf("milk")))
        assertEquals("Milk and eggs", Titles.fromItems(listOf("Milk", "Eggs")))
        assertEquals("Milk, eggs and bread", Titles.fromItems(listOf("Milk", "Eggs", "Bread")))
        assertEquals("Milk, eggs and 4 more", Titles.fromItems(listOf("Milk", "Eggs", "Bread", "Tea", "", "Rice", "Oats")))
        assertNull(Titles.fromItems(listOf("", " ")))
    }

    @Test fun aNoteWithNoWords() {
        val n = Note(isList = false)
        n.blocks = arrayListOf(Block.text("so the river walk was lovely. more later"))
        assertEquals("The river walk was lovely", Titles.guess(n))
        n.blocks = arrayListOf(Block.text(""), Block.list(listOf(Item(text = "Tent"), Item(text = "Stove"))))
        assertEquals("Tent and stove", Titles.guess(n))
    }
}
