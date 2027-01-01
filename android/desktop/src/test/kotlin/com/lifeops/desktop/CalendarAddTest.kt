package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.ui.CalendarBoard
import com.lifeops.briefing.ui.CalendarHost
import com.lifeops.briefing.ui.CalendarSettings
import com.lifeops.briefing.ui.LifeOpsTheme
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class CalendarAddTest {
    @Test
    fun `Add passes no time, so the task is left to be scheduled`() = runComposeUiTest {
        val asked = mutableListOf<TimeSpan?>()
        setContent { PlanInline {
            LifeOpsTheme(darkTheme = true) {
                Surface {
                    CalendarBoard(
                        emptyList(), emptyList(), WorkHours(Duration.ofHours(8)), emptyList(),
                        CalendarHost({ _, _ -> }, { _, _ -> }, { asked += it }, {}),
                        CalendarSettings(CalView.DAY), {}, { _, _ -> },
                        touch = true, zone = ZoneOffset.UTC, clock = { Instant.parse("2026-12-28T08:00:00Z") },
                    )
                }
            }
        } }
        onNodeWithContentDescription("Add").performClick()
        waitForIdle()
        assertEquals(listOf<TimeSpan?>(null), asked)
    }
}
