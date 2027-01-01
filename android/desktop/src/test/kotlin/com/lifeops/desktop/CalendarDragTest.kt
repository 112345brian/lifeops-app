package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.calendar.pins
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

/** Dragging on the calendar, and above all that a device event is written only once confirmed. */
@OptIn(ExperimentalTestApi::class)
class CalendarDragTest {
    private fun at(time: String) = Instant.parse("2026-12-28T$time:00Z")
    private val lunch = CalEvent("7@0", 1, "Lunch", TimeSpan(at("12:00"), at("13:00")), editable = true)

    private val moves = mutableListOf<TimeSpan>()
    private var task = SyncTask("local:1", "Essay", 60 * 60_000, earliestStartEpochMillis = at("07:00").toEpochMilli())

    private fun ComposeUiTest.show(events: List<CalEvent>, tasks: List<SyncTask>) = setContent { PlanInline {
        LifeOpsTheme(darkTheme = true) {
            Surface {
                CalendarBoard(
                    tasks, events, WorkHours(Duration.ofHours(8)), emptyList(),
                    CalendarHost(
                        { _, edit -> task = edit(task) }, { _, _ -> }, { _, _, _ -> }, {},
                        events = EventWrites(listOf(CalCalendar(1, "Home", true)), { _, to -> moves += to }, { _, _ -> }, { _, _, _ -> }),
                    ),
                    CalendarSettings(CalView.DAY), {}, { _, _ -> },
                    touch = false, zone = ZoneOffset.UTC, clock = { at("08:00") },
                )
            }
        }
    } }

    /** Drags the block named [name] down by two of the grid's hours. */
    private fun ComposeUiTest.dragDown(name: String) {
        onNodeWithText(name).performMouseInput {
            val start = Offset(width / 2f, 10f)
            moveTo(start)
            press()
            repeat(8) { moveBy(Offset(0f, 12.dp.toPx())) }
            release()
        }
        waitForIdle()
    }

    /** Drags the block named [name] left by its width, which in day view is a day. */
    private fun ComposeUiTest.dragBack(name: String) {
        onNodeWithText(name).performMouseInput {
            val start = Offset(width / 2f, 10f)
            moveTo(start)
            press()
            repeat(8) { moveBy(Offset(-(width / 8f), 0f)) }
            release()
        }
        waitForIdle()
    }

    @Test
    fun `dragging a device event writes nothing until it is saved`() = runComposeUiTest {
        show(listOf(lunch), emptyList())
        dragDown("Lunch")
        onNodeWithText("Move event?").assertExists()
        assertEquals(emptyList<TimeSpan>(), moves)
        onNodeWithText("Save").performClick()
        waitForIdle()
        assertEquals(listOf(TimeSpan(at("14:00"), at("15:00"))), moves)
    }

    @Test
    fun `cancelling leaves the event alone`() = runComposeUiTest {
        show(listOf(lunch), emptyList())
        dragDown("Lunch")
        onNodeWithText("Cancel").performClick()
        waitForIdle()
        assertEquals(emptyList<TimeSpan>(), moves)
    }

    @Test
    fun `an auto-scheduled task dragged later can be locked there`() = runComposeUiTest {
        show(emptyList(), listOf(task))
        // Planned from now, 08:00.
        dragDown("Essay")
        onNodeWithText("Postpone to 10:00 AM").assertExists()
        onNodeWithText("Lock here").performClick()
        waitForIdle()
        assertEquals(listOf(TimeSpan(at("10:00"), at("11:00"))), pins(task.pinnedBlocksJson))
    }

    @Test
    fun `a drop that cannot be met says so`() = runComposeUiTest {
        // More work than today still holds, dragged back onto today from tomorrow.
        show(emptyList(), listOf(task.copy(estimatedDurationMillis = 20 * 60 * 60_000L, splittable = true)))
        onNodeWithText("›").performClick()
        waitForIdle()
        dragBack("Essay")
        onNodeWithText("Schedule by Mon, Dec 28").assertExists()
        onNodeWithText("It cannot be finished by then.").assertExists()
    }
}
