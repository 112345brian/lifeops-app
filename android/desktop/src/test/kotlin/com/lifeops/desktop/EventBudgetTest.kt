package com.lifeops.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.PlannedCost
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.costChange
import com.lifeops.briefing.costKey
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.eventCostItem
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.ui.BUDGET_FIELD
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** An event's details have a budget field that saves itself. */
@OptIn(ExperimentalTestApi::class)
class EventBudgetTest {
    private val day = LocalDate.of(2026, 12, 28)
    private val item = eventCostItem(day, "Concert")
    private fun at(time: String) = Instant.parse("2026-12-28T$time:00Z")

    private fun concert(dollars: Int) = PlannedCost(item, "Concert", dollars, "Fun", day, 10 * 60, endMinute = 12 * 60)

    /** Opens the event with [cost] saved, does [act], closes it, and gives what was saved. */
    private fun visit(cost: PlannedCost?, act: ComposeUiTest.() -> Unit): List<Map<String, String>> {
        val changes = mutableListOf<Map<String, String>>()
        runComposeUiTest {
            var values by mutableStateOf(cost?.let { mapOf(costChange(it)) }.orEmpty())
            setContent { PlanInline {
                LifeOpsTheme(darkTheme = true) {
                    val host = CostHost(values, emptyList(), listOf(YnabCategoryBalance("Fun", 45, 100)),
                        { changes += it; values = values + it }, day)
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
            act()
            onNodeWithContentDescription("Close").performClick()
            waitForIdle()
        }
        return changes
    }

    private fun saved(changes: List<Map<String, String>>) =
        changes.last().getValue(costKey(item)).let { if (it.isEmpty()) null else PlannedCost.decode(item, it) }

    @Test
    fun `the field holds the budget, and looking changes nothing`() {
        val changes = visit(concert(80)) {
            onNodeWithTag(BUDGET_FIELD).assertTextContains("80")
            onNodeWithText("Budget", substring = true).assertDoesNotExist()
        }
        assertEquals(emptyList<Map<String, String>>(), changes)
    }

    @Test
    fun `a typed amount is saved without a category or a button`() {
        val changes = visit(null) { onNodeWithTag(BUDGET_FIELD).performTextInput("60") }
        assertEquals(60, saved(changes)?.dollars)
        assertEquals("", saved(changes)?.category)
    }

    @Test
    fun `a new amount keeps the category`() {
        val changes = visit(concert(80)) { onNodeWithTag(BUDGET_FIELD).performTextReplacement("25") }
        assertEquals(25, saved(changes)?.dollars)
        assertEquals("Fun", saved(changes)?.category)
    }

    @Test
    fun `emptying the field removes the cost`() {
        val changes = visit(concert(80)) { onNodeWithTag(BUDGET_FIELD).performTextClearance() }
        assertNull(saved(changes))
    }

    @Test
    fun `the icon opens the category and what is left`() {
        visit(concert(80)) {
            onNodeWithText("Fun").assertDoesNotExist()
            onNodeWithContentDescription("Budget").performClick()
            onNodeWithText("Fun").assertExists()
            onNodeWithText("$45 left").assertExists()
        }
    }
}
