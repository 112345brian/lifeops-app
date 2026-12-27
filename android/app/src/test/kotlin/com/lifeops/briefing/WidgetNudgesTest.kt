package com.lifeops.briefing

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.rules.RuleState
import com.lifeops.briefing.rules.RuledRoutines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetNudgesTest {
    private val state = BriefingState.empty().copy(
        attentionState = "ok", attentionLabel = "OK", partnerDaysSince = 9, nudges = listOf("Call someone", "Cook"),
    )

    private fun render(
        size: DpSize, config: WidgetDisplayConfig = WidgetDisplayConfig.default(),
        labels: Map<String, String> = emptyMap(), shows: List<String> = emptyList(), hides: List<String> = emptyList(),
    ) = runGlanceAppWidgetUnitTest {
        setAppWidgetSize(size)
        provideComposable { BriefingContent(state, NextTasksState.empty(), config, ruleLabels = labels) }
        shows.forEach { onNode(hasText(it, true)).assertExists() }
        hides.forEach { onNode(hasText(it, true)).assertDoesNotExist() }
    }

    @Test
    fun `nudges show on a roomy widget and not on a small one`() {
        render(DpSize(300.dp, 500.dp), shows = listOf("Call someone", "Cook"))
        render(DpSize(120.dp, 100.dp), hides = listOf("Call someone"))
    }

    @Test
    fun `nudges take only spare room`() {
        val sections = listOf(WidgetSection.GYM_RING)
        assertEquals(0, nudgeLineCount(WidgetSizeBucket.LARGE, 300, 10, sections, 2))
        assertEquals(1, nudgeLineCount(WidgetSizeBucket.LARGE, 300, 25, sections, 2))
        assertEquals(2, nudgeLineCount(WidgetSizeBucket.LARGE, 500, 500, sections, 5))
        assertEquals(1, nudgeLineCount(WidgetSizeBucket.MEDIUM, 200, 0, sections, 2))
        assertEquals(0, nudgeLineCount(WidgetSizeBucket.MEDIUM, 200, 0, listOf(WidgetSection.WEATHER), 2))
        assertEquals(0, nudgeLineCount(WidgetSizeBucket.SMALL, 100, 500, sections, 2))
    }

    @Test
    fun `a script label replaces the social tile's words`() {
        render(DpSize(300.dp, 500.dp), labels = mapOf("partner" to "Away"), shows = listOf("9d", "AWAY"))
    }

    @Test
    fun `tile words are short and blank ones ignored`() {
        assertEquals("REST DAY\u2026", tileWord("rest day and more"))
        assertEquals("HEAVY LEGS\u2026", tileWord("Heavy legs day"))
        assertEquals("PLAN THE\u2026", tileWord("Plan the Saturday"))
        assertEquals("EXACTLY 12ch".uppercase(), tileWord("exactly 12ch"))
        assertEquals("SUPERCALIFR\u2026", tileWord("supercalifragilistic"))
        assertNull(tileWord("  "))
        assertNull(tileWord(null))
    }

    @Test
    fun `only the script's own words become widget labels`() {
        val builtin = mapOf("gym" to RuleState(true, false), "partner" to RuleState(false, false))
        val ruled = RuledRoutines(builtin + ("gym" to RuleState(false, false, label = "Rest day")), builtin)
        assertEquals(mapOf("gym" to "Rest day"), ruled.labels())
    }
}
