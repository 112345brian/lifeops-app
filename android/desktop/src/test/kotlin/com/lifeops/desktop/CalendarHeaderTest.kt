package com.lifeops.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.scheduling.WorkHours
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
    @Test
    fun `everything in the header fits on a narrow phone`() = runComposeUiTest {
        setContent { PlanInline {
            LifeOpsTheme(darkTheme = true) {
                Surface {
                    Box(Modifier.size(320.dp, 600.dp)) {
                        CalendarBoard(
                            emptyList(), emptyList(), WorkHours(Duration.ofHours(8)), emptyList(),
                            CalendarHost({ _, _ -> }, { _, _ -> }, { _, _, _ -> }, {}),
                            CalendarSettings(CalView.THREE_DAYS), {}, { _, _ -> },
                            touch = true, zone = ZoneOffset.UTC, clock = { Instant.parse("2026-12-28T08:00:00Z") },
                        )
                    }
                }
            }
        } }
        listOf("Today", "+", "3 days", "Show").forEach {
            assertTrue(it, onNodeWithText(it).getUnclippedBoundsInRoot().right <= 320.dp)
        }
        val refresh = onNodeWithContentDescription("Recalculate").getUnclippedBoundsInRoot()
        assertTrue("$refresh", refresh.right <= 320.dp && refresh.right - refresh.left >= 36.dp)
    }
}
