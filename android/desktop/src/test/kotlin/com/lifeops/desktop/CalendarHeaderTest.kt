package com.lifeops.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.CalendarBoard
import com.lifeops.briefing.ui.CalendarHost
import com.lifeops.briefing.ui.CalendarSettings
import com.lifeops.briefing.ui.LifeOpsTheme
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class CalendarHeaderTest {
    private val late = SyncTask("1", "Late", 60 * 60_000, earliestStartEpochMillis = 0,
        deadlineEpochMillis = Instant.parse("2026-12-28T07:00:00Z").toEpochMilli())

    @Test
    fun `everything in the header fits on a narrow phone`() = runComposeUiTest {
        setContent { PlanInline {
            LifeOpsTheme(darkTheme = true) {
                Surface {
                    Box(Modifier.size(320.dp, 600.dp)) {
                        CalendarBoard(
                            listOf(late), emptyList(), WorkHours(Duration.ofHours(8)), emptyList(),
                            CalendarHost({ _, _ -> }, { _, _ -> }, {}, {}),
                            CalendarSettings(CalView.FOUR_DAYS), {}, { _, _ -> },
                            touch = true, zone = ZoneOffset.UTC, clock = { Instant.parse("2026-12-28T08:00:00Z") },
                        )
                    }
                }
            }
        } }
        listOf("‹", "Today", "›", "4 days").forEach {
            assertTrue(it, onNodeWithText(it).getUnclippedBoundsInRoot().right <= 320.dp)
        }
        assertTrue(onNodeWithContentDescription("Add").getUnclippedBoundsInRoot().right <= 320.dp)
        val triangle = onNodeWithContentDescription("1 late").getUnclippedBoundsInRoot()
        assertTrue("$triangle", triangle.right <= 320.dp && triangle.right - triangle.left >= 48.dp)
        val refresh = onNodeWithContentDescription("Recalculate").getUnclippedBoundsInRoot()
        assertTrue("$refresh", refresh.right <= 320.dp && refresh.right - refresh.left >= 36.dp)

        // The month comes first, with the arrows and Today beside it, each a full touch target.
        val month = onNodeWithText("Dec 2026").getUnclippedBoundsInRoot()
        val moving = listOf("‹", "Today", "›").map { onNodeWithText(it).getUnclippedBoundsInRoot() }
        assertTrue("$month $moving", month.right <= moving.first().left && moving.all { it.top < month.bottom })
        moving.forEach { assertTrue("$it", it.right - it.left >= 48.dp && it.bottom - it.top >= 48.dp) }
    }

    @Test
    fun `a wide window has one row with the month first and every control`() = runComposeUiTest {
        setContent { PlanInline {
            LifeOpsTheme(darkTheme = true) {
                Surface {
                    Box(Modifier.requiredSize(900.dp, 600.dp)) {
                        CalendarBoard(
                            listOf(late), emptyList(), WorkHours(Duration.ofHours(8)), emptyList(),
                            CalendarHost({ _, _ -> }, { _, _ -> }, {}, {}),
                            CalendarSettings(CalView.FOUR_DAYS), {}, { _, _ -> },
                            touch = false, zone = ZoneOffset.UTC, clock = { Instant.parse("2026-12-28T08:00:00Z") },
                        )
                    }
                }
            }
        } }
        val inOrder = listOf(
            onNodeWithText("Dec 2026"), onNodeWithText("‹"), onNodeWithText("Today"), onNodeWithText("›"),
            onNodeWithContentDescription("1 late"), onNodeWithText("+"), onNodeWithText("4 days"),
            onNodeWithText("Show"), onNodeWithText("Recalculate"),
        ).map { it.assertHasClickAction().getUnclippedBoundsInRoot() }
        inOrder.zipWithNext { a, b -> assertTrue("$inOrder", a.left < b.left && b.top < a.bottom) }
    }
}
