package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.SearchDialog
import com.lifeops.briefing.ui.TaskView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Duration
import java.time.Instant

@OptIn(ExperimentalTestApi::class)
class TaskViewsTest {
    private val now = Instant.parse("2027-01-04T12:00:00Z")
    private val tasks = listOf(
        SyncTask("local:1", "Laundry", 30 * 60_000, earliestStartEpochMillis = 0),
        SyncTask("local:2", "Essay", 90 * 60_000, earliestStartEpochMillis = 0, tags = listOf("Course"),
            notes = "Cite the atlas", dependenciesJson = """["local:3"]"""),
        SyncTask("local:3", "Read", 30 * 60_000, earliestStartEpochMillis = 0, tags = listOf("Course")),
        SyncTask("local:4", "Old chore", 30 * 60_000, earliestStartEpochMillis = 0, completed = true),
    )

    private val calls = mutableListOf<String>()
    private val commands = object : TaskCommands {
        override fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String,
            recurrenceJson: String?, availableFrom: String, tags: List<String>, extras: TaskExtras) = Unit
        override fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String,
            availableFrom: String?, tags: List<String>, extras: TaskExtras) = Unit
        override fun setCompleted(id: String, completed: Boolean) { calls += "completed $id" }
        override fun delete(id: String) { calls += "delete $id" }
        override fun logTime(id: String, minutes: Long) = Unit
        override fun startTimer(id: String) = Unit
        override fun stopTimer(id: String, part: String?, minutes: Long?) = Unit
        override fun fixLast(id: String, minutes: Long) = Unit
        override fun change(id: String, edit: (SyncTask) -> SyncTask) {
            calls += "change $id ${edit(tasks.first { it.id == id }).tags.firstOrNull()}"
        }
        override fun finishItem(id: String, item: String) = Unit
        override fun remember(made: List<com.lifeops.briefing.taste.Choice>) = Unit
        override fun undoBreakdown(id: String) = Unit
    }

    @Composable
    private fun Page(view: TaskView) = PlanInline {
        LifeOpsTheme { Surface { TasksPage(tasks, commands, WorkHours(Duration.ofHours(3)), now, view = view) } }
    }

    private fun ComposeUiTest.press(label: String) {
        onNodeWithText(label).performClick()
        waitForIdle()
    }

    private val day = 86_400_000L
    private val soon = now.toEpochMilli() + day

    /** Drags "Later" above "Sooner", both Normal. */
    private fun ComposeUiTest.dragAcrossADueDate(changed: MutableList<SyncTask>) {
        val dated = listOf(
            SyncTask("a", "Sooner", 60_000, earliestStartEpochMillis = 0, deadlineEpochMillis = soon),
            SyncTask("b", "Later", 60_000, earliestStartEpochMillis = 0, deadlineEpochMillis = soon + 3 * day),
        )
        val records = object : TaskCommands by commands {
            override fun changeAll(edits: Map<String, (SyncTask) -> SyncTask>) {
                edits.forEach { (id, edit) -> changed += edit(dated.first { it.id == id }) }
            }
        }
        setContent { PlanInline {
            LifeOpsTheme { Surface { TasksPage(dated, records, WorkHours(Duration.ofHours(3)), now) } }
        } }
        onNodeWithText("Later").performTouchInput {
            down(center)
            advanceEventTime(1_000)
        }
        mainClock.advanceTimeBy(1_000)
        onNodeWithText("Later").performTouchInput {
            repeat(20) { moveBy(Offset(0f, -5f), 16) }
        }
        waitForIdle()
        onNodeWithText("Later").performTouchInput { up() }
        waitForIdle()
    }

    @Test
    fun `a drag across a due date asks, and changes it when told to`() = runComposeUiTest {
        val changed = mutableListOf<SyncTask>()
        dragAcrossADueDate(changed)
        onNodeWithText("Change the due date?").assertExists()
        assertEquals(emptyList<SyncTask>(), changed)
        press("Change date")
        assertEquals(soon, changed.single { it.id == "b" }.deadlineEpochMillis)
    }

    @Test
    fun `keeping the date still keeps the new place, and cancelling changes nothing`() = runComposeUiTest {
        val changed = mutableListOf<SyncTask>()
        dragAcrossADueDate(changed)
        press("Keep date")
        assertEquals(soon + 3 * day, changed.single { it.id == "b" }.deadlineEpochMillis)
        assertEquals("[]", changed.single { it.id == "b" }.placedAfter)
    }

    @Test
    fun `each view lists only its own tasks`() = runComposeUiTest {
        setContent { Page(TaskView.Inbox) }
        onNodeWithText("Laundry").assertExists()
        onNodeWithText("Essay").assertDoesNotExist()
        onNodeWithText("Read").assertDoesNotExist()
    }

    @Test
    fun `the completed view shows done tasks without being asked`() = runComposeUiTest {
        setContent { Page(TaskView.Completed) }
        onNodeWithText("Old chore").assertExists()
        onNodeWithText("Laundry").assertDoesNotExist()
    }

    @Test
    fun `open, inbox and done are chosen on the page`() = runComposeUiTest {
        val chosen = mutableListOf<TaskView>()
        setContent { PlanInline {
            LifeOpsTheme { Surface {
                TasksPage(tasks, commands, WorkHours(Duration.ofHours(3)), now, onView = { chosen += it })
            } }
        } }
        press("Done")
        press("Inbox")
        press("Open")
        assertEquals(listOf(TaskView.Completed, TaskView.Inbox, TaskView.All), chosen)
    }

    @Test
    fun `picked tasks are finished, what they wait for first`() = runComposeUiTest {
        setContent { Page(TaskView.Named("Course")) }
        press("Select")
        press("Select all")
        onNodeWithText("2 selected").assertExists()
        press("Complete")
        assertEquals(listOf("completed local:3", "completed local:2"), calls)
        onNodeWithText("2 selected").assertDoesNotExist()
    }

    @Test
    fun `picked tasks are given a tag`() = runComposeUiTest {
        setContent { Page(TaskView.Inbox) }
        press("Select")
        press("Laundry")
        press("Tag")
        onAllNodesWithText("Course")[0].performClick()
        waitForIdle()
        assertEquals(listOf("change local:1 Course"), calls)
    }

    @Test
    fun `deleting several can be undone`() = runComposeUiTest {
        setContent { Page(TaskView.All) }
        press("Select")
        press("Select all")
        onNodeWithText("Delete").performClick()
        onNodeWithText("Deleted 3 tasks").assertExists()
        press("Undo")
        assertEquals(emptyList<String>(), calls)
        press("Select")
        press("Select all")
        onNodeWithText("Delete").performClick()
        mainClock.advanceTimeBy(30_000)
        waitForIdle()
        assertEquals(listOf("delete local:1", "delete local:2", "delete local:3"), calls.sorted())
    }

    @Test
    fun `search finds a task by its notes`() = runComposeUiTest {
        var picked: String? = null
        setContent { LifeOpsTheme { SearchDialog(tasks, onPick = { picked = it }, onDismiss = {}) } }
        onNode(hasSetTextAction()).performTextInput("atlas")
        waitForIdle()
        press("Essay")
        assertEquals("local:2", picked)
    }

    @Test
    fun `one that cannot be done does not stop the others`() {
        val done = mutableListOf<String>()
        val failure = assertThrows(IllegalStateException::class.java) {
            eachOf(listOf("a", "b", "c")) { if (it == "b") error("Waiting for a") else done += it }
        }
        assertEquals(listOf("a", "c"), done)
        assertEquals("1 of 3: Waiting for a", failure.message)
    }
}
