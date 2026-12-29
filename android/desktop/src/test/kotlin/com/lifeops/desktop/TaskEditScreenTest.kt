package com.lifeops.desktop

import com.lifeops.briefing.scheduling.TimeSpan
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** Tapping a task opens its form, and everything that can be done with it is there. */
@OptIn(ExperimentalTestApi::class)
class TaskEditScreenTest {
    private val now = Instant.parse("2027-01-04T12:00:00Z")
    private val millis = now.toEpochMilli()
    private val task = SyncTask("local:1", "Laundry", 30 * 60_000, earliestStartEpochMillis = 0)
    private val other = SyncTask("local:2", "Buy soap", 15 * 60_000, earliestStartEpochMillis = 0)

    private val calls = mutableListOf<String>()
    private val commands = object : TaskCommands {
        override fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String,
            recurrenceJson: String?, availableFrom: String, listName: String, extras: TaskExtras) = Unit
        override fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String,
            availableFrom: String?, listName: String, extras: TaskExtras) { calls += "edit $id from=$availableFrom" }
        override fun setCompleted(id: String, completed: Boolean) { calls += "completed $id $completed" }
        override fun delete(id: String) { calls += "delete $id" }
        override fun logTime(id: String, minutes: Long) { calls += "log $id $minutes" }
        override fun startTimer(id: String) { calls += "start $id" }
        override fun stopTimer(id: String, part: String?, minutes: Long?) { calls += "stop $id" }
        override fun fixLast(id: String, minutes: Long) { calls += "fix $id" }
        override fun change(id: String, edit: (SyncTask) -> SyncTask) { calls += "change $id" }
        override fun finishItem(id: String, item: String) { calls += "item $id" }
        override fun remember(made: List<com.lifeops.briefing.taste.Choice>) = Unit
        override fun undoBreakdown(id: String) { calls += "unbreak $id" }
        override fun addAt(title: String, minutes: Long, locked: TimeSpan?) { calls += "add $title" }
    }

    @Composable
    private fun Panel(shown: SyncTask, started: Long? = null, sessions: MutableList<Boolean> = mutableListOf()) =
        LifeOpsTheme {
            Surface {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TaskPanel(shown, listOf(shown, other), commands, now, null, started, null,
                        onSession = { sessions += it }, onDelete = { calls += "asked to delete" })
                }
            }
        }

    private fun ComposeUiTest.press(label: String) {
        onNodeWithText(label).performScrollTo().performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.menu(label: String) {
        onNodeWithContentDescription("More").performScrollTo().performClick()
        waitForIdle()
        onNodeWithText(label).performClick()
        waitForIdle()
    }

    @Test
    fun `tapping a task opens its form with its actions`() = runComposeUiTest {
        setContent { PlanInline {
            LifeOpsTheme { Surface { TasksPage(listOf(task, other), commands, WorkHours(Duration.ofHours(3)), now) } }
        } }
        press("Laundry")
        onNodeWithText("Save").assertExists()
        onNodeWithText("Done").assertExists()
        onNodeWithText("Edit").assertDoesNotExist()
        menu("Delete")
        // The confirmation, over the form.
        onNodeWithText("Keep").performClick()
        waitForIdle()
        assertEquals(emptyList<String>(), calls)
        menu("Delete")
        onNodeWithText("Delete this task?").assertExists()
        onNodeWithText("Delete").performClick()
        waitForIdle()
        assertEquals(listOf("delete local:1"), calls)
        onNodeWithText("Save").assertDoesNotExist()
    }

    @Test
    fun `an open task can be worked on`() = runComposeUiTest {
        setContent { PlanInline { Panel(task) } }
        for (label in listOf("Done", "Start")) press(label)
        menu("Log 15 min")
        menu("Delete")
        onNodeWithText("Waits for").assertExists()
        onNodeWithText("Steps").assertExists()
        assertEquals(
            listOf("completed local:1 true", "start local:1", "log local:1 15", "asked to delete"), calls,
        )
    }

    @Test
    fun `a running timer can be stopped or counted as a part`() = runComposeUiTest {
        val sessions = mutableListOf<Boolean>()
        setContent { PlanInline { Panel(task, started = millis - 60_000, sessions = sessions) } }
        press("Stop")
        press("Part done")
        assertEquals(listOf("stop local:1"), calls)
        assertEquals(listOf(true), sessions)
    }

    @Test
    fun `the last session's time can be fixed`() = runComposeUiTest {
        val sessions = mutableListOf<Boolean>()
        setContent { PlanInline { Panel(task.copy(spentJson = """{"log:1:a":60000}"""), sessions = sessions) } }
        menu("Fix time")
        assertEquals(listOf(false), sessions)
    }

    @Test
    fun `a finished task can be reopened`() = runComposeUiTest {
        setContent { PlanInline { Panel(task.copy(completed = true)) } }
        press("Undo done")
        onNodeWithText("Start").assertDoesNotExist()
        assertEquals(listOf("completed local:1 false"), calls)
    }

    @Test
    fun `a task not yet available can be made available but not worked on`() = runComposeUiTest {
        setContent { PlanInline { Panel(task.copy(earliestStartEpochMillis = millis + 86_400_000)) } }
        onNodeWithText("Done").assertDoesNotExist()
        onNodeWithText("Start").assertDoesNotExist()
        press("Available now")
        assertEquals(listOf("edit local:1 from="), calls)
    }
}
