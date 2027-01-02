package com.lifeops.briefing.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarPanTest {
    private fun day(travelled: Float, velocity: Float = 0f) = settleColumns(travelled, velocity, unit = 1, shown = 1)
    private fun three(travelled: Float, velocity: Float = 0f) = settleColumns(travelled, velocity, unit = 1, shown = 3)
    private fun week(travelled: Float, velocity: Float = 0f) = settleColumns(travelled, velocity, unit = 7, shown = 7)

    @Test
    fun `day view turns after a sixth of the screen, one day a flick`() {
        assertEquals(0, day(0.1f))
        assertEquals(1, day(0.2f))
        assertEquals(-1, day(-0.2f))
        assertEquals(1, day(0.1f, velocity = 10f))
        assertEquals(1, day(0.9f, velocity = 10f))
    }

    @Test
    fun `several days settle on the nearest, and a fling carries further`() {
        assertEquals(0, three(0.4f))
        assertEquals(1, three(0.6f))
        // The day already dragged, and at most a screenful more.
        assertEquals(-4, three(-1f, velocity = -30f))
    }

    @Test
    fun `week view always moves whole weeks`() {
        assertEquals(0, week(1f))
        assertEquals(7, week(2f))
        assertEquals(-7, week(-2f))
        assertEquals(7, week(2f, velocity = 100f))
        assertEquals(-7, week(0f, velocity = -20f))
    }
}
