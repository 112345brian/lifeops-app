@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.lifeops.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.calendar.NewEvent
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.EventSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.time.Instant

/** Choosing what a task waits for in the computer's form, and its Event switch. */
class TaskFormDependenciesTest {
    private fun task(id: String, title: String, waits: String = "[]") =
        SyncTask(id, title, 30 * 60_000L, earliestStartEpochMillis = 0, dependenciesJson = waits)

    private val first = task("a", "Buy paint")
    private val second = task("b", "Paint fence", """["a"]""")
    private val third = task("c", "Varnish gate")
    private var saved: TaskFormResult? = null

    private fun ComposeUiTest.form(edited: SyncTask?, tasks: List<SyncTask>, events: EventSink? = null) =
        setContent {
            MaterialTheme { TaskForm(edited, emptyList(), HourSets(), emptyList(), {}, tasks = tasks, events = events) { saved = it } }
        }

    private fun ComposeUiTest.press(text: String) {
        onNodeWithText(text).performScrollTo().performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.open(part: String) {
        onNodeWithContentDescription(part).performScrollTo().performClick()
        waitForIdle()
    }

    @Test
    fun `a new task can be made to wait, found by searching`() = runComposeUiTest {
        form(null, listOf(first, third))
        onNode(hasSetTextAction() and hasText("Task name")).performTextInput("Sand the gate")
        open("Waits for")
        onNodeWithContentDescription("Add a task to wait for").performScrollTo().performClick()
        waitForIdle()
        onNode(hasSetTextAction() and hasText("Search tasks")).performTextInput("paint")
        onAllNodesWithText("Varnish gate").assertCountEquals(0)
        press("Buy paint")
        onNodeWithText("Add").performClick()
        assertEquals(listOf("a"), saved!!.extras.waitsFor)
    }

    @Test
    fun `an existing task shows what it waits for and can drop it`() = runComposeUiTest {
        // Open already, because it waits.
        form(second, listOf(first, second, third))
        onNodeWithText("Buy paint").assertExists()
        onNodeWithContentDescription("Stop waiting for Buy paint").performScrollTo().performClick()
        onNodeWithText("Save").performClick()
        assertEquals(emptyList<String>(), saved!!.extras.waitsFor)
    }

    @Test
    fun `a list that saves at once takes the place of the form's own field`() = runComposeUiTest {
        setContent {
            MaterialTheme {
                TaskForm(second, emptyList(), HourSets(), emptyList(), {}, tasks = listOf(first, second),
                    waitsList = { androidx.compose.material3.Text("the list") }) { saved = it }
            }
        }
        onNodeWithText("the list").assertExists()
        onAllNodesWithContentDescription("Stop waiting for Buy paint").assertCountEquals(0)
        onAllNodesWithContentDescription("Waits for").assertCountEquals(0)
        onNodeWithText("Save").performClick()
        // The list saved them itself, so the form says nothing about them.
        assertEquals(null, saved!!.extras.waitsFor)
    }

    @Test
    fun `a choice that would loop is not offered`() = runComposeUiTest {
        form(first, listOf(first, second))
        open("Waits for")
        onNodeWithText("Waits for").assertExists()
        onAllNodesWithContentDescription("Add a task to wait for").assertCountEquals(0)
    }

    @Test
    fun `with nothing to wait for nothing is offered`() = runComposeUiTest {
        form(null, emptyList())
        open("Waits for")
        onNodeWithText("Waits for").assertExists()
        onAllNodesWithContentDescription("Add a task to wait for").assertCountEquals(0)
    }

    @Test
    fun `saving stores a changed choice, leaves an untouched one and refuses a loop`() {
        val dir = File.createTempFile("waits", "").also { it.delete(); it.mkdirs() }
        try {
            val store = TaskStore(dir)
            val a = store.add("Buy paint", 30)
            val b = store.add("Paint fence", 30, waitsFor = listOf(a.id))
            val untouched = TaskExtras(waitsFor = listOf(a.id))
            fun form(extras: TaskExtras) = TaskFormResult("Paint fence", 30, "", 0, "", null, null, emptyList(), extras)
            fun saveB(now: TaskExtras) = store.edit(b.id, extras = now.copy(opened = form(untouched)))
            // Cleared elsewhere while the form was open: an untouched field leaves that.
            store.edit(b.id, waitsFor = emptyList())
            saveB(untouched)
            assertEquals(emptyList<String>(), dependencyIds(store.list().tasks.single { it.id == b.id }.dependenciesJson))
            saveB(TaskExtras(waitsFor = emptyList()))
            store.edit(b.id, extras = TaskExtras(waitsFor = listOf(a.id)))
            assertEquals(listOf(a.id), dependencyIds(store.list().tasks.single { it.id == b.id }.dependenciesJson))
            assertThrows(IllegalArgumentException::class.java) {
                store.edit(a.id, extras = TaskExtras(waitsFor = listOf(b.id)))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the Event switch puts an event in the calendar instead of a task`() = runComposeUiTest {
        var made: Pair<Long, NewEvent>? = null
        form(null, emptyList(), EventSink(listOf(CalCalendar(7, "Home", writable = true))) { id, event ->
            made = id to event
            true
        })
        onNode(hasSetTextAction() and hasText("Task name")).performTextInput("Dentist")
        press("Event")
        onAllNodesWithText("Auto-schedule").assertCountEquals(0)
        onNodeWithText("Add").performClick()
        assertEquals(7L to "Dentist", made!!.first to made!!.second.title)
        assertNull(saved)
    }

    @Test
    fun `a task opened from the calendar is fixed at the time picked`() = runComposeUiTest {
        val at = TimeSpan(Instant.parse("2027-01-04T10:00:00Z"), Instant.parse("2027-01-04T11:30:00Z"))
        setContent { MaterialTheme { TaskForm(null, emptyList(), HourSets(), emptyList(), {}, at = at) { saved = it } } }
        onNode(hasSetTextAction() and hasText("Task name")).performTextInput("Call")
        onNodeWithText("Add").performClick()
        assertEquals(encodePins(listOf(at)), saved!!.extras.pins)
        assertEquals(90L, saved!!.minutes)
    }

    @Test
    fun `without a writable calendar there is no switch`() = runComposeUiTest {
        form(null, emptyList(), EventSink(listOf(CalCalendar(7, "Shared", writable = false))) { _, _ -> true })
        onAllNodesWithText("Event").assertCountEquals(0)
    }
}
