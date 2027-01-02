package com.lifeops.briefing.data

import org.junit.Assert.assertFalse
import org.json.JSONException
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import com.lifeops.briefing.PlatformTest

/** org.json.JSONObject is the real Android stub jar on the unit-test
 * classpath (throws "not mocked" on every call) unless run under
 * Robolectric, same as BriefingStateTest/NextTasksStateTest. */
class WidgetDisplayConfigTest : PlatformTest() {

    @Test
    fun defaultRoundTripsThroughJson() {
        val config = WidgetDisplayConfig.default()

        // Dots pinned first, then the next tasks, so a glance finds them -- NOT raw
        // WidgetSection.entries declaration order, which would silently
        // reshuffle every never-configured widget's default layout.
        assertEquals(
            listOf(
                WidgetSection.SEVERITY_DOTS, WidgetSection.UP_NEXT, WidgetSection.BRIEFING_PARAGRAPH,
                WidgetSection.GYM_RING, WidgetSection.MONEY_TILE, WidgetSection.COURSEWORK_TILE,
                WidgetSection.SLEEP_TILE, WidgetSection.WEATHER, WidgetSection.SOCIAL,
                WidgetSection.TODAY_EVENTS, WidgetSection.NOTABLE_EVENTS, WidgetSection.NEWS,
            ),
            config.sectionOrder,
        )
        assertEquals(WidgetSection.entries.toSet(), config.sectionOrder.toSet())
        assertEquals(setOf(WidgetSection.NEWS), config.hiddenSections)
        assertEquals(1.0f, config.scale)
        assertEquals(null, config.maxTasksOverride)
        assertEquals(MoneyDisplayMode.YNAB_CURRENT, config.moneyDisplayMode)
        assertEquals("Fun", config.ynabCategoryName)
        assertEquals(config, WidgetDisplayConfig.fromJson(config.toJson()))
    }

    @Test
    fun fullyPopulatedConfigRoundTripsThroughJson() {
        val config = WidgetDisplayConfig(
            sectionOrder = listOf(
                WidgetSection.UP_NEXT, WidgetSection.SEVERITY_DOTS, WidgetSection.GYM_RING,
                WidgetSection.MONEY_TILE, WidgetSection.COURSEWORK_TILE, WidgetSection.WEATHER,
                WidgetSection.SLEEP_TILE, WidgetSection.SOCIAL,
                WidgetSection.BRIEFING_PARAGRAPH, WidgetSection.TODAY_EVENTS, WidgetSection.NOTABLE_EVENTS,
                WidgetSection.NEWS,
            ),
            hiddenSections = setOf(WidgetSection.SEVERITY_DOTS, WidgetSection.TODAY_EVENTS),
            scale = 1.2f,
            maxTasksOverride = 5,
            moneyAppPackage = WidgetDisplayConfig.TAP_TARGET_PANEL,
            gymAppPackage = "gym.pkg",
            weatherAppPackage = "weather.pkg",
            moneyDisplayMode = MoneyDisplayMode.PROJECTED,
            ynabCategoryName = "Eating Out",
        )

        assertEquals(config, WidgetDisplayConfig.fromJson(config.toJson()))
    }

    @Test(expected = JSONException::class)
    fun malformedJsonPropagatesForTheCallerToHandle() {
        // fromJson doesn't swallow parse errors internally -- same contract
        // as BriefingState/NextTasksState.fromJson, whose callers (e.g.
        // BriefingWidget.provideGlance) wrap the call in their own
        // try/catch and fall back to default() rather than this class
        // silently masking a corrupt persisted blob.
        WidgetDisplayConfig.fromJson("not json")
    }

    @Test
    fun unknownSectionNameIsDroppedNotThrown() {
        // Simulates an older/newer app version's section this build doesn't
        // recognize (e.g. a renamed or removed enum value) -- must degrade
        // gracefully, not blank the whole widget.
        val raw = """{"sectionOrder": ["GYM_RING", "SOME_FUTURE_SECTION", "UP_NEXT"],
                       "hiddenSections": [], "scale": 1.0}"""

        val config = WidgetDisplayConfig.fromJson(raw)

        assertEquals(listOf(WidgetSection.GYM_RING, WidgetSection.UP_NEXT),
            config.sectionOrder.filter { it == WidgetSection.GYM_RING || it == WidgetSection.UP_NEXT })
        assertEquals(true, config.sectionOrder.none { it.name == "SOME_FUTURE_SECTION" })
    }

    @Test
    fun sectionMissingFromPersistedOrderIsAppendedAtEnd() {
        // A section added to WidgetSection after this config was saved
        // shouldn't vanish -- it should just show up at the end, not require
        // re-configuring every existing widget instance.
        val raw = """{"sectionOrder": ["UP_NEXT"], "hiddenSections": [], "scale": 1.0}"""

        val config = WidgetDisplayConfig.fromJson(raw)

        assertEquals(WidgetSection.UP_NEXT, config.sectionOrder.first())
        assertEquals(WidgetSection.entries.toSet(), config.sectionOrder.toSet())
    }

