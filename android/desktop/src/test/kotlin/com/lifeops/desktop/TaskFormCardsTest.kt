@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.lifeops.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the editor's cards change in what is saved. */
class TaskFormCardsTest {
    private var saved: TaskFormResult? = null

    private fun ComposeUiTest.form(task: SyncTask? = null) {
        setContent { MaterialTheme { TaskForm(task, emptyList(), HourSets(), emptyList(), {}) { saved = it } } }
        if (task == null) onNode(hasSetTextAction() and hasContentDescription("Task name")).performTextInput("Essay")
    }

    private fun ComposeUiTest.press(text: String) {
        onNodeWithText(text).performScrollTo().performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.tap(described: String) {
        onNodeWithContentDescription(described).performScrollTo().performClick()
        waitForIdle()
    }

    @Test
    fun `the colour card sets the task's colour`() = runComposeUiTest {
        form()
        press("Colour")
        onNodeWithText("Green").performClick()
        onNodeWithText("Add").performClick()
        assertEquals("#388E3C", saved!!.extras.details!!.colour)
    }

    @Test
    fun `the priority line and the hours value open their choices`() = runComposeUiTest {
        form()
        press("Normal priority")
        onNodeWithText("High").performClick()
        press("Default")
        onNodeWithText("Any time").performClick()
        onNodeWithText("Add").performClick()
        assertEquals(1, saved!!.priority)
        assertEquals("@any", saved!!.extras.hours)
    }

    @Test
    fun `notes are marked up by their buttons`() = runComposeUiTest {
        form()
        tap("Checklist")
        onNodeWithText("Add").performClick()
        assertEquals("- [ ] ", saved!!.extras.details!!.notes)
    }

    @Test
    fun `the deadline is taken away from inside its calendar`() = runComposeUiTest {
        val due = java.time.LocalDateTime.of(2027, 3, 4, 12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant()
        form(SyncTask("a", "Essay", 60 * 60_000L, earliestStartEpochMillis = 0, deadlineEpochMillis = due.toEpochMilli()))
        press("Thu, Mar 4")
        onNodeWithText("Clear deadline").performClick()
        waitForIdle()
        onNodeWithText("Save").performClick()
        assertEquals("", saved!!.due)
    }

    @Test
    fun `a buffer is cleared by the cross beside it`() = runComposeUiTest {
        form(SyncTask("a", "Essay", 60 * 60_000L, earliestStartEpochMillis = 0,
            bufferBeforeMinutes = 15, bufferAfterMinutes = 30))
        tap("Clear buffer before")
        onNodeWithText("Save").performClick()
        assertEquals(0 to 30, saved!!.extras.details!!.let { it.bufferBeforeMinutes to it.bufferAfterMinutes })
    }
}
