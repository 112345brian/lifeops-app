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
    fun `tapping the card edits it, and there is no Edit button`() = runComposeUiTest {
        val calls = mutableListOf<String>()
        setContent {
            LifeOpsTheme {
                RoutineCard("Laundry", "Weekly", 1, 7, null, onEdit = { calls += "edit" }, onDelete = { calls += "delete" })
            }
        }
        onNodeWithText("Edit").assertDoesNotExist()
        onNodeWithText("Laundry").performClick()
        onNodeWithText("Delete").performClick()
        waitForIdle()
        assertEquals(listOf("edit", "delete"), calls)
    }
}
