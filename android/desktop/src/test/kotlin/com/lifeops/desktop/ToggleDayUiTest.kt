package com.lifeops.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.RoutineCard
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ToggleDayUiTest {
    private val today = LocalDate.of(2026, 12, 28)
    private fun name(day: LocalDate) = day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)

    @Test
    fun `each day of the strip toggles, and there is no second tick`() = runComposeUiTest {
        val calls = mutableListOf<Pair<LocalDate, Boolean>>()
        setContent {
            LifeOpsTheme {
                RoutineCard("Gym", "4x a week", 4, 7, null, doneDays = setOf(today.minusDays(1)), today = today,
                    onDone = {}, onToggleDay = { day, done -> calls += day to done })
            }
        }
        onNodeWithContentDescription("Done: Gym").assertDoesNotExist()
        onNodeWithContentDescription(name(today) + ", not done").performClick()
        onNodeWithContentDescription(name(today.minusDays(1)) + ", done").performClick()
        waitForIdle()
        assertEquals(listOf(today to true, today.minusDays(1) to false), calls)
    }
}
