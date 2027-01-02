@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.lifeops.desktop

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private val NOW = Instant.parse("2027-01-04T12:00:00Z")
private val HOURS = WorkHours(Duration.ofHours(4))

private fun day(n: Long) = NOW.plus(Duration.ofDays(n)).toEpochMilli()

private fun task(id: String, due: Long? = null, waits: String = "", hours: Long = 1, done: Boolean = false) = SyncTask(
    id, "Task $id", hours * 3_600_000, earliestStartEpochMillis = 0, deadlineEpochMillis = due?.let(::day),
    completed = done,
    dependenciesJson = waits.split(" ").filter { it.isNotEmpty() }.joinToString(",", "[", "]") { "\"$it\"" },
)

/** g waits for a and b; a waits for c, which is due after it; b is done; x also waits for c. */
private val tasks = listOf(
    task("g", 10, "a b"), task("a", 6, "c"), task("b", done = true), task("c", 8, hours = 3),
    task("x", 9, "c"), task("other", 5),
)

class GoalModelTest {
    private val zone = ZoneOffset.UTC

    @Test
    fun `due after what waits for it, through others and once each`() {
        assertEquals(mapOf("c" to "a"), dueAfterWaiting(tasks))
        val through = listOf(task("g", 3, "m"), task("m", waits = "s"), task("s", 5))
        assertEquals(mapOf("s" to "g"), dueAfterWaiting(through))
        dueAfterWaiting(listOf(task("a", 3, "b"), task("b", 5, "a")))
    }

    @Test
    fun `a move names each date it shifts and what it puts out of order`() {
        val edits = timelineEdits("a", TimelineDrag.DUE, 5, tasks, true, zone)
        assertEquals(
            listOf("Task g: due Jan 14 to Jan 19", "Task a: due Jan 10 to Jan 15"),
            shiftWords(tasks, edits, zone, LocalDate.of(2027, 1, 4)),
        )
        assertEquals(listOf("Task a would be due after Task g"),
            becomingDueAfter(tasks, timelineEdits("a", TimelineDrag.DUE, 5, tasks, false, zone)))
    }

    @Test
    fun `the path goes down by what is finished last`() {
        val chain = listOf(task("g", 10, "short long"), task("short", 1), task("long", waits = "first", hours = 6),
            task("first", hours = 6))
        assertEquals(listOf("g", "long", "first"), finishPath("g", chain, HOURS, NOW, zone))
    }

    @Test
    fun `nothing linked, deleted and loops`() {
        assertTrue(finishPath("g", listOf(task("g", 3)), HOURS, NOW, zone).isEmpty())
        assertTrue(finishPath("gone", tasks, HOURS, NOW, zone).isEmpty())
        val loop = listOf(task("g", 3, "a"), task("a", waits = "b g"), task("b", waits = "a"))
        assertEquals(listOf("g", "a", "b"), finishPath("g", loop, HOURS, NOW, zone))
    }

    @Test
    fun `steps are the chain without the goal`() {
        val steps = goalSteps(com.lifeops.briefing.pins.chainOf("g", tasks), tasks, NOW)
        assertEquals(listOf("c"), steps.ready.map { it.id })
        assertEquals(listOf("a"), steps.blocked.map { it.id })
        assertEquals(listOf("b"), steps.done.map { it.id })
        assertEquals(Duration.ofHours(5).toMillis(), chainTimeLeft(com.lifeops.briefing.pins.chainOf("g", tasks)))
    }
}

class GoalPageTest {
    private val completed = mutableListOf<Pair<Any?, Any?>>()
    private val changed = mutableListOf<Set<Any?>>()
    private val opened = mutableListOf<String>()
    private val commands = Proxy.newProxyInstance(
        TaskCommands::class.java.classLoader, arrayOf(TaskCommands::class.java),
    ) { self, method, args ->
        when (method.name) {
            "equals" -> self === args?.get(0)
            "hashCode" -> System.identityHashCode(self)
            "setCompleted" -> { completed += args!![0] to args[1]; null }
            "changeAll" -> { changed += (args!![0] as Map<*, *>).keys.toSet(); null }
            else -> null
        }
    } as TaskCommands

    private fun ComposeUiTest.show(goal: String = "g", all: List<SyncTask> = tasks) = setContent {
        LifeOpsTheme { PlanInline { GoalPage(goal, all, commands, HOURS, NOW) { opened += it } } }
    }

    @Test
    fun `shows progress, steps, marks and only its own timeline`() = runComposeUiTest {
        show()
        onNodeWithText("1 of 3 done").assertExists()
        onNodeWithText("5 h left").assertExists()
        onNodeWithTag("goal-verdict").assertExists()
        onNodeWithText("Waits for Task c").assertExists()
        onNodeWithText("Due after Task a").assertExists()
        onNodeWithTag("bar-c").assertExists()
        onNodeWithTag("bar-x").assertDoesNotExist()
        onNodeWithTag("bar-other").assertDoesNotExist()
        onNodeWithTag("timeline-load").assertDoesNotExist()
        onNodeWithTag("step-c").performClick()
        onNodeWithText("Open task").performClick()
        assertEquals(listOf("c", "g"), opened)
    }

    @Test
    fun `finishing a blocked step is refused with the reason`() = runComposeUiTest {
        show()
        onNodeWithContentDescription("Done: Task a").performClick()
        onNodeWithText("Task a: Waiting for Task c", substring = true).assertExists()
        onNodeWithContentDescription("Done: Task c").performClick()
        onNodeWithContentDescription("Done: Task b").performClick()
        assertEquals(listOf<Pair<Any?, Any?>>("c" to true, "b" to false), completed)
    }

    @Test
    fun `a move asks first, naming those outside the goal that wait`() = runComposeUiTest {
        show()
        onNodeWithTag("bar-c").performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        onNodeWithTag("bar-c").performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionRight) } }
        waitForIdle()
        onNodeWithText("Waiting for this: Task g, Task a, Task x").assertExists()
        onAllNodesWithText("Task c: due Jan 12 to Jan 13").assertCountEquals(2)
        assertTrue(changed.isEmpty())
        onNodeWithText("Only this task").performClick()
        assertEquals(listOf(setOf<Any?>("c")), changed)
    }

    @Test
    fun `a move that puts a task out of order asks though nothing waits for it`() = runComposeUiTest {
        show(all = listOf(task("g", 4, "a"), task("a", 4)))
        onNodeWithTag("bar-g").performSemanticsAction(SemanticsActions.RequestFocus)
        onNodeWithTag("bar-g").performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionLeft) } }
        waitForIdle()
        onNodeWithText("Task a would be due after Task g").assertExists()
        assertTrue(changed.isEmpty())
        onNodeWithText("Move").performClick()
        assertEquals(listOf(setOf<Any?>("g")), changed)
    }

    @Test
    fun `nothing linked`() = runComposeUiTest {
        show("g", listOf(task("g")))
        onNodeWithText("Open task").assertExists()
    }

    @Test
    fun `deleted`() = runComposeUiTest {
        show("gone")
        onNodeWithText("Task deleted").assertExists()
    }

    @Test
    fun `a loop`() = runComposeUiTest {
        show("g", listOf(task("g", 3, "a"), task("a", 3, "g")))
        onNodeWithText("0 of 1 done").assertExists()
    }
}
