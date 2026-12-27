package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialOverdueTest {
    @Test
    fun defaultCadenceIsOnceAWeek() {
        for (routine in listOf(partnerRoutine(), friendsRoutine())) {
            assertEquals(1, routine.times)
            assertEquals(7, routine.perDays)
            assertEquals(Anchor.SINCE_LAST, routine.anchor)
        }
        assertEquals("partner", partnerRoutine().id)
        assertEquals("friends", friendsRoutine().id)
    }

    @Test
    fun overdueFromTheRoutinesDay() {
        assertFalse(socialOverdue(6, null, partnerRoutine()))
        assertTrue(socialOverdue(7, null, partnerRoutine()))
    }

    @Test
    fun followsAChangedCadence() {
        val fortnightly = friendsRoutine().copy(perDays = 14)
        assertFalse(socialOverdue(13, null, fortnightly))
        assertTrue(socialOverdue(14, null, fortnightly))
        assertTrue(socialOverdue(3, null, friendsRoutine().copy(perDays = 3)))
    }

    @Test
    fun aPlanMeansNotOverdue() {
        assertFalse(socialOverdue(30, 2, partnerRoutine()))
        assertFalse(socialOverdue(30, 0, partnerRoutine()))
    }
}
