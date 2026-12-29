package com.lifeops.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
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
import com.lifeops.briefing.ui.CostRow
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.LocalCosts
import com.lifeops.briefing.ui.TodayCosts
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test

/** Draws the cost rows into build/screens, to be looked at. */
class CostRenderTest {
    private fun at(time: String) = Instant.parse("2026-12-28T$time:00Z")

    @Test
    fun `costs draw on a day, a row and today`() {
        val out = File("build/screens").apply { mkdirs() }
        val day = LocalDate.of(2026, 12, 28)
        val values = listOf(
            PlannedCost(eventCostItem(day, "Lunch"), "Lunch", 30, "Eating out", day, 12 * 60),
            PlannedCost(eventCostItem(day, "Concert"), "Concert", 80, "Fun", day, 19 * 60),
        ).associate(::costChange)
        val host = CostHost(values, emptyList(), listOf(YnabCategoryBalance("Fun", 45, 100), YnabCategoryBalance("Eating out", 90, 120)), {}, day)
        val events = listOf(
            CalEvent("a", 1, "Lunch", TimeSpan(at("12:00"), at("13:00"))),
            CalEvent("b", 1, "Concert", TimeSpan(at("19:00"), at("21:00"))),
        )
        val scene = ImageComposeScene(390, 800, Density(1f)) { PlanInline {
            LifeOpsTheme(darkTheme = true) {
                CompositionLocalProvider(LocalCosts provides host) {
                    Surface {
                        Column(Modifier.padding(12.dp)) {
                            CostRow(eventCostItem(day, "Concert"), "Concert", day, 19 * 60)
                            TodayCosts(Modifier.padding(vertical = 8.dp))
                            Column(Modifier.height(380.dp)) {
                                CalendarBoard(
                                    emptyList(), events, WorkHours(Duration.ofHours(8)), emptyList(),
                                    CalendarHost({ _, _ -> }, { _, _ -> }, { _, _, _ -> }, {}),
                                    CalendarSettings(CalView.THREE_DAYS), {}, { _, _ -> },
                                    touch = true, zone = ZoneOffset.UTC, clock = { at("08:40") },
                                )
                            }
                        }
                    }
                }
            }
        } }
        scene.render()
        val bytes = scene.render(500_000_000).encodeToData(EncodedImageFormat.PNG)!!.bytes
        File(out, "costs.png").writeBytes(bytes)
        scene.close()
        assertTrue(bytes.isNotEmpty())
    }
}
