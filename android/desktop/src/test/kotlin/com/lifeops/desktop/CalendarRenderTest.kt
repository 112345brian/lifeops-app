package com.lifeops.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.material3.Surface
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.CalendarBoard
import com.lifeops.briefing.ui.CalendarHost
import com.lifeops.briefing.ui.CalendarSettings
import com.lifeops.briefing.ui.LifeOpsTheme
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test

/** Draws the calendar with made-up work and events into build/screens, to be looked at. */
class CalendarRenderTest {
    private fun at(time: String) = Instant.parse("2026-12-28T$time:00Z")
    private fun span(from: String, to: String) = TimeSpan(at(from), at(to))

    private fun task(id: String, title: String, minutes: Long, due: Instant? = null, pins: List<TimeSpan> = emptyList()) =
        SyncTask(id, title, minutes * 60_000, earliestStartEpochMillis = 0, deadlineEpochMillis = due?.toEpochMilli(),
            pinnedBlocksJson = encodePins(pins))

    @Test
    fun `the calendar draws at computer and phone sizes`() {
        val out = File("build/screens").apply { mkdirs() }
        val tasks = listOf(
            task("1", "Prepare quarterly report", 240, at("20:00")),
            task("2", "Call the bank", 30, at("08:00")),
            task("3", "Workout", 60, pins = listOf(span("17:00", "18:00"))),
            task("4", "Read chapter 4", 600, at("23:00").plusSeconds(5 * 86_400)),
        )
        val events = listOf(
            CalEvent("a", 1, "Farmers market", span("09:00", "10:30")),
            CalEvent("b", 1, "Lunch", span("12:00", "13:00"), editable = true),
            CalEvent("c", 1, "Review", span("12:30", "13:30")),
            CalEvent("d", 1, "Holiday", TimeSpan(at("00:00"), at("00:00").plusSeconds(86_400)), allDay = true, busy = false),
        )
        for ((name, width, height, view) in listOf(
            Shot("calendar-week", 1100, 760, CalView.SEVEN_DAYS),
            Shot("calendar-phone", 390, 760, CalView.THREE_DAYS),
        )) {
            val scene = ImageComposeScene(width, height, Density(1f)) { PlanInline {
                LifeOpsTheme(darkTheme = true) {
                    Surface {
                        CalendarBoard(
                            tasks, events, WorkHours(Duration.ofHours(8)), emptyList(),
                            CalendarHost({ _, _ -> }, { _, _ -> }, { _, _, _ -> }, {}),
                            CalendarSettings(view), {}, { _: LocalDate, _: LocalDate -> },
                            touch = width < 600, zone = ZoneOffset.UTC, clock = { at("08:40") },
                        )
                    }
                }
            } }
            scene.render()
            val bytes = scene.render(500_000_000).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File(out, "$name.png").writeBytes(bytes)
            scene.close()
            assertTrue(bytes.isNotEmpty())
        }
    }

    private data class Shot(val name: String, val width: Int, val height: Int, val view: CalView)
}
