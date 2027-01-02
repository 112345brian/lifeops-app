@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.RoutineSettings
import com.lifeops.briefing.tasks.SKIP_DAY
import com.lifeops.briefing.tasks.marked
import com.lifeops.briefing.tasks.routine
import com.lifeops.briefing.tasks.routineTask
import com.lifeops.briefing.tasks.skippedDays
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.setAside
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class RepeatsTest {
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now(zone)
    private val now: Instant = today.atTime(12, 0).atZone(zone).toInstant()

    private fun routine(id: String, title: String, off: Boolean = false, done: Set<LocalDate> = emptySet()) =
        routineTask(RoutineSettings(id, off = off), title, 4, 7, done, today = today, zone = zone)

    @Test
    fun `one row per series, the unfinished one, switched off last`() {
        val gym = routine("gym", "Gym")
        val old = routine("meal", "Meal prep").copy(completed = true)
        val next = old.copy(id = old.id + "~1", completed = false)
        val off = routine("abs", "Abs", off = true)
        val plain = SyncTask("local:1", "Laundry", 60_000, earliestStartEpochMillis = 0)
        assertEquals(listOf(gym.id, next.id, off.id), repeatRows(listOf(off, old, next, gym, plain)).map { it.id })
        assertTrue(repeatRows(listOf(old)).isEmpty())
    }

    @Test
    fun `progress counts the days done in the period, today included`() {
        val done = setOf(today, today.minusDays(2), today.minusDays(6), today.minusDays(7))
        assertEquals("3 of 4 in 7 days", repeatProgress(routine("gym", "Gym", done = done), today))
        val fixed = SyncTask("local:1", "Bins", 60_000, earliestStartEpochMillis = 0,
            recurrenceJson = Recurrence(7, Recurrence.Unit.DAY).toJson())
        assertNull(repeatProgress(fixed, today))
    }

    @Test
    fun `a skipped or switched-off repeat is set aside until that ends`() {
        val gym = routine("gym", "Gym")
        assertFalse(gym.setAside(today))
        val skipped = gym.marked(today, SKIP_DAY)
        assertTrue(skipped.setAside(today))
        assertFalse(skipped.setAside(today.plusDays(1)))
        assertFalse(skipped.marked(today, "").setAside(today))
        assertTrue(routine("abs", "Abs", off = true).setAside(today))
    }

    @Test
    fun `a day is skipped and unskipped, and a routine switched on, from Repeats`() = runComposeUiTest {
        var tasks by mutableStateOf(listOf(routine("gym", "Gym"), routine("abs", "Abs", off = true)))
        val commands = object : TaskCommands {
            override fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String,
                recurrenceJson: String?, availableFrom: String, tags: List<String>, extras: TaskExtras) = Unit
            override fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String,
                availableFrom: String?, tags: List<String>, extras: TaskExtras) = Unit
            override fun setCompleted(id: String, completed: Boolean) = Unit
            override fun delete(id: String) = Unit
            override fun logTime(id: String, minutes: Long) = Unit
            override fun startTimer(id: String) = Unit
            override fun stopTimer(id: String, part: String?, minutes: Long?) = Unit
            override fun fixLast(id: String, minutes: Long) = Unit
            override fun change(id: String, edit: (SyncTask) -> SyncTask) {
                tasks = tasks.map { if (it.id == id) edit(it) else it }
            }
            override fun finishItem(id: String, item: String) = Unit
            override fun remember(made: List<com.lifeops.briefing.taste.Choice>) = Unit
            override fun undoBreakdown(id: String) = Unit
        }
        setContent {
            LifeOpsTheme {
                Surface { TasksPage(tasks, commands, WorkHours(Duration.ofHours(8)), now, onView = {}) }
            }
        }
        onNodeWithText("Abs").assertDoesNotExist()
        onNodeWithText("Repeats").performClick()
        onNodeWithText("Abs").assertExists()
        onNodeWithText("Skip today").performClick()
        waitForIdle()
        assertEquals(setOf(today), tasks.first().skippedDays())
        onNodeWithText("Undo skip").performClick()
        waitForIdle()
        assertTrue(tasks.first().skippedDays().isEmpty())
        onNodeWithText("Switch on").performClick()
        waitForIdle()
        assertEquals(false, tasks.last().routine?.off)
    }
}
