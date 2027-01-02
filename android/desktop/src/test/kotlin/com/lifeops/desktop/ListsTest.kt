@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.lifeops.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.TodaySummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** The task list's one Fix control and what the Overview leaves to it, with made-up tasks. */
class ListsTest {
    private val now = LocalDateTime.of(2027, 1, 4, 12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val day = 86_400_000L

    private fun task(id: String, title: String, due: Long?, minutes: Long) =
        SyncTask(id, title, minutes * 60_000, earliestStartEpochMillis = 0, deadlineEpochMillis = due)

    private val tasks = listOf(
        task("a", "Submit essay", now - day, 90),
        task("b", "Problem set", now + day / 2, 600),
    )

    private val deleted = mutableListOf<String>()
    private val commands = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TaskCommands::class.java)) { _, method, args ->
        if (method.name == "equals") return@newProxyInstance false
        if (method.name == "hashCode") return@newProxyInstance 0
        if (method.name == "delete") deleted += args[0] as String
        Unit
    } as TaskCommands

    @Composable
    private fun Page() = PlanInline {
        LifeOpsTheme { Surface { TasksPage(tasks, commands, WorkHours(Duration.ofHours(3)), Instant.ofEpochMilli(now)) } }
    }

    @Test fun `a short row has one Fix control with every way out`() = runComposeUiTest {
        setContent { Page() }
        assertEquals(0, onAllNodesWithText("Break down").fetchSemanticsNodes().size)
        onNodeWithContentDescription("Fix: Problem set").performClick()
        for (choice in listOf("Later date", "Break down", "Delete")) onNodeWithText(choice).assertExists()
        assertEquals(0, onAllNodesWithText("Drop").fetchSemanticsNodes().size)
    }

    @Test fun `Delete can be undone`() = runComposeUiTest {
        setContent { Page() }
        onNodeWithContentDescription("Fix: Problem set").performClick()
        onNodeWithText("Delete").performClick()
        onNodeWithText("Deleted: Problem set").assertExists()
        onNodeWithText("Undo").performClick()
        waitForIdle()
        assertTrue(deleted.isEmpty())
        onNodeWithText("Problem set").assertExists()
    }

    @Test fun `Delete happens when the offer ends`() = runComposeUiTest {
        setContent { Page() }
        onNodeWithContentDescription("Fix: Problem set").performClick()
        onNodeWithText("Delete").performClick()
        mainClock.advanceTimeBy(30_000)
        waitForIdle()
        assertEquals(listOf("b"), deleted)
    }

    @Test fun `the Overview shows the next task, not the sign's again nor the rest`() = runComposeUiTest {
        val reasons = listOf(
            AttentionReason("coursework", "risk", "Submit essay", "Overdue", taskId = "a"),
            AttentionReason("coursework", "watch", "Call the bank", "Due today", taskId = "z"),
        )
        setContent {
            LifeOpsTheme { Surface { Column(Modifier.verticalScroll(rememberScrollState())) {
                TodaySummary(
                    BriefingState.empty().copy(reasons = reasons),
                    NextTasksState(listOf(
                        NextTask("a", "Submit essay", null), NextTask("c", "Read chapter 4", null), NextTask("d", "Laundry", null),
                    )),
                    later = setOf("d"),
                )
            } } }
        }
        assertEquals(1, onAllNodesWithText("Submit essay").fetchSemanticsNodes().size)
        onNodeWithText("Read chapter 4").assertExists()
        // The rest are on the Tasks page.
        onNodeWithText("Laundry").assertDoesNotExist()
        onNodeWithText("Later", substring = true).assertDoesNotExist()
        onNodeWithText("Call the bank").assertExists()
    }

    @Test fun `both Overview screens say what is for later and what presses`() {
        for (path in listOf(
            "../app/src/main/kotlin/com/lifeops/briefing/ui/TodayScreen.kt",
            "src/main/kotlin/com/lifeops/desktop/DesktopApp.kt",
        )) for (call in listOf("later = laterTasks(", "pressing = pressingForOverview(")) {
            assertTrue(path, call in File(path).readText())
        }
    }
}
