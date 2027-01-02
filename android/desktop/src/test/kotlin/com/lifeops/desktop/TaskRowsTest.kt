@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.lifeops.desktop

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.TAG_DOT
import java.time.Duration
import java.time.Instant
import org.junit.Test

class TaskRowsTest {
    private val now = Instant.parse("2027-01-04T12:00:00Z")

    private fun show(tasks: List<SyncTask>, body: androidx.compose.ui.test.ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent { LifeOpsTheme { PlanInline { TasksPage(tasks, null, WorkHours(Duration.ofHours(3)), now) } } }
        waitForIdle()
        body()
    }

    @Test
    fun `a missed task is shown once, by its row`() = show(listOf(
        SyncTask("local:1", "Essay", 3_600_000, earliestStartEpochMillis = 0,
            deadlineEpochMillis = now.minusSeconds(86_400).toEpochMilli()),
    )) {
        onAllNodesWithText("Essay").assertCountEquals(1)
        onAllNodesWithText("Missed", substring = true).assertCountEquals(0)
        onNodeWithContentDescription("Fix: Essay").assertExists()
    }

    @Test
    fun `a task's colour is a dot beside its tags`() = show(listOf(
        SyncTask("local:1", "Tinted", 3_600_000, earliestStartEpochMillis = 0, colour = "#FF0000", tags = listOf("Home")),
        SyncTask("local:2", "Plain", 3_600_000, earliestStartEpochMillis = 0),
    )) {
        onAllNodesWithTag(TAG_DOT, useUnmergedTree = true).assertCountEquals(1)
        onAllNodesWithText("#Home", substring = true).assertCountEquals(1)
    }
}
