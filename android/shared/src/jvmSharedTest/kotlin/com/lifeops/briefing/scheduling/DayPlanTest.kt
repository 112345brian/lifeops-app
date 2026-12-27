package com.lifeops.briefing.scheduling

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant

class DayPlanTest {
    private fun at(time: String) = Instant.parse("2026-12-26T$time:00Z")
    @Test
    fun `nothing is placed before it can start`() {
        val later = task("later", 60).copy(earliest = at("10:00"))
        val plan = dayPlan(listOf(later, task("now", 180)), window, at("08:00"))
        assertEquals(listOf("now" to TimeSpan(at("09:00"), at("10:00")), "later" to TimeSpan(at("10:00"), at("11:00")),
            "now" to TimeSpan(at("11:00"), at("12:00"))), plan)
    }

    private fun task(id: String, minutes: Long) = Due(id, Duration.ofMinutes(minutes), at("23:00"))
    private val window = TimeSpan(at("09:00"), at("12:00"))

    @Test
    fun `fills in order, taking part of a long task`() {
        assertEquals(
            listOf("a" to TimeSpan(at("09:00"), at("10:00")), "b" to TimeSpan(at("10:00"), at("12:00"))),
            dayPlan(listOf(task("a", 60), task("b", 600), task("c", 30)), window, at("08:00")),
        )
    }

    @Test
    fun `starts from now and skips slivers`() {
        assertEquals(
            listOf("b" to TimeSpan(at("11:50"), at("12:00"))),
            dayPlan(listOf(task("a", 60), task("b", 10)), window, at("11:50")),
        )
        assertEquals(emptyList<Pair<String, TimeSpan>>(), dayPlan(listOf(task("a", 60)), window, at("13:00")))
    }
}
