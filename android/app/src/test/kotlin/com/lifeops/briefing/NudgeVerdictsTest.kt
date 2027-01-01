package com.lifeops.briefing

import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.data.shortOfTime
import com.lifeops.briefing.scheduling.WorkHours
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class NudgeVerdictsTest {
    private val zone = ZoneOffset.UTC
    private val hours = WorkHours(Duration.ofHours(8))
    private val now = Instant.parse("2026-12-28T08:00:00Z")

    private fun task(id: String, minutes: Long, due: String, priority: Int = 0, drop: Boolean = false) = OwnedTaskEntity(
        id, id, minutes * 60_000, earliestStartEpochMillis = 0, priority = priority,
        deadlineEpochMillis = Instant.parse(due).toEpochMilli(), dropIfMissed = drop,
    )

    @Test
    fun `nudges name the tasks the list calls short, and no ignored one`() {
        // By capacity all fit; priority order pushes "soon" past its due time.
        val tasks = listOf(
            task("soon", 60, "2026-12-28T09:30:00Z"), task("important", 60, "2026-12-28T20:00:00Z", priority = 2),
            task("skip", 60, "2026-12-28T08:30:00Z", drop = true),
        )
        val short = ownedFits(tasks, hours, now, zone).filterValues { it.short }.keys
        assertEquals(setOf("soon"), short)
        val named = shortOfTime(emptyList(), LocalDateTime.parse("2026-12-28T08:00"), hours, zone, owned = tasks)
        assertEquals(short.toList(), named.map { it.title })
    }
}
