@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.lifeops.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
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
    fun `arrows move a focused bar, with Shift its start and with Alt its due end`() = runComposeUiTest {
        val moved = mutableListOf<SyncTask>()
        val commands = Proxy.newProxyInstance(
            TaskCommands::class.java.classLoader, arrayOf(TaskCommands::class.java),
        ) { self, method, args ->
            // Compose compares the commands between frames.
            when (method.name) {
                "equals" -> self === args?.get(0)
                "hashCode" -> System.identityHashCode(self)
                "changeAll" -> {
                    @Suppress("UNCHECKED_CAST")
                    val edits = args!![0] as Map<String, (SyncTask) -> SyncTask>
                    moved += edits.getValue("a")(tasks[0])
                    null
                }
                else -> null
            }
        } as TaskCommands
        setContent {
            LifeOpsTheme { PlanInline { TimelinePage(tasks, commands, WorkHours(Duration.ofHours(2)), now, emptyList()) {} } }
        }
        onNodeWithTag("bar-a").performSemanticsAction(SemanticsActions.RequestFocus)
        onNodeWithTag("bar-a").performKeyInput {
            pressKey(Key.DirectionRight)
            withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionRight) }
            withKeyDown(Key.AltLeft) { pressKey(Key.DirectionRight) }
        }
        waitForIdle()
        val day = Duration.ofDays(1).toMillis()
        val start = tasks[0].earliestStartEpochMillis
        val due = tasks[0].deadlineEpochMillis!!
        assertEquals(
            listOf(start + day to due + day, start + day to due, start to due + day),
            moved.map { it.earliestStartEpochMillis to it.deadlineEpochMillis },
        )
    }

    @Test
    fun `timeline rows grow with the text`() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                LifeOpsTheme {
                    PlanInline { TimelinePage(tasks, null, WorkHours(Duration.ofHours(2)), now, emptyList()) {} }
                }
            }
        }
        onNodeWithTag("timeline-name-a").assertHeightIsEqualTo(42.dp)
    }

    @Test
    fun `reports show estimate against time spent`() = runComposeUiTest {
        val done = tasks[0].copy(completed = true, completedDurationMillis = 600_000)
        setContent { LifeOpsTheme { ReportsPage(listOf(done), null) {} } }
        onNodeWithText("Essay").assertExists()
        onNodeWithText("10 min spent", substring = true, useUnmergedTree = true)
    }

    @Test
    fun `reports with nothing timed say so plainly`() = runComposeUiTest {
        setContent { LifeOpsTheme { ReportsPage(listOf(tasks[0].copy(completed = true)), null) {} } }
        onNodeWithText("No time has been recorded.").assertExists()
        onNodeWithText("finished tasks", substring = true).assertDoesNotExist()
    }
}
