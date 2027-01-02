package com.lifeops.desktop

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.taste.Choice
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.views.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

private const val MINUTE = 60_000L

private fun task(id: String, minutes: Long = 30, done: Boolean = false, waitsFor: String? = null, spent: Long = 0) =
    SyncTask(id, "Task $id", minutes * MINUTE, completedDurationMillis = spent * MINUTE, earliestStartEpochMillis = 0,
        completed = done, dependenciesJson = waitsFor?.let { "[\"$it\"]" } ?: "[]")

private fun whole(id: String, vararg parts: String) =
    parts.foldIndexed(task(id)) { i, whole, part -> whole.withPart(part, i * 10L) }

/** A whole with a free part, a started one, one waiting for the free one and a finished one. */
private fun project() = listOf(
    whole("w", "free", "started", "waiting", "done"),
    task("free"), task("started", spent = 5), task("waiting", waitsFor = "free"), task("done", done = true),
)

class Issue27BoardRulesTest {
    private val now = Instant.ofEpochMilli(1_000_000)

    @Test fun `parts go under their status, all four columns there`() {
        val columns = boardColumns("w", project(), now).mapValues { entry -> entry.value.map { it.id } }
        assertEquals(
            mapOf(Status.BLOCKED to listOf("waiting"), Status.READY to listOf("free"),
                Status.DOING to listOf("started"), Status.DONE to listOf("done")),
            columns,
        )
        assertEquals(Status.entries, boardColumns("none", project(), now).keys.toList())
    }

    @Test fun `only Done takes a card`() {
        for (status in Status.entries - Status.DONE) {
            assertEquals(BoardDrop.Ignored, boardDrop("free", status, project(), 1000))
        }
        assertEquals(BoardDrop.Complete("free"), boardDrop("free", Status.DONE, project(), 1000))
    }

    @Test fun `a card gone or finished since the drag began is left alone`() {
        assertEquals(BoardDrop.Ignored, boardDrop("gone", Status.DONE, project(), 1000))
        assertEquals(BoardDrop.Ignored, boardDrop("done", Status.DONE, project(), 1000))
        assertEquals(BoardDrop.Ignored, boardDrop("", Status.DONE, emptyList(), 1000))
    }

    @Test fun `one that waits is refused with the reason`() {
        val result = boardDrop("waiting", Status.DONE, project(), 1000)
        assertTrue(result is BoardDrop.Refused && result.why.contains("Task free"))
    }

    @Test fun `blocking counts the open tasks waiting, not the whole`() {
        val tasks = project() + task("also", waitsFor = "free") + task("over", done = true, waitsFor = "free")
        assertEquals(mapOf("free" to 2), blockingCounts(tasks))
    }

    @Test fun `time left counts a shared part once and no finished work`() {
        val tasks = listOf(whole("w", "a", "b"), whole("a", "c"), whole("b", "c"), task("c", 60),
            task("d", done = true))
        // w, a, b and c once: 30 + 30 + 30 + 60.
        assertEquals(150 * MINUTE, timeLeft(tasks[0], tasks))
        assertEquals(0L, timeLeft(tasks.last(), tasks))
    }

    @Test fun `only tasks with parts are listed, finished ones last`() {
        val tasks = listOf(whole("old", "x").copy(completed = true), whole("new", "y"), task("x"), task("y"))
        assertEquals(listOf("new", "old"), wholeTasks(tasks, now, java.time.ZoneOffset.UTC).map { it.id })
    }
}

class Issue27PartsPageTest {
    @get:Rule val compose = createComposeRule()

    private var tasks by mutableStateOf(project())
    private val completed = mutableListOf<Pair<String, Boolean>>()
    private val opened = mutableListOf<String>()

