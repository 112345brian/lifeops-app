package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

class DesktopKeysTest {
    @get:Rule
    val compose = createComposeRule()

    private val shortcuts = Shortcuts()
    private var page = Page.TODAY

    private fun press(key: Key, type: KeyEventType = KeyEventType.KeyUp, modified: Boolean = false) =
        shortcuts.handle(key, type, modified) { page = it }

    @Test
    fun `n and slash go to tasks and ask for what they do`() {
        assertTrue(press(Key.N))
        assertEquals(Page.TASKS, page)
        assertTrue(shortcuts.newWanted)
        page = Page.REPORTS
        press(Key.N)
        assertEquals(Page.TASKS, page)
        page = Page.REPORTS
        press(Key.Slash)
        assertEquals(Page.TASKS, page)
        assertTrue(shortcuts.searchWanted)
    }

    @Test
    fun `c asks for a task from every page`() {
        for (from in Page.entries) {
            page = from
            shortcuts.newWanted = false
            assertTrue(press(Key.C))
            assertEquals(Page.TASKS, page)
            assertTrue(shortcuts.newWanted)
        }
        assertFalse(press(Key.C, modified = true))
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

    @Test
    fun `ctrl or cmd k searches, but not with alt or on the way up`() {
        assertTrue(isSearchKey(Key.K, KeyEventType.KeyDown, command = true, alt = false))
        assertFalse(isSearchKey(Key.K, KeyEventType.KeyUp, command = true, alt = false))
        assertFalse(isSearchKey(Key.K, KeyEventType.KeyDown, command = false, alt = false))
        assertFalse(isSearchKey(Key.K, KeyEventType.KeyDown, command = true, alt = true))
        assertFalse(isSearchKey(Key.J, KeyEventType.KeyDown, command = true, alt = false))
    }

    @Test
    fun `search finds events and task notes, and a picked event closes it`() {
        val searching = mutableStateOf(true)
        val start = Instant.parse("2030-01-02T10:00:00Z")
        val event = CalEvent("phone0", 0, "Dentist", TimeSpan(start, start.plusSeconds(3600)))
        var picked: CalEvent? = null
        val noted = tasks + SyncTask("local:4", "Call", 60_000, earliestStartEpochMillis = 0, notes = "ask the dentist")
        compose.setContent {
            LifeOpsTheme {
                Surface { TaskSearch(noted, searching, shortcuts, events = listOf(event), onEvent = { picked = it }) {} }
            }
        }
        compose.onNodeWithText("Search tasks and events").performTextInput("dentist")
        compose.onNodeWithText("Call").assertExists()
        compose.onNodeWithText("Dentist").performClick()
        compose.runOnIdle {
            assertEquals(event, picked)
            assertFalse(searching.value)
        }
    }

    private val tasks = listOf(
        SyncTask("local:1", "Submit essay", 60_000, earliestStartEpochMillis = 0),
        SyncTask("local:2", "Laundry", 60_000, earliestStartEpochMillis = 0),
        SyncTask("local:3", "Essay outline", 60_000, earliestStartEpochMillis = 0, completed = true),
    )

    @Test
    fun `search finds open and finished tasks, and counts as typing until closed`() {
        val searching = mutableStateOf(false)
        compose.setContent {
            LifeOpsTheme { Surface { WatchTyping(shortcuts) { TaskSearch(tasks, searching, shortcuts) {} } } }
        }
        assertFalse(shortcuts.typing)
        shortcuts.searchWanted = true
        compose.onNodeWithText("Search tasks").performTextInput("essay")
        compose.onNodeWithText("Submit essay").assertExists()
        compose.onNodeWithText("Essay outline").assertExists()
        compose.onNodeWithText("Laundry").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(shortcuts.typing)
            assertFalse(shortcuts.searchWanted)
            searching.value = false
        }
        compose.onNodeWithText("Submit essay").assertDoesNotExist()
        compose.runOnIdle { assertFalse(shortcuts.typing) }
    }
}
