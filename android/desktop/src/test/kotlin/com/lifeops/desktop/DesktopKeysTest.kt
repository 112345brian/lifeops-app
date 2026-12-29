package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DesktopKeysTest {
    @get:Rule
    val compose = createComposeRule()

    private val shortcuts = Shortcuts()
    private var page = Page.TODAY

    private fun press(key: Key, type: KeyEventType = KeyEventType.KeyUp, modified: Boolean = false) =
        shortcuts.handle(key, type, modified, page) { page = it }

    @Test
    fun `n and slash go to tasks and ask for what they do`() {
        assertTrue(press(Key.N))
        assertEquals(Page.TASKS, page)
        assertTrue(shortcuts.newWanted)
        page = Page.ROUTINES
        press(Key.N)
        assertEquals(Page.ROUTINES, page)
        press(Key.Slash)
        assertEquals(Page.TASKS, page)
        assertTrue(shortcuts.searchWanted)
    }

    @Test
    fun `nothing happens on the way down, with a modifier or while typing`() {
        assertFalse(press(Key.N, KeyEventType.KeyDown))
        assertFalse(press(Key.N, modified = true))
        assertFalse(press(Key.A))
        shortcuts.typing = true
        assertFalse(press(Key.N))
        assertFalse(shortcuts.newWanted)
        assertEquals(Page.TODAY, page)
    }

    private val tasks = listOf(
        SyncTask("local:1", "Submit essay", 60_000, earliestStartEpochMillis = 0),
        SyncTask("local:2", "Laundry", 60_000, earliestStartEpochMillis = 0),
        SyncTask("local:3", "Essay outline", 60_000, earliestStartEpochMillis = 0, completed = true),
    )

    @Test
    fun `search finds open and finished tasks, and counts as typing until closed`() {
        compose.setContent {
            LifeOpsTheme {
                Surface {
                    WatchTyping(shortcuts) {
                        PlanInline {
                            TasksPage(tasks, null, WorkHours(java.time.Duration.ofHours(3)), java.time.Instant.ofEpochMilli(1_000),
                                shortcuts = shortcuts)
                        }
                    }
                }
            }
        }
        assertFalse(shortcuts.typing)
        shortcuts.searchWanted = true
        compose.onNodeWithText("Search").performTextInput("essay")
        compose.onNodeWithText("Submit essay").assertExists()
        compose.onNodeWithText("Essay outline").assertExists()
        compose.onNodeWithText("Laundry").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(shortcuts.typing)
            assertFalse(shortcuts.searchWanted)
        }
        compose.onNodeWithText("✕").performClick()
        compose.onNodeWithText("Laundry").assertExists()
        compose.runOnIdle { assertFalse(shortcuts.typing) }
    }
}
