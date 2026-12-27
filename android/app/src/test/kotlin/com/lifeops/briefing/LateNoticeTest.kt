package com.lifeops.briefing

import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.scheduling.WorkHours
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

// The tasks' logs are org.json, which only Robolectric provides here.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LateNoticeTest {
    private val now = Instant.parse("2027-01-04T08:00:00Z")

    private fun task(id: String, hours: Long, dueInHours: Long) = OwnedTaskEntity(
        id, id, hours * 3_600_000, 0, 0, now.plus(Duration.ofHours(dueInHours)).toEpochMilli(),
        0, false, false, 900_000, "[]", "[]", null, null, null, null,
    )

    private fun news(tasks: List<OwnedTaskEntity>, announced: Set<String>) =
        lateNews(tasks, ownedFits(tasks, WorkHours(Duration.ofHours(3)), now, ZoneOffset.UTC), announced)

    @Test
    fun `a task that became short is announced once per deadline`() {
        val essay = task("Essay", 10, 24)
        val first = news(listOf(essay, task("Fine", 1, 240)), emptySet())
        assertEquals(1, first.lines.size)
        assertTrue(first.lines.single().startsWith("Essay, "))
        assertTrue(news(listOf(essay), first.announced).lines.isEmpty())
        // Enough time again, then short again: still not repeated.
        val fits = news(listOf(essay.copy(estimatedDurationMillis = 60_000)), first.announced)
        assertTrue(news(listOf(essay), fits.announced).lines.isEmpty())
        // A new deadline is a new matter.
        assertEquals(1, news(listOf(task("Essay", 10, 25)), first.announced).lines.size)
    }

    @Test
    fun `finished and deleted tasks are forgotten, overdue ones are left to other alerts`() {
        val essay = task("Essay", 10, 24)
        val first = news(listOf(essay), emptySet())
        assertTrue(news(listOf(essay.copy(completed = true, completedDurationMillis = essay.estimatedDurationMillis)), first.announced).announced.isEmpty())
        assertTrue(news(emptyList(), first.announced).announced.isEmpty())
        assertTrue(news(listOf(task("Old", 1, -5)), emptySet()).lines.isEmpty())
    }
}
