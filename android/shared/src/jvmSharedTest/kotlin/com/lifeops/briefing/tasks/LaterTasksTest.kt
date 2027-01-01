package com.lifeops.briefing.tasks

import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.laterTasks
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class LaterTasksTest {
    private val now = Instant.parse("2027-01-04T09:00:00Z")

    private fun task(id: String, due: String? = null) = SyncTask(
        id = id, title = id, estimatedDurationMillis = 3_600_000, earliestStartEpochMillis = 0,
        deadlineEpochMillis = due?.let { Instant.parse(it).toEpochMilli() },
    )

    @Test fun `today is what is planned, due or overdue, and the list itself keeps everything`() {
        val tasks = listOf(
            task("overdue", "2027-01-01T12:00:00Z"), task("today", "2027-01-04T20:00:00Z"),
            task("midnight", "2027-01-05T00:00:00Z"), task("planned", "2027-01-20T12:00:00Z"),
            task("next week", "2027-01-11T12:00:00Z"), task("someday"),
        )
        val theirs = NextTasksState(listOf(
            NextTask("7", "at ten", "2027-01-04T10:00:00"), NextTask("8", "tomorrow", "2027-01-05T10:00:00"),
            NextTask("9", "no time", null), NextTask("10", "garbled", "soon"),
        ))
        val all = todayTasks(theirs, tasks, WorkHours(Duration.ofHours(3)), now, ZoneOffset.UTC)
        assertEquals(10, all.tasks.size)
        assertEquals(
            setOf("next week", "someday", "8", "9", "10"),
            laterTasks(all, tasks, setOf("planned"), now, ZoneOffset.UTC),
        )
        assertEquals(emptySet<String>(), laterTasks(NextTasksState(emptyList()), tasks, emptySet(), now, ZoneOffset.UTC))
    }
}
