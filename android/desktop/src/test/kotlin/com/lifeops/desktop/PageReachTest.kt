package com.lifeops.desktop

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.ui.LifeOpsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PageReachTest {
    @get:Rule
    val compose = createComposeRule()

    private val opened = mutableListOf<Page>()
    private val searching = mutableStateOf(false)

    private fun show(page: Page = Page.TODAY) = compose.setContent {
        LifeOpsTheme {
            DesktopApp(
                state = DesktopState(null, NextTasksState.empty(), live = false),
                page = page, onPage = { opened += it }, config = DesktopConfig(), onSaveConfig = {},
                onRefresh = {}, completingTaskId = null, onComplete = null, searching = searching,
            )
        }
    }

    @Test
    fun `the sidebar leads to every page`() {
        show()
        for (page in Page.entries.filter { it.shown }) {
            val row = page.label
            // Settings is a gear, not a row of words.
            val shown = if (page == Page.SETTINGS) hasContentDescription(row) else hasText(row)
            compose.onAllNodes(shown and hasClickAction()).onFirst().performClick()
            compose.runOnIdle { assertEquals(page, opened.lastOrNull()) }
        }
    }

    @Test
    fun `the sidebar has no row for inbox or done`() {
        show()
        compose.onNodeWithText("Completed").assertDoesNotExist()
        compose.onNodeWithText("All tasks").assertDoesNotExist()
        compose.onNodeWithText("Inbox").assertDoesNotExist()
    }

    @Test
    fun `the collapsed sidebar leads to every page`() {
        show()
        compose.onNodeWithContentDescription("Hide sidebar").performClick()
        for (page in Page.entries.filter { it.shown }) {
            compose.onAllNodes(hasContentDescription(page.label) and hasClickAction()).onFirst().performClick()
            compose.runOnIdle { assertEquals(page, opened.lastOrNull()) }
        }
    }

    @Test
    fun `every page has its own icon`() {
        assertEquals(Page.entries.size, Page.entries.map { it.icon.name }.distinct().size)
    }

    @Test
    fun `search finds every page by name`() {
        show()
        for (page in Page.entries.filter { it.shown }) {
            compose.runOnIdle { searching.value = true }
            compose.onNodeWithText("Search tasks").performTextClearance()
            compose.onNodeWithText("Search tasks").performTextInput(page.label.takeLast(6))
            compose.onNodeWithText("Go to ${page.label}").performClick()
            compose.runOnIdle {
                assertEquals(page, opened.lastOrNull())
                assertEquals(false, searching.value)
            }
        }
    }

    @Test
    fun `Routines without a phone has a title and leads to Settings`() {
        show(Page.ROUTINES)
        compose.onNodeWithText("No phone data yet").assertExists()
        compose.onNodeWithText("Connect phone").performClick()
        compose.runOnIdle { assertEquals(Page.SETTINGS, opened.lastOrNull()) }
    }
}
