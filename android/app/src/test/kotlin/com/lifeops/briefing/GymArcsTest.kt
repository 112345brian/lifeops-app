package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Test

class GymArcsTest {
    @Test
    fun `one arc per session, filled for those done`() {
        val arcs = gymArcs(0.5f, 4)
        assertEquals(listOf(true, true, false, false), arcs.map { it.filled })
    }

    @Test
    fun `a target of one or past ten stays a plain ring`() {
        assertEquals(1, gymArcs(0f, 1).size)
        assertEquals(2, gymArcs(0.5f, 20).size)
    }
}
