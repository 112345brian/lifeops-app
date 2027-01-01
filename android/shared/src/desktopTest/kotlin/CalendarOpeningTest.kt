package com.lifeops.briefing.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarOpeningTest {
    private fun at(hour: Int) = hour * 60

    @Test
    fun `opens near now when a block is on screen from there`() {
        assertEquals(at(9), openingMinute(at(10), listOf(at(11) to at(12)), at(9)))
    }

    @Test
    fun `opens at the blocks when all of them are above the screen`() {
        assertEquals(at(9) - 30, openingMinute(at(21), listOf(at(13) to at(14), at(9) to at(10)), at(8)))
    }

    @Test
    fun `opens at the first block when all of them are far below`() {
        assertEquals(at(13) - 30, openingMinute(at(1), listOf(at(13) to at(14)), at(8)))
    }

    @Test
    fun `an empty day opens at now in working hours and at their start outside them`() {
        assertEquals(at(13), openingMinute(at(14), emptyList(), at(9)))
        assertEquals(at(9) - 30, openingMinute(at(23), emptyList(), at(9)))
        assertEquals(at(8) - 30, openingMinute(at(2), emptyList(), null))
    }
}