    private val commands = object : TaskCommands {
        override fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String, recurrenceJson: String?,
            availableFrom: String, tags: List<String>, extras: TaskExtras) = Unit
        override fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String,
            availableFrom: String?, tags: List<String>, extras: TaskExtras) = Unit
        override fun setCompleted(id: String, completed: Boolean) { this@Issue27PartsPageTest.completed += id to completed }
        override fun delete(id: String) = Unit
        override fun logTime(id: String, minutes: Long) = Unit
        override fun startTimer(id: String) = Unit
        override fun stopTimer(id: String, part: String?, minutes: Long?) = Unit
        override fun fixLast(id: String, minutes: Long) = Unit
        override fun change(id: String, edit: (SyncTask) -> SyncTask) = Unit
        override fun finishItem(id: String, item: String) = Unit
        override fun remember(made: List<Choice>) = Unit
        override fun undoBreakdown(id: String) = Unit
    }

    private fun show() {
        compose.setContent {
            LifeOpsTheme {
                Surface(Modifier.size(1000.dp, 700.dp)) {
                    PartsPage(tasks, commands, DesktopConfig().workHours, Instant.ofEpochMilli(1_000_000), emptyList()) {
                        opened += it
                    }
                }
            }
        }
        compose.onNodeWithTag("whole-w").performClick()
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun drag(card: String, to: Offset, midway: () -> Unit = {}) {
        val from = bounds("part-$card").center
        compose.onRoot().performMouseInput { moveTo(from); press() }
        for (i in 1..5) compose.onRoot().performMouseInput { moveTo(from + (to - from) * (i / 10f)) }
        compose.waitForIdle()
        compose.runOnIdle(midway)
        for (i in 6..10) compose.onRoot().performMouseInput { moveTo(from + (to - from) * (i / 10f)) }
        compose.onRoot().performMouseInput { release() }
        compose.waitForIdle()
    }

    private fun isIn(card: String, status: Status) =
        bounds("column-${status.name}").contains(bounds("part-$card").center)

    @Test fun `dragging to Done completes`() {
        show()
        drag("free", bounds("column-DONE").center)
        assertEquals(listOf("free" to true), completed)
    }

    @Test fun `the other columns take nothing`() {
        show()
        for (status in listOf(Status.BLOCKED, Status.DOING, Status.READY)) {
            drag("free", bounds("column-${status.name}").center)
        }
        assertEquals(emptyList<Pair<String, Boolean>>(), completed)
    }

    @Test fun `a card that only brushes Done stays`() {
        show()
        val grab = bounds("part-started").center
        // Moved right by less than half its width: most of it is still over Doing.
        drag("started", grab + Offset(bounds("part-started").width * 0.3f, 100f))
        assertEquals(emptyList<Pair<String, Boolean>>(), completed)
    }

    @Test fun `a reload in the middle of a drag drops no card`() {
        show()
        drag("free", bounds("column-DONE").center) { tasks = tasks.map { it.copy(notes = "synced") }.reversed() }
        assertEquals(listOf("free" to true), completed)
        for (id in listOf("free", "started", "waiting", "done")) compose.onNodeWithTag("part-$id").fetchSemanticsNode()
    }

    @Test fun `completing elsewhere moves the card`() {
        show()
        assertTrue(isIn("free", Status.READY))
        tasks = tasks.map { if (it.id == "free") it.copy(completed = true) else it }
        compose.waitForIdle()
        assertTrue(isIn("free", Status.DONE))
        // One of the things it waited for is done, so it reads as under way.
        assertTrue(isIn("waiting", Status.DOING))
    }

    @Test fun `a click opens a plain part on the Tasks page`() {
        show()
        compose.onNodeWithTag("part-free").performMouseInput { click() }
        compose.waitForIdle()
        assertEquals(listOf("free"), opened)
    }

    @Test fun `a part with parts opens the same way`() {
        tasks = listOf(whole("w", "sub"), whole("sub", "leaf"), task("leaf"))
        show()
        compose.onNodeWithTag("part-sub").performClick()
        compose.onNodeWithTag("part-leaf").fetchSemanticsNode()
        compose.onNodeWithText("All projects").performClick()
        compose.onNodeWithTag("whole-w").fetchSemanticsNode()
        assertEquals(emptyList<String>(), opened)
    }
}
