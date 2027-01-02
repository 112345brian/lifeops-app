package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.TodaySummary
import org.junit.Rule
import org.junit.Test

class MoneyTileTest {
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
}
