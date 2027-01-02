package com.lifeops.briefing

import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.daily.NewsItem
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.WidgetSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.lifeops.briefing.ui.MONEY_SOLO_OK_ACCENT
import com.lifeops.briefing.ui.MONEY_SOLO_WATCH_ACCENT

/** The layout model the home screen widget and the setup preview both draw. */
class WidgetLayoutModelTest {
    private fun cells(vararg sections: WidgetSection) = sections.map { ComboCell(it) }
    private val strip = DpSize(250.dp, 56.dp)
    private val tallStrip = DpSize(250.dp, 150.dp)

    private fun partner(perDays: Int) =
        RoutineEntity("partner", "Partner", 1, perDays, RoutineEntity.ANCHOR_SINCE_LAST, RoutineEntity.ON_DUE_NOTIFY)

    @Test fun socialColourFollowsTheSavedCadence() {
        fun status(cadence: SocialCadence) =
            socialStatPresentation(SocialItem("", "PARTNER", SocialMetric(10, null, cadence.partner))).accent
        assertEquals(MONEY_SOLO_WATCH_ACCENT, status(SocialCadence()))
        assertEquals(MONEY_SOLO_OK_ACCENT, status(socialCadence(listOf(partner(14)))))
    }

    @Test fun missingOrUnreadableRoutineFallsBackToDefault() {
        assertEquals(SocialCadence(), socialCadence(emptyList()))
        assertEquals(SocialCadence(), socialCadence(listOf(partner(14).copy(anchor = "nonsense"))))
    }

    @Test fun dotsRideTheBadgeOnlyWhenFirst() {
        val first = sectionPlan(listOf(WidgetSection.SEVERITY_DOTS, WidgetSection.WEATHER), emptySet())
        assertTrue(first.dotsInline)
        assertEquals(listOf(WidgetSection.WEATHER), first.sections)
        val later = sectionPlan(listOf(WidgetSection.WEATHER, WidgetSection.SEVERITY_DOTS), emptySet())
        assertFalse(later.dotsInline)
        assertEquals(listOf(WidgetSection.WEATHER, WidgetSection.SEVERITY_DOTS), later.sections)
    }

    @Test fun stripShowsItsSecondRowOnlyWithRoomAndSomethingToSay() {
        val all = cells(WidgetSection.MONEY_TILE, WidgetSection.NOTABLE_EVENTS)
        assertFalse(comboBoard(all, strip, stripLayout = true, hasNudges = false)!!.eventRow)
        assertTrue(comboBoard(all, tallStrip, stripLayout = true, hasNudges = false)!!.eventRow)
        val quiet = cells(WidgetSection.MONEY_TILE)
        assertFalse(comboBoard(quiet, tallStrip, stripLayout = true, hasNudges = false)!!.eventRow)
        assertTrue(comboBoard(emptyList(), strip, stripLayout = true, hasNudges = true)!!.eventRow)
        assertNull(comboBoard(emptyList(), strip, stripLayout = false, hasNudges = true))
    }

    @Test fun newsCellOnlyWithAHeadline() {
        val config = WidgetDisplayConfig.comboGrid().copy(
            hiddenSections = WidgetSection.entries.filter { it != WidgetSection.NEWS }.toSet(),
        )
        fun news(headline: NewsItem?) = comboCells(BriefingState.empty(), NextTasksState.empty(), config,
            ComboLayout.WIDE_4X2, emptyMap(), SocialCadence(), temperatureF = null, headline = headline)
        assertTrue(news(null).isEmpty())
        val story = NewsItem("kagi", "Kagi News", "Bridge reopens", "https://e.test/a", null)
        assertEquals(story, news(story).single().headline)
    }

    @Test fun aSmallSquareStillShowsTheHeadline() {
        val board = comboBoard(
            cells(WidgetSection.WEATHER, WidgetSection.NEWS, WidgetSection.MONEY_TILE, WidgetSection.GYM_RING),
            DpSize(180.dp, 180.dp), stripLayout = false, hasNudges = false,
        )!!
        val column = board.row.single() as ComboNode.Column
        assertEquals(WidgetSection.NEWS, (column.children.first() as ComboNode.Cell).cell.section)
    }

    @Test fun aStripHasNoRoomForAHeadline() {
        val config = WidgetDisplayConfig.strip().let { it.copy(hiddenSections = it.hiddenSections - WidgetSection.NEWS) }
        val story = NewsItem("kagi", "Kagi News", "Bridge reopens", "https://e.test/a", null)
        val cells = comboCells(BriefingState.empty(), NextTasksState.empty(), config, ComboLayout.STRIP_4X1,
            emptyMap(), SocialCadence(), temperatureF = 70, headline = story)
        assertFalse(cells.any { it.section == WidgetSection.NEWS })
    }

    @Test fun compactSquarePutsWeatherOverMoneyAndGym() {
        val board = comboBoard(
            cells(WidgetSection.SLEEP_TILE, WidgetSection.GYM_RING, WidgetSection.MONEY_TILE, WidgetSection.WEATHER),
            DpSize(180.dp, 180.dp), stripLayout = false, hasNudges = false,
        )!!
        val column = board.row.single() as ComboNode.Column
        assertEquals(WidgetSection.WEATHER, (column.children[0] as ComboNode.Cell).cell.section)
        assertEquals(
            listOf(WidgetSection.MONEY_TILE, WidgetSection.GYM_RING),
            (column.children[1] as ComboNode.Row).children.map { (it as ComboNode.Cell).cell.section },
        )
    }
}
