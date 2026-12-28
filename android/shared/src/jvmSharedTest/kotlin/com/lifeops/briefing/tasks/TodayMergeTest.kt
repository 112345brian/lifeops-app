package com.lifeops.briefing.tasks

import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class TodayMergeTest {
    private val now = Instant.parse("2027-01-04T09:00:00Z")
    private val hours = WorkHours(Duration.ofHours(3))
    private val theirs = NextTasksState(listOf(NextTask("7", "Theirs", null), NextTask("8", "Other", null)))

    private fun copy(of: String, done: Boolean = false, id: String = "flowsavvy:$of", from: Long = 0) = SyncTask(
        id = id, title = "Mine", estimatedDurationMillis = 3_600_000, earliestStartEpochMillis = from,
        completed = done, sourceProvider = if (id.contains('~')) null else FLOWSAVVY_SOURCE,
        sourceId = if (id.contains('~')) null else of,
    )

    private fun ids(vararg tasks: SyncTask) =
        todayTasks(theirs, tasks.toList(), hours, now, ZoneOffset.UTC).tasks.map { it.id }

    @Test fun `a copy takes the place of the FlowSavvy task`() {
        assertEquals(listOf("flowsavvy:7", "8"), ids(copy("7")))
    }

    @Test fun `a copy that is done hides the FlowSavvy task`() {
        assertEquals(listOf("8"), ids(copy("7", done = true)))
    }

    @Test fun `a copy that cannot start yet hides it too`() {
        assertEquals(listOf("8"), ids(copy("7", from = now.toEpochMilli() + 1000)))
    }

    @Test fun `a repeat made from a copy stands for the original`() {
        assertEquals(listOf("7", "8").drop(1) + "flowsavvy:7~1", ids(copy("7", id = "flowsavvy:7~1")))
    }

    @Test fun `with no tasks of our own the list is FlowSavvy's`() {
        assertEquals(listOf("7", "8"), ids())
    }
}
