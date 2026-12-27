package com.lifeops.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.NotableEvent
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.data.SnapshotEvent
import com.lifeops.briefing.data.SnapshotRoutine
import com.lifeops.briefing.data.TodayEvent
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/** Renders every page off screen with made-up data, to build/screens/. */
class RenderScreensTest {
    private val now = LocalDateTime.of(2026, 12, 26, 12, 0)
    private val millis = now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private val snapshot = PhoneSnapshot(
        exportedAtEpochMillis = millis - 7 * 60_000,
        briefing = BriefingState.empty().copy(
            attentionState = "watch",
            attentionLabel = "WATCH",
            attentionHeadline = "Essay draft is due tomorrow and has no time booked.",
            reasons = listOf(
                AttentionReason("coursework", "risk", "Essay draft", "Book two hours today.", "2026-12-27"),
                AttentionReason("gym", "watch", "Two sessions short this week", null, null),
            ),
            discretionaryCurrentDollars = 128,
            gymLast7d = 2,
            gymTarget = 4,
            notableEvents = listOf(NotableEvent("Dinner with friends", "2026-12-28", "Monday", "2026-12-28T18:00:00")),
        ),
        nextTasks = NextTasksState(
            tasks = listOf(
                NextTask("1", "Outline essay draft", "2026-12-26T13:00:00"),
                NextTask("2", "Laundry", "2026-12-26T16:30:00"),
            ),
            events = listOf(TodayEvent("Study group", "2026-12-26T15:00:00")),
        ),
        routines = listOf(
            SnapshotRoutine("gym", "Gym", 4, 7, "window"),
            SnapshotRoutine("meal", "Meal prep", 1, 6, "since_last"),
        ),
        history = listOf(SnapshotEvent("gym", millis - 86_400_000), SnapshotEvent("meal", millis - 8L * 86_400_000)),
    )

    @Test
    fun `every page renders`() {
        val out = File("build/screens").apply { mkdirs() }
        for (page in Page.entries) {
            val scene = ImageComposeScene(width = 960, height = 720, density = Density(1f)) {
                LifeOpsTheme {
                    DesktopApp(
                        state = DesktopState(snapshot, snapshot.nextTasks, live = true),
                        page = page,
                        onPage = {},
                        config = DesktopConfig("C:/Users/you/MEGA/lifeops/lifeops-snapshot.json"),
                        onSaveConfig = {},
                        onRefresh = {},
                        completingTaskId = null,
                        onComplete = {},
                        shared = TaskList(listOf(
                            SyncTask("local:1", "Read chapter 4", 90 * 60_000, earliestStartEpochMillis = 0,
                                deadlineEpochMillis = millis + 86_400_000, priority = 1),
                            SyncTask("local:2", "Call the bank", 15 * 60_000, earliestStartEpochMillis = 0, completed = true),
                        )),
                        now = now,
                        nowEpochMillis = millis,
                    )
                }
            }
            try {
                val png = scene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
                File(out, "${page.name.lowercase()}.png").writeBytes(png)
                assertTrue(png.size > 1_000)
            } finally {
                scene.close()
            }
        }
    }
}
