package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words and figures of the single-stat tiles. */
class WidgetStatTileTest {
    @Test fun hoursDropAZeroDecimal() {
        assertEquals("4h", formatHours(4.0))
        assertEquals("0h", formatHours(0.0))
        assertEquals("6.5h", formatHours(6.5))
        assertEquals("7h", formatHours(6.98))
    }

    @Test fun statusSaysNothingWhenAllIsWell() {
        assertEquals("", sleepStatPresentation(420).status)
        assertEquals("LOW", sleepStatPresentation(200).status)
        assertEquals("", courseworkStatPresentation(4.0, "ok").status)
        assertEquals("HEAVY", courseworkStatPresentation(20.0, "risk").status)
    }

    @Test fun moneyAgeIsSplitFromTheNameAndStaleFromTwoHours() {
        assertNull(agedLabel("YNAB").age)
        val fresh = agedLabel("YNAB \u00b7 1H")
        assertEquals("YNAB", fresh.name)
        assertEquals("1h old", fresh.age)
        assertFalse(fresh.stale)
        assertTrue(agedLabel("TODAY \u00b7 2H").stale)
        assertTrue(agedLabel("TODAY \u00b7 3D").stale)
        assertFalse(agedLabel("TODAY \u00b7 59M").stale)
        // A category name with its own dot keeps it.
        assertEquals("FUN \u00b7 GAMES", agedLabel("FUN \u00b7 GAMES \u00b7 5M").name)
    }

    @Test fun combinedSocialSpellsOutBothRelationships() {
        val items = listOf(
            SocialItem("", "PARTNER", SocialMetric(8, null, SocialCadence().partner)),
            SocialItem("", "FRIENDS", SocialMetric(2, 3, SocialCadence().friends)),
        )
        val both = socialStatPresentation(items, compact = false)!!
        assertEquals("PARTNER", both.label)
        assertEquals("8d", both.value)
        assertEquals("AGO", both.status)
        assertEquals("Friends 3d next", both.secondary)
        assertNull(socialStatPresentation(items, compact = true)!!.secondary)
        assertNull(socialStatPresentation(items.take(1), compact = false)!!.secondary)
        assertNull(socialStatPresentation(emptyList(), compact = false))
    }
}
