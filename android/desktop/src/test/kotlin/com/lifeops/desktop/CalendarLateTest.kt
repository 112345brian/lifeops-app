package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.CalendarBoard
import com.lifeops.briefing.ui.CalendarHost
import com.lifeops.briefing.ui.CalendarSettings
import com.lifeops.briefing.ui.EventWrites
import com.lifeops.briefing.ui.LifeOpsTheme
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

/** The late list, the ignored marks and deleting from a block. */
@OptIn(ExperimentalTestApi::class)
class CalendarLateTest {
    private fun at(time: String) = Instant.parse("2026-12-28T$time:00Z")

    private fun task(id: String, minutes: Long, due: String? = null, drop: Boolean = false) = SyncTask(
        id, id, minutes * 60_000, earliestStartEpochMillis = at("07:00").toEpochMilli(),
        deadlineEpochMillis = due?.let { at(it).toEpochMilli() }, dropIfMissed = drop,
    )

    private var tasks = listOf(task("Essay", 120, "09:00"), task("Report", 120, "09:30"))
    private val done = mutableListOf<String>()
    private val deleted = mutableListOf<String>()
    private val removed = mutableListOf<CalEvent>()

    private fun ComposeUiTest.show(events: List<CalEvent> = emptyList()) = setContent { PlanInline {
        LifeOpsTheme(darkTheme = true) {
            Surface {
                CalendarBoard(
                    tasks, events, WorkHours(Duration.ofHours(8)), emptyList(),
                    CalendarHost(
                        { id, edit -> tasks = tasks.map { if (it.id == id) edit(it) else it } },
                        { id, _ -> done += id }, {}, {},
                        events = EventWrites(
                            listOf(CalCalendar(1, "Home", true)), { _, _ -> }, { _, _ -> }, { _, _, _ -> }, delete = { removed += it },
                        ),
                        deleteTask = { deleted += it },
                    ),
                    CalendarSettings(CalView.DAY), {}, { _, _ -> },
                    touch = false, zone = ZoneOffset.UTC, clock = { at("08:00") },
                )
            }
        }
    } }

    private fun ComposeUiTest.click(text: String) {
        onNodeWithText(text).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.openLate() {
        onNodeWithContentDescription("2 late").performClick()
        waitForIdle()
        onNodeWithText("Could not be scheduled on time").assertExists()
    }

    @Test
    fun `the triangle lists late tasks and completes the selected ones`() = runComposeUiTest {
        show()
        openLate()
        click("Select all")
        click("Complete")
        assertEquals(listOf("Essay", "Report"), done)
    }

    @Test
    fun `ignoring turns auto-ignore on`() = runComposeUiTest {
        show()
        openLate()
        click("Select all")
        click("Ignore")
        assertEquals(listOf(true, true), tasks.map { it.dropIfMissed })
    }

    @Test
    fun `deleting from the late list asks first`() = runComposeUiTest {
        show()
        openLate()
        onNodeWithContentDescription("Select Essay").performClick()
        click("Delete")
        assertEquals(emptyList<String>(), deleted)
        click("Delete task")
        assertEquals(listOf("Essay"), deleted)
    }

    @Test
    fun `an ignored task is a chip that can turn auto-ignore off`() = runComposeUiTest {
        tasks = listOf(task("Essay", 120, "09:00", drop = true))
        show()
        click("1 ignored")
        click("Stop ignoring")
        assertEquals(false, tasks.single().dropIfMissed)
    }

    @Test
    fun `the block details delete after asking`() = runComposeUiTest {
        tasks = listOf(task("Essay", 60))
        show()
        click("Essay")
        onNodeWithContentDescription("More options").performClick()
        waitForIdle()
        click("Delete")
        assertEquals(emptyList<String>(), deleted)
        click("Delete task")
        assertEquals(listOf("Essay"), deleted)
    }

    @Test
    fun `a short block's tick keeps a full touch area`() = runComposeUiTest {
        tasks = listOf(task("Essay", 15))
        show()
        val tick = onNodeWithContentDescription("Done: Essay").getUnclippedBoundsInRoot()
        assertTrue("$tick", tick.bottom - tick.top >= 48.dp && tick.right - tick.left >= 48.dp)
    }

    @Test
    fun `right click offers delete`() = runComposeUiTest {
        tasks = listOf(task("Essay", 60))
        show()
        onNodeWithText("Essay").performMouseInput { rightClick() }
        waitForIdle()
        click("Delete")
        click("Delete task")
        assertEquals(listOf("Essay"), deleted)
    }

    @Test
    fun `the delete key deletes the block under the pointer`() = runComposeUiTest {
        tasks = listOf(task("Essay", 60))
        show()
        onNodeWithText("Essay").performMouseInput { moveTo(center) }
        waitForIdle()
        onRoot().performKeyInput { pressKey(Key.Delete) }
        waitForIdle()
        click("Delete task")
        assertEquals(listOf("Essay"), deleted)
    }

    @Test
    fun `a device event is deleted only after asking`() = runComposeUiTest {
        tasks = emptyList()
        val lunch = CalEvent("7@0", 1, "Lunch", TimeSpan(at("09:00"), at("10:00")), editable = true)
        show(listOf(lunch))
        click("Lunch")
        onNodeWithContentDescription("More options").performClick()
        waitForIdle()
        click("Delete")
        assertEquals(emptyList<CalEvent>(), removed)
        click("Delete event")
        assertEquals(listOf(lunch), removed)
    }
}
