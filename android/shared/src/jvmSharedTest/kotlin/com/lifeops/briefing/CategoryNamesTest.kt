package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Test

class CategoryNamesTest {
    @Test
    fun `keeps the comma form for ordinary names`() {
        assertEquals(listOf("Shopping", "Eating Out"), parseCategoryNames(" Shopping, Eating Out ,,"))
        assertEquals("Shopping,Eating Out", formatCategoryNames(listOf("Shopping", "Eating Out")))
        assertEquals(emptyList<String>(), parseCategoryNames("  "))
        assertEquals("", formatCategoryNames(emptyList()))
    }

    @Test
    fun `round-trips names containing commas`() {
        for (names in listOf(listOf("Gifts, cards"), listOf("Fun", "Gifts, cards"))) {
            assertEquals(names, parseCategoryNames(formatCategoryNames(names)))
        }
    }
}
