package com.lifeops.briefing.tasks

import com.lifeops.briefing.PlatformTest
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.doneDays
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.TaskView
import com.lifeops.briefing.views.PartTaskViews
import com.lifeops.briefing.views.SavedView
import com.lifeops.briefing.views.TaskFilter
import com.lifeops.briefing.sync.decodeTask
import com.lifeops.briefing.sync.encode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class RoutineTasksTest : PlatformTest() {
    private val zone = ZoneOffset.UTC
    private fun day(n: Int) = LocalDate.of(2027, 1, n)
    private fun at(n: Int) = day(n).atTime(12, 0).toInstant(zone).toEpochMilli()
    private val gym = routineTask(
        RoutineSettings("gym", constraints = """{"floor":3}"""), "Gym", 4, 7,
        doneDays = setOf(day(1), day(2)), skipDays = setOf(day(3)), today = day(4), zone = zone,
    )

    @Test fun `it keeps its settings and history through sync`() {
        val back = decodeTask(gym.encode())!!
        assertEquals(gym, back)
        assertEquals("""{"floor":3}""", back.routine!!.constraints)
        assertEquals(setOf(day(1), day(2)), back.doneDays())
        assertEquals(setOf(day(3)), back.skippedDays())
    }

    @Test fun `finishing it opens the next one, still that routine`() {
        val after = completedWithRepeat(listOf(gym), gym.id, true, at(4), zone)
        val next = routineTaskOf(after, "gym")!!
        assertEquals("routine:gym~1", next.id)
        assertEquals(setOf(day(1), day(2), day(4)), next.doneDays())
    }

    @Test fun `a once-a-period one opens when the period is up`() {
        val partner = routineTask(
            RoutineSettings("partner", anchor = "since_last"), "Partner", 1, 7,
            doneDays = setOf(day(2)), today = day(4), zone = zone,
        )
        assertEquals(day(9).atStartOfDay(zone).toInstant().toEpochMilli(), partner.earliestStartEpochMillis)
        assertEquals(1, Recurrence.parse(partner.recurrenceJson)!!.times)
    }

    @Test fun `unreadable settings are no routine`() {
        for (json in listOf(null, "", "{}", """{"id":" "}""", "nonsense")) assertNull(RoutineSettings.parse(json))
    }

    @Test fun `a switched-off routine's task is in no view and has nothing left to plan`() {
        val off = gym.copy(routineJson = gym.routine!!.copy(off = true).toJson(), noOwnWork = false)
        val views = PartTaskViews(DefaultPartRules)
        fun shown(task: SyncTask) = views
            .apply(SavedView("all", "All", TaskFilter()), listOf(task), Instant.ofEpochMilli(at(4)), zone)
            .flatMap { it.tasks }
        assertEquals(listOf(gym), shown(gym))
        assertEquals(emptyList<SyncTask>(), shown(off))
        assertEquals(false, TaskView.All.holds(off))
        assertEquals(0L, off.remainingDurationMillis)
    }
}
