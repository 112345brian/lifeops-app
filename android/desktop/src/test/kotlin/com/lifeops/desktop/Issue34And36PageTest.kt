@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.lifeops.desktop

import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import java.time.Duration
import java.time.Instant
import org.junit.Test

class Issue34And36PageTest {
    private val now = Instant.parse("2027-01-04T12:00:00Z")
    private val tasks = listOf(
        SyncTask("a", "Essay", 1_800_000, earliestStartEpochMillis = now.toEpochMilli(),
            deadlineEpochMillis = now.plus(Duration.ofDays(3)).toEpochMilli()),
    )

    @Test
    fun `the timeline draws a bar`() = runComposeUiTest {
        setContent {
            LifeOpsTheme { PlanInline { TimelinePage(tasks, null, WorkHours(Duration.ofHours(2)), now, emptyList()) {} } }
        }
        onNodeWithTag("bar-a").assertExists()
    }

    @Test
    fun `the burn-up chart names its lines`() = runComposeUiTest {
        setContent { LifeOpsTheme { ReportsPage(tasks, null, now) {} } }
        onNodeWithText("Burn-up").performClick()
        onNodeWithTag("burn-up-legend").assertExists()
        onNodeWithText("Total").assertExists()
        onNodeWithText("Finished").assertExists()
    }

    @Test
    fun `reports open on progress`() = runComposeUiTest {
        setContent { LifeOpsTheme { ReportsPage(tasks, null, now) {} } }
        onNodeWithText("No task has parts yet.").assertExists()
    }
}
