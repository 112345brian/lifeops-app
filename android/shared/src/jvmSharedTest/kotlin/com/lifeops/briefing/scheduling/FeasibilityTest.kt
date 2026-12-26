package com.lifeops.briefing.scheduling

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class FeasibilityTest {
    private val now = Instant.parse("2026-12-26T12:00:00Z")
    private fun due(id: String, hours: Long, at: String) = Due(id, Duration.ofHours(hours), Instant.parse(at))
    private fun run(vararg tasks: Due) = fits(tasks.toList(), now, Duration.ofHours(3), ZoneOffset.UTC)

    @Test
    fun `counts earlier work against a later deadline`() {
        val result = run(due("later", 4, "2026-12-28T00:00:00Z"), due("soon", 3, "2026-12-27T00:00:00Z"))
        assertEquals(Duration.ZERO, result.getValue("soon").spare)
        assertTrue(result.getValue("soon").tight)
        // Two days of 3 h minus 7 h of work.
        assertEquals(Duration.ofHours(-1), result.getValue("later").spare)
        assertTrue(result.getValue("later").short)
    }

    @Test
    fun `today only offers the time that is left`() {
        assertEquals(Duration.ZERO, run(due("a", 1, "2026-12-26T13:00:00Z")).getValue("a").spare)
    }

    @Test
    fun `plenty of time is neither short nor tight`() {
        val fit = run(due("a", 2, "2027-01-05T00:00:00Z")).getValue("a")
        assertFalse(fit.short)
        assertFalse(fit.tight)
    }

    @Test
    fun `a passed deadline is overdue`() {
        assertTrue(run(due("a", 1, "2026-12-25T00:00:00Z")).getValue("a").overdue)
        assertTrue(run().isEmpty())
    }
}
