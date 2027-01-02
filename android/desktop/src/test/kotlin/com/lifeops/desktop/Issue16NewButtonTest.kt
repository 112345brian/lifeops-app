package com.lifeops.desktop

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lifeops.briefing.ui.LifeOpsTheme
import java.io.File
import java.lang.reflect.Proxy
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class Issue16NewButtonTest {
    @get:Rule
    val compose = createComposeRule()

    private val shortcuts = Shortcuts()
    private val opened = mutableListOf<Page>()

    /** Nothing is saved in these tests; the app only needs to know that it could be. */
    private val commands = Proxy.newProxyInstance(
        TaskCommands::class.java.classLoader, arrayOf(TaskCommands::class.java),
    ) { self, method, args ->
        // Compose compares and hashes what it remembers.
        when (method.name) {
            "equals" -> self === args[0]
            "hashCode" -> System.identityHashCode(self)
            "toString" -> "no commands"
            else -> error("unexpected ${method.name}")
        }
    } as TaskCommands

    /** As on a computer that has never heard from the phone. */
    private val unpaired = refresh(DesktopState(), File("no-such-snapshot.json"), null, LocalDateTime.of(2026, 12, 26, 12, 0))

    private fun show(page: Page, commands: TaskCommands? = this.commands) = compose.setContent {
        LifeOpsTheme {
            DesktopApp(
                state = unpaired, page = page, onPage = { opened += it }, config = DesktopConfig(),
                onSaveConfig = {}, onRefresh = {}, completingTaskId = null, onComplete = null,
                commands = commands, shortcuts = shortcuts,
            )
        }
    }

    @Test
    fun `the sidebar's button asks for a task, and names its key`() {
        show(Page.TODAY)
        compose.onNodeWithText("New task  N").performClick()
        compose.runOnIdle {
            assertEquals(Page.TASKS, opened.lastOrNull())
            assertTrue(shortcuts.newWanted)
        }
        compose.onNodeWithText("Search  / or Ctrl+K").assertExists()
    }

    @Test
    fun `there is no button where nothing can be added`() {
        show(Page.TODAY, commands = null)
        compose.onNodeWithText("New task  N").assertDoesNotExist()
    }

    @Test
    fun `Today says there is no phone data once`() {
        show(Page.TODAY)
        compose.waitUntil { compose.onAllNodes(hasText("Not synced yet")).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasText("No phone data yet", substring = true)).assertCountEquals(1)
        compose.onNodeWithText("Waiting for the phone's first sync.").assertDoesNotExist()
    }

    @Test
    fun `other pages keep the line that says what to do`() {
        show(Page.TASKS)
        compose.onAllNodes(hasText("No phone data yet", substring = true)).assertCountEquals(1)
    }
}
