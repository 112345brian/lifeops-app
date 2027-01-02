package com.lifeops.briefing

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasText
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.NotableEvent
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.scheduling.DueBadges
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The user's case on each widget: four tasks due, a normal event and an important one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetUpcomingTest {
    private val tasks = NextTasksState(tasks = (1..4).map { NextTask("$it", "Task $it", null) })
    // Money, so that the strips have a cell of their own above the events.
    private val state = BriefingState.empty().copy(
        discretionaryDollars = 210,
        notableEvents = listOf(
            NotableEvent("Lunch", "2099-01-02", "Friday"),
            NotableEvent("Interview", "2099-01-05", "Monday", priority = 1),
        ),
    )
    private val counts = DueBadges(overdue = 2, near = 3)

    private fun render(
        width: Int, height: Int, config: WidgetDisplayConfig, shows: List<String>, hides: List<String> = emptyList(),
        next: NextTasksState = tasks, badges: DueBadges = DueBadges(), counted: Boolean = false,
    ) = runGlanceAppWidgetUnitTest {
        setAppWidgetSize(DpSize(width.dp, height.dp))
        provideComposable { BriefingContent(state, next, config, badges = badges) }
        shows.forEach {
            runCatching { onNode(hasText(it, true)).assertExists() }
                .onFailure { e -> throw AssertionError("${width}x$height ${badges}: no $it", e) }
        }
        hides.forEach { onNode(hasText(it, true)).assertDoesNotExist() }
        if (counted) {
            onNode(hasContentDescription("2 overdue tasks")).assertExists()
            onNode(hasContentDescription("3 tasks close to their deadline")).assertExists()
        }
    }

    private val both = listOf("Task 1", "Interview")

    @Test
    fun `the full widget shows a task and the important event at every height`() {
        val full = WidgetDisplayConfig.default()
        render(130, 100, full, both, listOf("Task 2", "Lunch"))
        render(250, 100, full, both, listOf("Task 2", "Lunch"))
        render(250, 180, full, both)
        render(250, 250, full, both)
        render(300, 600, full, both + "Lunch" + "Task 4")
    }

    @Test
    fun `the full widget counts due tasks at every height without losing the pair`() {
        val full = WidgetDisplayConfig.default()
        for ((width, height) in listOf(130 to 100, 250 to 100, 250 to 180, 300 to 600)) {
            render(width, height, full, both, badges = counts, counted = true)
        }
    }

    @Test
    fun `without a header the counts go with the tasks`() {
        val bare = WidgetDisplayConfig.default().copy(hiddenSections = setOf(WidgetSection.SEVERITY_DOTS))
        render(250, 120, bare, both, badges = counts, counted = true)
        render(300, 600, bare, both, badges = counts, counted = true)
    }

    @Test
    fun `combo shows a task and the important event from the smallest size`() {
        val combo = WidgetDisplayConfig.comboGrid()
        for ((width, height) in listOf(110 to 110, 180 to 180, 200 to 110, 250 to 150, 300 to 300)) {
            render(width, height, combo, both)
            render(width, height, combo, both, badges = counts, counted = true)
        }
    }

    @Test
    fun `the tall strip has a line for each`() {
        val strip = WidgetDisplayConfig.strip()
        render(250, 150, strip, both, listOf("Lunch", "Task 2"))
        render(250, 150, strip, both, badges = counts, counted = true)
    }

    @Test
    fun `the one-row strip has room for the counts only`() {
        render(250, 56, WidgetDisplayConfig.strip(), listOf("$210"), listOf("Task 1", "Interview"),
            badges = counts, counted = true)
    }

    @Test
    fun `tasks alone still show where events would`() = runGlanceAppWidgetUnitTest {
        setAppWidgetSize(DpSize(180.dp, 180.dp))
        provideComposable { BriefingContent(BriefingState.empty(), tasks, WidgetDisplayConfig.comboGrid()) }
        onNode(hasText("Task 1", true)).assertExists()
    }

    @Test
    fun `the events widget leads with the important event and has no tasks`() {
        val events = WidgetDisplayConfig.singleStat(WidgetSection.NOTABLE_EVENTS)
        render(120, 90, events, listOf("Interview"), listOf("Lunch", "Task 1"), badges = counts)
    }
}
