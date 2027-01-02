package com.lifeops.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.ui.LifeOpsTheme
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class TablePageTest {
    private val calls = mutableListOf<Pair<String, Any?>>()
    private val commands = Proxy.newProxyInstance(
        TaskCommands::class.java.classLoader, arrayOf(TaskCommands::class.java),
    ) { self, method, args ->
        // Compose compares the commands between frames, which is not a call to count.
        when (method.name) {
            "equals" -> self === args?.get(0)
            "hashCode" -> System.identityHashCode(self)
            else -> { calls += method.name to args?.get(0); null }
        }
    } as TaskCommands

    private val essay = SyncTask("a", "Essay", 1_800_000, earliestStartEpochMillis = 0)

    private fun ComposeUiTest.table(tasks: List<SyncTask>, width: Int = 900, fontScale: Float = 1f) {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                LifeOpsTheme {
                    Box(Modifier.requiredSize(width.dp, 600.dp)) {
                        TablePage(tasks, commands, WorkHours(Duration.ofHours(2)),
                            Instant.parse("2027-01-04T12:00:00Z"), emptyList()) {}
                    }
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun `the title shows on first open and stays while the other columns scroll`() = runComposeUiTest {
        table(listOf(essay))
        onNodeWithText("Title").assertIsDisplayed()
        onNodeWithText("Essay").assertIsDisplayed()
        onNodeWithTag(TABLE_TAG).performKeyInput { pressKey(Key.MoveEnd) }
        waitForIdle()
        onNodeWithText("Source").assertIsDisplayed()
        onNodeWithText("Done").assertIsDisplayed()
        onNodeWithText("Essay").assertIsDisplayed()
        onNodeWithTag(TABLE_TAG).performKeyInput { pressKey(Key.MoveHome) }
        waitForIdle()
        onNodeWithText("Essay").assertIsDisplayed()
    }

    @Test
    fun `the done box and the fold triangle say what they are`() = runComposeUiTest {
        table(listOf(essay.copy(id = "w", title = "Move").withPart("a"), essay))
        onNodeWithContentDescription("Done: Move")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff().assertHeightIsAtLeast(24.dp).assertWidthIsAtLeast(24.dp)
        onNodeWithContentDescription("Hide what Move waits for")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHeightIsAtLeast(24.dp).assertWidthIsAtLeast(24.dp)
            .performClick()
        onNodeWithContentDescription("Show what Move waits for").assertExists()
        // The row is folded away; its name still shows in the Waits for cell.
        onNodeWithContentDescription("Done: Essay").assertDoesNotExist()
    }

    @Test
    fun `large text in a narrow window wraps the toolbar instead of squeezing the filter`() = runComposeUiTest {
        table(listOf(essay), width = 640, fontScale = 1.5f)
        val filter = onNodeWithTag(TABLE_FILTER_TAG).getUnclippedBoundsInRoot()
        assertTrue("${filter.width}", filter.width >= 320.dp)
        assertTrue("${filter.height}", filter.height < 110.dp)
        onNodeWithText("Essay").assertIsDisplayed()
    }

    @Test
    fun `the keyboard finishes and re-dates`() = runComposeUiTest {
        val tasks = listOf(SyncTask("a", "Essay", 1_800_000, earliestStartEpochMillis = 0))
        setContent {
            LifeOpsTheme {
                TablePage(tasks, commands, WorkHours(Duration.ofHours(2)),
                    Instant.parse("2027-01-04T12:00:00Z"), emptyList()) {}
            }
        }
        waitForIdle()
        onNodeWithTag(TABLE_TAG).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.D) }
            withKeyDown(Key.CtrlLeft) { pressKey(Key.DirectionRight) }
        }
        waitForIdle()
        assertEquals(listOf("completeAll", "changeAll"), calls.map { it.first })
        assertEquals(listOf("a"), calls.first().second)
    }
}
