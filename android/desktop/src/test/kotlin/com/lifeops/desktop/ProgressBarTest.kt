package com.lifeops.desktop

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.ui.ProgressCard
import com.lifeops.briefing.ui.LifeOpsTheme
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ProgressBarTest {
    @Test
    fun `only filling the bar says the task is all done`() = runComposeUiTest {
        val set = mutableListOf<Pair<Long, Boolean>>()
        setContent { LifeOpsTheme { ProgressCard(0, 3_600_000) { millis, full -> set += millis to full } } }
        val bar = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        bar.performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        waitForIdle()
        bar.performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        waitForIdle()
        assertEquals(listOf(1_800_000L to false, 3_600_000L to true), set)
    }
}
