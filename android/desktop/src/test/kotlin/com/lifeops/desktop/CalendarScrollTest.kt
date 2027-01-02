package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.ScrollWheel
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.ui.CalendarBoard
import com.lifeops.briefing.ui.CalendarHost
import com.lifeops.briefing.ui.CalendarSettings
import com.lifeops.briefing.ui.EventWrites
import com.lifeops.briefing.ui.LifeOpsTheme
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Moving sideways through the days, and that the other gestures on the grid still work. */
@OptIn(ExperimentalTestApi::class)
class CalendarScrollTest {
    private fun at(time: String) = Instant.parse("${time}:00Z")
    private val lunch = CalEvent("7@0", 1, "Lunch", TimeSpan(at("2026-12-29T12:00"), at("2026-12-29T13:00")), editable = true)

    private val moves = mutableListOf<TimeSpan>()
    private val created = mutableListOf<TimeSpan?>()

    private fun ComposeUiTest.show(view: CalView, touch: Boolean = false) {
        setContent { PlanInline {
            LifeOpsTheme(darkTheme = true) {
                Surface {
                    CalendarBoard(
                        emptyList(), listOf(lunch), WorkHours(Duration.ofHours(8)), emptyList(),
                        CalendarHost(
                            { _, _ -> }, { _, _ -> }, { created += it }, {},
                            events = EventWrites(listOf(CalCalendar(1, "Home", true)), { _, to -> moves += to }, { _, _ -> }, { _, _, _ -> }),
                        ),
                        CalendarSettings(view), {}, { _, _ -> },
                        touch = touch, zone = ZoneOffset.UTC, clock = { at("2026-12-28T08:00") },
                    )
                }
            }
        } }
        waitForIdle()
    }

    private fun ComposeUiTest.assertDay(number: String) = onNodeWithText(number).assertExists()
    private fun ComposeUiTest.assertNoDay(number: String) = onNodeWithText(number).assertDoesNotExist()

    private fun ComposeUiTest.wheelToNextDay() {
        onNodeWithText("12 PM").performMouseInput { moveTo(center); scroll(1f, ScrollWheel.Horizontal) }
        waitForIdle()
    }

    private fun ComposeUiTest.save() {
        onNodeWithText("Save").performClick()
        waitForIdle()
    }

    @Test
    fun `a notch of a side wheel moves one day`() = runComposeUiTest {
        show(CalView.DAY)
        wheelToNextDay()
        assertDay("29")
        assertNoDay("28")
    }

    @Test
    fun `shift and the wheel move one day`() = runComposeUiTest {
        show(CalView.DAY)
        onRoot().performKeyInput { keyDown(Key.ShiftLeft) }
        onNodeWithText("12 PM").performMouseInput { moveTo(center); scroll(1f) }
        onRoot().performKeyInput { keyUp(Key.ShiftLeft) }
        waitForIdle()
        assertDay("29")
        assertNoDay("28")
    }

    @Test
    fun `a trackpad's small movements add up and settle on a day`() = runComposeUiTest {
        show(CalView.DAY)
        // 64 dp a unit: twelve of these are about half the screen.
        onNodeWithText("12 PM").performMouseInput {
            moveTo(center)
            repeat(12) { scroll(0.6f, ScrollWheel.Horizontal) }
        }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        assertDay("29")
        assertNoDay("28")
        assertNoDay("30")
    }

    @Test
    fun `shift and an arrow move four days in four-day view`() = runComposeUiTest {
        show(CalView.FOUR_DAYS)
        onRoot().performKeyInput { keyDown(Key.ShiftLeft) }
        onNodeWithText("›").performMouseInput { click() }
        onRoot().performKeyInput { keyUp(Key.ShiftLeft) }
        waitForIdle()
        assertDay("1")
        assertNoDay("31")
        onNodeWithText("‹").performMouseInput { click() }
        waitForIdle()
        assertDay("31")
    }

