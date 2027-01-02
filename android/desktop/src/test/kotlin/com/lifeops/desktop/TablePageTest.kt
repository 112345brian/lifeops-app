package com.lifeops.desktop

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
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
