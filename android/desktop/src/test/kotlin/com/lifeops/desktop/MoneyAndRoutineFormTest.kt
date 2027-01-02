package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.sync.RoutineShape
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.TodaySummary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MoneyAndRoutineFormTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the money tile opens its categories`() {
        val briefing = BriefingState.empty().copy(
            discretionaryDollars = 40, moneyCounted = listOf("Fun"),
            ynabCategoryBalances = listOf(YnabCategoryBalance("Fun", 40), YnabCategoryBalance("Rent", 900)),
        )
        compose.setContent {
            LifeOpsTheme { Surface { TodaySummary(briefing = briefing, nextTasks = NextTasksState(tasks = emptyList())) } }
        }
        compose.onNodeWithText("Rent").assertDoesNotExist()
        compose.onNodeWithText("Left to spend").performClick()
        compose.onNodeWithText("Rent").assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Rent").assertDoesNotExist()
    }

    @Test
    fun `the routine form saves what was typed`() {
        var saved: RoutineShape? = null
        compose.setContent { LifeOpsTheme { RoutineForm(null, onDismiss = {}) { saved = it } } }
        compose.onNodeWithText("Title").performTextInput("Water")
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Since last time").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(RoutineShape("Water", 1, 7, "since_last", "notify"), saved) }
    }
}
