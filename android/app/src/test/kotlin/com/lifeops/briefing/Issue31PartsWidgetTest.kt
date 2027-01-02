package com.lifeops.briefing

import android.app.Application
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.withPart
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Issue31PartsWidgetTest {
    private val now = Instant.parse("2027-01-04T09:00:00Z")

    private fun task(id: String) = OwnedTaskEntity(
        id = id, title = id, estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0,
        createdAtEpochMillis = 0,
    ).toSync()

    private fun model(chosen: String?, tasks: List<SyncTask>) =
        partsWidgetModel(chosen, tasks, Prefer.PRIORITY, now, ZoneOffset.UTC)

    @Test fun `next actions come first and done parts are left out`() {
        val whole = task("w").withPart("held").withPart("ready").withPart("done")
        val tasks = listOf(
            whole, task("held").copy(waitingOn = "Sam"), task("ready"), task("done").copy(completed = true),
        )
        val shown = model("w", tasks) as PartsWidgetModel.Parts
        assertEquals("2 of 3 left", shown.summary)
        assertEquals(
            listOf(PartRow("ready", "ready", null, true), PartRow("held", "held", "Waiting on Sam", false)),
            shown.rows,
        )
    }

    @Test fun `what there is instead of a list`() {
        fun text(chosen: String?, tasks: List<SyncTask>) = (model(chosen, tasks) as PartsWidgetModel.Message).text
        val whole = task("w").withPart("a")
        assertEquals("Long-press the widget and reconfigure it to choose a task", text(null, emptyList()))
        assertEquals("This task is gone. Reconfigure the widget", text("w", emptyList()))
        assertEquals("No parts yet", text("w", listOf(task("w"))))
        assertEquals("All parts done", text("w", listOf(whole, task("a").copy(completed = true))))
        assertEquals("Done", text("w", listOf(whole.copy(completed = true), task("a"))))
    }

    @Test fun `the widget draws the task and its parts`() = runGlanceAppWidgetUnitTest {
        setContext(RuntimeEnvironment.getApplication())
        setAppWidgetSize(DpSize(250.dp, 180.dp))
        provideComposable {
            PartsWidgetContent(
                PartsWidgetModel.Parts("w", "Move house", "1 of 2 left", listOf(PartRow("a", "Book van", null, true))),
            )
        }
        onNode(hasText("Move house")).assertExists()
        onNode(hasText("1 of 2 left")).assertExists()
        onNode(hasText("Book van")).assertExists()
    }
}