    @Test
    fun maxTasksOverrideIsNullWhenAbsent() {
        val config = WidgetDisplayConfig.fromJson("""{"sectionOrder": [], "hiddenSections": [], "scale": 1.0}""")

        assertEquals(null, config.maxTasksOverride)
    }

    @Test
    fun missingScaleUsesNeutralUserScale() {
        val config = WidgetDisplayConfig.fromJson("""{"sectionOrder": [], "hiddenSections": []}""")

        assertEquals(1.0f, config.scale)
    }

    @Test
    fun missingOrUnknownMoneyDisplayModeUsesCurrentYnab() {
        val missing = WidgetDisplayConfig.fromJson("""{"sectionOrder": [], "hiddenSections": []}""")
        val unknown = WidgetDisplayConfig.fromJson(
            """{"sectionOrder": [], "hiddenSections": [], "moneyDisplayMode": "NOPE"}""")

        assertEquals(MoneyDisplayMode.YNAB_CURRENT, missing.moneyDisplayMode)
        assertEquals(MoneyDisplayMode.YNAB_CURRENT, unknown.moneyDisplayMode)
    }

    @Test
    fun scaleIsClampedToTheConfigScreensSliderRange() {
        // A corrupted or hand-edited persisted blob must not flow an
        // out-of-range scale unclamped into every font/icon size
        // calculation in BriefingWidget.kt.
        val tooLarge = WidgetDisplayConfig.fromJson(
            """{"sectionOrder": [], "hiddenSections": [], "scale": 50.0}""")
        val tooSmall = WidgetDisplayConfig.fromJson(
            """{"sectionOrder": [], "hiddenSections": [], "scale": 0.01}""")

        assertEquals(WidgetDisplayConfig.MAX_SCALE, tooLarge.scale)
        assertEquals(WidgetDisplayConfig.MIN_SCALE, tooSmall.scale)
    }

    @Test
    fun comboGridDefaultIsFocusedButSupportsAdditionalCompactCells() {
        val config = WidgetDisplayConfig.comboGrid()

        assertEquals(true, config.comboGrid)
        assertEquals(
            listOf(
                WidgetSection.WEATHER, WidgetSection.GYM_RING, WidgetSection.NOTABLE_EVENTS,
                WidgetSection.MONEY_TILE, WidgetSection.SOCIAL,
            ),
            config.sectionOrder.take(5),
        )
        assertEquals(false, WidgetSection.GYM_RING in config.hiddenSections)
        assertEquals(true, WidgetSection.COURSEWORK_TILE in config.hiddenSections)
        assertEquals(true, WidgetSection.SLEEP_TILE in config.hiddenSections)
        assertEquals(true, WidgetSection.GYM_RING in WidgetDisplayConfig.COMBO_GRID_SUPPORTED_SECTIONS)
        assertEquals(true, WidgetSection.SLEEP_TILE in WidgetDisplayConfig.COMBO_GRID_SUPPORTED_SECTIONS)
    }

    @Test
    fun newsIsHiddenInEveryDefault() {
        val defaults = listOf(WidgetDisplayConfig.default(), WidgetDisplayConfig.comboGrid(), WidgetDisplayConfig.strip(),
            WidgetDisplayConfig.singleStat(WidgetSection.WEATHER))
        defaults.forEach { assertTrue(WidgetSection.NEWS in it.hiddenSections) }
    }

    @Test
    fun savedConfigFromBeforeNewsKeepsItHidden() {
        val old = """{"sectionOrder":["WEATHER","GYM_RING"],"hiddenSections":[],"comboGrid":true}"""
        assertTrue(WidgetSection.NEWS in WidgetDisplayConfig.fromJson(old).hiddenSections)
    }

    @Test
    fun turnedOnNewsStaysOnAfterSaving() {
        val on = WidgetDisplayConfig.comboGrid().let { it.copy(hiddenSections = it.hiddenSections - WidgetSection.NEWS) }
        assertTrue(WidgetSection.NEWS !in WidgetDisplayConfig.fromJson(on.toJson()).hiddenSections)
    }

    @Test
    fun turningNewsOnMovesItUpSoThatItIsSeen() {
        val combo = WidgetDisplayConfig.comboGrid()
        val order = WidgetDisplayConfig.withNewsUp(combo.sectionOrder, combo.hiddenSections)
        assertEquals(listOf(WidgetSection.WEATHER, WidgetSection.NEWS, WidgetSection.GYM_RING), order.take(3))
        assertEquals(combo.sectionOrder.toSet(), order.toSet())
        assertEquals(combo.sectionOrder.size, order.size)
    }

    @Test fun onlyAComboGridWithNewsOnShowsAHeadline() {
        fun WidgetDisplayConfig.withNews() = copy(hiddenSections = hiddenSections - WidgetSection.NEWS)
        assertTrue(WidgetDisplayConfig.comboGrid().withNews().showsHeadline)
        assertFalse(WidgetDisplayConfig.comboGrid().showsHeadline)
        assertFalse(WidgetDisplayConfig.strip().withNews().showsHeadline)
        assertFalse(WidgetDisplayConfig.default().withNews().showsHeadline)
    }
}
