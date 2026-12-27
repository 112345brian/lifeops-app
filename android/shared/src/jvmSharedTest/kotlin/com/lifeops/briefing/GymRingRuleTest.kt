package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Test

class GymRingRuleTest {
    @Test
    fun ringRoutineIsTheTargetInSevenDays() {
        val routine = gymRingRoutine(5)
        assertEquals("gym", routine.id)
        assertEquals(5, routine.times)
        assertEquals(7, routine.perDays)
        assertEquals(Anchor.WINDOW, routine.anchor)
        assertEquals(4, GYM_DEFAULT_TARGET)
    }

    @Test
    fun greenWhenDoneTodayOrAtTarget() {
        assertEquals("green", gymRingColorName(0, 4, todayDone = true, skipped = true))
        assertEquals("green", gymRingColorName(4, 4, todayDone = false, skipped = true))
    }

    @Test
    fun skippedBeatsBehind() {
        assertEquals(GYM_SKIPPED, gymRingColorName(0, 4, todayDone = false, skipped = true))
    }

    @Test
    fun yellowWithinTwoOfTargetElseRed() {
        assertEquals("yellow", gymRingColorName(2, 4, todayDone = false, skipped = false))
        assertEquals("red", gymRingColorName(1, 4, todayDone = false, skipped = false))
        assertEquals("yellow", gymRingColorName(0, 1, todayDone = false, skipped = false))
    }
}
