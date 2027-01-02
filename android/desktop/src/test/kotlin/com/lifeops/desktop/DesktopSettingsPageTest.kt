package com.lifeops.desktop

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.ui.LifeOpsTheme
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DesktopSettingsPageTest {
    private fun ComposeUiTest.open(show: Limit? = null) = setContent {
        LifeOpsTheme(darkTheme = true) {
            SettingsPage(DesktopConfig(), syncKey = "", onNewKey = {}, onSave = {}, shared = TaskList(), onHours = {}, show = show)
        }
    }

    @Test
    fun `settings are a list of pages and one page at a time`() = runComposeUiTest {
        open()
        onNodeWithText("Connections").assertIsSelected()
        onNodeWithText("Enter the address and token to connect.").assertDoesNotExist()
        onNodeWithText("Change something above to save.").assertDoesNotExist()
        onNodeWithText("+ New").assertDoesNotExist()
        onNodeWithText("What you usually do first").assertDoesNotExist()
        onNodeWithText("Calendars").performClick()
        waitForIdle()
        onNodeWithText("No phone data yet. Add the key from Connections to your phone.").assertExists()
        onNodeWithText("Appearance").performClick()
        waitForIdle()
        onNodeWithText("Dark").assertExists()
        onNodeWithText("Advanced").performClick()
        waitForIdle()
        onNodeWithText("Script docs").assertExists()
        onNodeWithText("Events and tasks").performClick()
        waitForIdle()
        onNodeWithText("What you usually do first").assertExists()
        onNodeWithText("Script docs").assertDoesNotExist()
        onNodeWithText("Scheduling hours").performClick()
        waitForIdle()
        onNodeWithText("+ New").assertExists()
    }

    @Test
    fun `opening at a limit starts on the scheduling hours`() = runComposeUiTest {
        open(Limit.DailyMax)
        onNodeWithText("Scheduling hours").assertIsSelected()
    }
}
