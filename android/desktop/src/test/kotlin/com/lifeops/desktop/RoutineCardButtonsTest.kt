package com.lifeops.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.RoutineCard
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class RoutineCardButtonsTest {
    @Test
    fun `tapping the card opens it, and the card has no Edit or Delete button`() = runComposeUiTest {
        val calls = mutableListOf<String>()
        setContent {
            LifeOpsTheme {
                RoutineCard("Laundry", "Weekly", 1, 7, null, onEdit = { calls += "open" })
            }
        }
        onNodeWithText("Edit").assertDoesNotExist()
        onNodeWithText("Delete").assertDoesNotExist()
        onNodeWithText("Laundry").performClick()
        waitForIdle()
        assertEquals(listOf("open"), calls)
    }
}
