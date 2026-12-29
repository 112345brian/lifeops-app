package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TonightNoticeTest {
    private val shown = Tonight(listOf(PlannedCost("e:a", "Concert", 120, "Fun", LocalDate.of(2027, 1, 10), 20 * 60)))

    @Test
    fun noAmountUnlessAskedForAndNeverOnTheLockedScreen() {
        val quiet = tonightText(shown, amount = false)
        assertEquals("Budget for tonight", quiet.title)
        assertFalse("120" in quiet.title + quiet.body + quiet.lockedTitle)
        val loud = tonightText(shown, amount = true)
        assertTrue("\$120" in loud.title)
        assertFalse("120" in loud.lockedTitle)
    }

    @Test
    fun aOneCellWidgetGetsNoStrip() {
        assertTrue(tonightStripFits(250f, 180f))
        assertFalse(tonightStripFits(100f, 100f))
        assertFalse(tonightStripFits(250f, 60f))
    }
}
