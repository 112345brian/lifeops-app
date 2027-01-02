package com.lifeops.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.sync.RoutineShape
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.RoutineCard
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class Issue15And21UiTest {
    private val due = RoutineStatus.Window(due = true, timesThisWindow = 0)

    @Test
    fun `skip is in the card's menu and does not open the card`() = runComposeUiTest {
        val calls = mutableListOf<String>()
        setContent {
            LifeOpsTheme {
                RoutineCard("Gym", "4x a week", 4, 7, due, onEdit = { calls += "open" }, onSkip = { calls += "skip" })
            }
        }
        onNodeWithText("This week").assertExists()
        onNodeWithText("Skip").assertDoesNotExist()
        onNodeWithContentDescription("More options: Gym").performClick()
        onNodeWithText("Skip").performClick()
        waitForIdle()
        assertEquals(listOf("skip"), calls)
    }

    @Test
    fun `a skipped card has no menu`() = runComposeUiTest {
        setContent { LifeOpsTheme { RoutineCard("Gym", "4x a week", 4, 7, due, skipped = true, onSkip = {}) } }
        onNodeWithContentDescription("More options: Gym").assertDoesNotExist()
    }

    @Test
    fun `the routine form keeps the rest under More`() = runComposeUiTest {
        var saved: RoutineShape? = null
        setContent { LifeOpsTheme { RoutineForm(null, onDismiss = {}) { saved = it } } }
        onNodeWithText("times every").assertExists()
        onNodeWithText("Since last time").assertDoesNotExist()
        onNodeWithText("Notify me").assertDoesNotExist()
        onNodeWithText("Title").performTextInput("Water")
        onNodeWithText("More").performClick()
        onNodeWithText("Since last time").performClick()
        onNodeWithText("Save").performClick()
        waitForIdle()
        assertEquals(RoutineShape("Water", 1, 7, "since_last", "notify"), saved)
    }
}