    @Test
    fun `dragging with the middle button moves the days and creates nothing`() = runComposeUiTest {
        show(CalView.DAY)
        onRoot().performMouseInput {
            moveTo(center)
            press(MouseButton.Tertiary)
            repeat(8) { moveBy(Offset(-width / 16f, 0f)) }
            release(MouseButton.Tertiary)
        }
        waitForIdle()
        assertDay("29")
        assertNoDay("28")
        assertEquals(emptyList<TimeSpan?>(), created)
    }

    @Test
    fun `a finger takes the days with it and they settle`() = runComposeUiTest {
        show(CalView.THREE_DAYS, touch = true)
        val column = with(density) { (onRoot().getUnclippedBoundsInRoot().right - 48.dp).toPx() / 3 }
        onRoot().performTouchInput {
            swipe(Offset(width * 0.9f, centerY), Offset(width * 0.9f - column, centerY), durationMillis = 1_000)
        }
        waitForIdle()
        assertDay("31")
        assertNoDay("28")
        assertEquals(emptyList<TimeSpan?>(), created)
    }

    @Test
    fun `a block still moves after the days have been scrolled`() = runComposeUiTest {
        show(CalView.DAY)
        wheelToNextDay()
        onNodeWithText("Lunch").performMouseInput {
            moveTo(Offset(width / 2f, 10f))
            press()
            repeat(8) { moveBy(Offset(0f, 12.dp.toPx())) }
            release()
        }
        waitForIdle()
        save()
        assertEquals(listOf(TimeSpan(at("2026-12-29T14:00"), at("2026-12-29T15:00"))), moves)
    }

    @Test
    fun `a block still resizes after the days have been scrolled`() = runComposeUiTest {
        show(CalView.DAY)
        wheelToNextDay()
        onNodeWithText("Lunch").performMouseInput {
            moveTo(Offset(width / 2f, height - 3f))
            press()
            repeat(8) { moveBy(Offset(0f, 12.dp.toPx())) }
            release()
        }
        waitForIdle()
        save()
        assertEquals(listOf(TimeSpan(at("2026-12-29T12:00"), at("2026-12-29T15:00"))), moves)
    }

    @Test
    fun `dragging on empty grid still creates, on the day scrolled to`() = runComposeUiTest {
        show(CalView.DAY)
        wheelToNextDay()
        val ten = onNodeWithText("10 AM").getUnclippedBoundsInRoot()
        onRoot().performMouseInput {
            moveTo(Offset(width / 2f, (ten.top + 9.dp).toPx()))
            press()
            repeat(8) { moveBy(Offset(0f, 6.dp.toPx())) }
            release()
        }
        waitForIdle()
        assertEquals(at("2026-12-29T00:00"), created.single()!!.start.truncatedTo(java.time.temporal.ChronoUnit.DAYS))
    }

    private fun ComposeUiTest.hourGap() =
        onNodeWithText("11 AM").getUnclippedBoundsInRoot().top - onNodeWithText("10 AM").getUnclippedBoundsInRoot().top

    @Test
    fun `ctrl and the wheel still zoom`() = runComposeUiTest {
        show(CalView.DAY)
        val before = hourGap()
        onRoot().performKeyInput { keyDown(Key.CtrlLeft) }
        onNodeWithText("10 AM").performMouseInput { moveTo(center); scroll(-1f) }
        onRoot().performKeyInput { keyUp(Key.CtrlLeft) }
        waitForIdle()
        assertTrue(hourGap() > before)
        assertDay("28")
    }

    @Test
    fun `a pinch still zooms and does not change the day`() = runComposeUiTest {
        show(CalView.DAY, touch = true)
        val before = hourGap()
        onRoot().performTouchInput {
            down(0, center + Offset(0f, -40f))
            down(1, center + Offset(0f, 40f))
            repeat(5) {
                updatePointerBy(0, Offset(0f, -20f))
                updatePointerBy(1, Offset(0f, 20f))
                move()
            }
            up(0)
            up(1)
        }
        waitForIdle()
        assertTrue(hourGap() > before)
        assertDay("28")
    }
}
