package com.lifeops.desktop

import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.pins.pinTask
import com.lifeops.briefing.pins.showTag
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SidebarPinsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun task(id: String, title: String, done: Boolean = false, waitsFor: List<String> = emptyList(), tag: String? = null) =
        SyncTask(id, title, 1_800_000, earliestStartEpochMillis = 0, completed = done,
            dependenciesJson = waitsFor.joinToString(",", "[", "]") { "\"$it\"" }, tags = listOfNotNull(tag))

    private val tasks = listOf(
        task("g", "Move house", waitsFor = listOf("a", "b"), tag = "Home"),
        task("a", "Pack", done = true), task("b", "Rent a van", tag = "Errands"),
        task("s", "Solo thing"),
    )

    private var stored by mutableStateOf(pinTask("g", true, 1) + pinTask("s", true, 2) + showTag("Errands", false))
    private var page by mutableStateOf(Page.TASKS)
    private val shortcuts = Shortcuts()

    private val commands = Proxy.newProxyInstance(
        TaskCommands::class.java.classLoader, arrayOf(TaskCommands::class.java),
    ) { self, method, args ->
        when (method.name) {
            "equals" -> self === args[0]
            "hashCode" -> System.identityHashCode(self)
            "toString" -> "no commands"
            else -> error("unexpected ${method.name}")
        }
    } as TaskCommands

    private val searching = mutableStateOf(false)

    private fun show() = compose.setContent {
        LifeOpsTheme {
            DesktopApp(
                state = DesktopState(null, NextTasksState.empty(), live = false), page = page, onPage = { page = it },
                config = DesktopConfig(), onSaveConfig = {}, onRefresh = {}, completingTaskId = null, onComplete = null,
                commands = commands, shared = TaskList(tasks, stored = stored), onHours = { stored = stored + it },
                shortcuts = shortcuts, searching = searching,
            )
        }
    }

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test
    fun `pins are listed with progress, and hidden tags are not`() {
        show()
        compose.onNodeWithText("Pinned").assertExists()
        compose.onNodeWithText("1/2").assertExists()
        // The one waiting for nothing has no progress.
        assertEquals(0, count("0/0"))
        compose.onNodeWithText("Home").assertExists()
        assertEquals(0, count("Errands"))
    }

    @Test
    fun `a pin opens its goal page, also with the sidebar collapsed`() {
        show()
        compose.onNodeWithText("1/2").performClick()
        compose.runOnIdle { assertEquals(Page.GOAL, page) }
        compose.runOnIdle { page = Page.TASKS }
        compose.onNodeWithContentDescription("Hide sidebar").performClick()
        compose.onNode(hasContentDescription("Solo thing") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(Page.GOAL, page) }
    }

    @Test
    fun `a task is unpinned and pinned again from its panel, and a waiting one opens its goal`() {
        show()
        // It waits for the van, so it is listed under Upcoming.
        compose.onNodeWithText("Upcoming (1)").performClick()
        compose.onAllNodes(hasText("Move house") and hasClickAction())[1].performClick()
        compose.onNodeWithText("Unpin").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Pin").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Unpin").assertExists()
        compose.onNodeWithText("Open goal").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(Page.GOAL, page) }
    }

    @Test
    fun `search leads to a hidden tag`() {
        show()
        compose.runOnIdle { searching.value = true }
        compose.onNodeWithText("Search tasks").performTextInput("Erran")
        compose.onNodeWithText("Go to Errands").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Rent a van").assertExists()
        // Only its pin: the view holds the tag's tasks alone.
        assertEquals(1, count("Solo thing"))
    }

    @Test
    fun `the tags dialog hides and shows a tag`() {
        show()
        compose.onNodeWithText("Edit tags").performClick()
        compose.onNodeWithContentDescription("Show Errands").assertIsOff().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Show Errands").assertIsOn()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Errands").assertExists()
    }

    @Test
    fun `bulk edit shows the table and comes back`() {
        show()
        compose.onNodeWithText("Bulk edit").performClick()
        compose.onNodeWithTag(TABLE_TAG).assertExists()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithTag(TABLE_TAG).assertDoesNotExist()
        compose.onNodeWithText("Bulk edit").assertExists()
    }

    @Test
    fun `the key for a new task leaves the table for the form`() {
        show()
        compose.onNodeWithText("Bulk edit").performClick()
        compose.runOnIdle { shortcuts.askNew(page) { page = it } }
        compose.waitForIdle()
        compose.onNodeWithTag(TABLE_TAG).assertDoesNotExist()
        compose.runOnIdle { assertEquals(false, shortcuts.newWanted) }
    }

    @Test
    fun `the collapsed sidebar names each pin and each shown tag`() {
        show()
        compose.onNodeWithContentDescription("Hide sidebar").performClick()
        compose.onNode(hasContentDescription("Move house") and hasClickAction()).assertExists()
        compose.onNode(hasContentDescription("Solo thing") and hasClickAction()).assertExists()
        compose.onNodeWithContentDescription("Errands").assertDoesNotExist()
        compose.onNode(hasContentDescription("Home") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(Page.TASKS, page) }
        compose.onNodeWithContentDescription("Show sidebar").performClick()
        compose.onAllNodesWithText("Home")[0].assertExists()
    }

    @Test
    fun `pins are told apart by initials`() {
        assertEquals("MH", initials("Move house"))
        assertEquals("ST", initials("  (solo)   thing"))
        assertEquals("PA", initials("Pack"))
        assertEquals("A", initials("a"))
        assertEquals("\uD83C\uDF89", initials("\uD83C\uDF89"))
        assertEquals("?", initials("   "))
    }
}
