package com.lifeops.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.RoutineCard
import com.lifeops.briefing.ui.RoutineLane
import com.lifeops.briefing.ui.TodaySummary
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class MoveDoneDayUiTest {
    private val today = LocalDate.now()

    @Test
    fun `tapping done today on a card and choosing yesterday moves it`() = runComposeUiTest {
        val moves = mutableListOf<Pair<LocalDate, LocalDate>>()
        val opened = mutableListOf<String>()
        setContent {
            LifeOpsTheme {
                RoutineCard("Partner", "Weekly", 1, 7, null, doneDays = setOf(today), onEdit = { opened += "open" },
                    onMove = { from, to -> moves += from to to })
            }
        }
        // The status is not known yet, so the line under the title is what to tap.
        onNodeWithText("Done today").performClick()
        onNodeWithText("Yesterday").performClick()
        waitForIdle()
        onNodeWithText("Move").performClick()
        waitForIdle()
        assertEquals(listOf(today to today.minusDays(1)), moves)
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun `an older day on a Today row can be tapped again`() = runComposeUiTest {
        val moves = mutableListOf<Pair<LocalDate, LocalDate>>()
        val yesterday = today.minusDays(1)
        setContent {
            LifeOpsTheme {
                TodaySummary(
                    briefing = BriefingState.empty(), nextTasks = NextTasksState(tasks = emptyList()),
                    routines = listOf(RoutineLane("partner", "Partner", "On track", due = true, lastDone = yesterday,
                        onMove = { from, to -> moves += from to to })),
                )
            }
        }
        onNodeWithText("Done yesterday").performClick()
        onNode(hasText("Today") and hasClickAction()).performClick()
        waitForIdle()
        onNodeWithText("Move").performClick()
        waitForIdle()
        assertEquals(listOf(yesterday to today), moves)
    }
}
