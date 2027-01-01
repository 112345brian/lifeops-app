package com.lifeops.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.PlannedCost
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.costChange
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.eventCostItem
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.ui.CalendarBoard
import com.lifeops.briefing.ui.CalendarHost
import com.lifeops.briefing.ui.CalendarSettings
import com.lifeops.briefing.ui.CostHost
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.LocalCosts
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Test

/** Opening an event says what is budgeted for it. */
@OptIn(ExperimentalTestApi::class)
class EventBudgetTest {
    private val day = LocalDate.of(2026, 12, 28)
    private fun at(time: String) = Instant.parse("2026-12-28T$time:00Z")

    private fun opens(cost: PlannedCost, balance: Int, line: String) = runComposeUiTest {
        val host = CostHost(
            mapOf(costChange(cost)), emptyList(), listOf(YnabCategoryBalance("Fun", balance, 100)), {}, day,
        )
        setContent { PlanInline {
            LifeOpsTheme(darkTheme = true) {
                CompositionLocalProvider(LocalCosts provides host) {
                    Surface {
                        Box(Modifier.size(390.dp, 800.dp)) {
                            CalendarBoard(
                                emptyList(), listOf(CalEvent("a", 1, "Concert", TimeSpan(at("10:00"), at("12:00")))),
                                WorkHours(Duration.ofHours(8)), emptyList(),
                                CalendarHost({ _, _ -> }, { _, _ -> }, {}, {}),
                                CalendarSettings(CalView.THREE_DAYS), {}, { _, _ -> },
                                touch = true, zone = ZoneOffset.UTC, clock = { at("09:00") },
                            )
                        }
                    }
                }
            }
        } }
        onNodeWithText("Concert", substring = true).performClick()
        onNodeWithText(line).assertIsDisplayed()
        onNodeWithText("Category budget $100").assertExists()
    }

    private fun concert(dollars: Int, paid: Boolean = false) =
        PlannedCost(eventCostItem(day, "Concert"), "Concert", dollars, "Fun", day, 10 * 60, paid)

    @Test
    fun `an event shows what is budgeted for it`() = opens(concert(80), 90, "Budgeted $80 · Fun")

    @Test
    fun `it says when the category does not cover it`() = opens(concert(80), 45, "Budgeted $80 · Fun · short")

    @Test
    fun `it says when it is paid`() = opens(concert(80, paid = true), 45, "Budgeted $80 · Fun · paid")
}
