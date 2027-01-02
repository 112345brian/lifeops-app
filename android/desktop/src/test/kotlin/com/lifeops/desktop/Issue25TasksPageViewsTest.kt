package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.views.SavedView
import com.lifeops.briefing.views.TaskFilter
import org.junit.Test
import java.time.Duration
import java.time.Instant

@OptIn(ExperimentalTestApi::class)
class Issue25TasksPageViewsTest {
    private val now = Instant.parse("2027-01-04T12:00:00Z")
    private val tasks = listOf(
        SyncTask("local:1", "Thesis", 30 * 60_000, earliestStartEpochMillis = 0).withPart("local:2"),
        SyncTask("local:2", "Chapter", 30 * 60_000, earliestStartEpochMillis = 0),
    )

    @Test
    fun `a chip shows the tasks of its view`() = runComposeUiTest {
        setContent { PlanInline {
            LifeOpsTheme { Surface { TasksPage(tasks, null, WorkHours(Duration.ofHours(3)), now,
                saved = listOf(SavedView("1", "Chapters", TaskFilter(text = "chapter")))) } }
        } }
        onNodeWithText("Chapters").performClick()
        waitForIdle()
        onNodeWithText("Chapter").assertExists()
        onNodeWithText("Thesis").assertDoesNotExist()
        onNodeWithText("Has steps").performClick()
        waitForIdle()
        onNodeWithText("Thesis").assertExists()
        onNodeWithText("Chapter").assertDoesNotExist()
    }
}
