package com.lifeops.briefing

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** The picker previews and the weather card follow the shared widget tokens. */
class WidgetSurfaceTest {

    @Test
    fun previewSurfaces_useTheSharedCorners_andNoBlue() {
        val radii = mapOf(
            "bg" to WIDGET_OUTER_RADIUS_DP, "board_bg" to WIDGET_OUTER_RADIUS_DP,
            "solo_bg" to WIDGET_OUTER_RADIUS_DP, "tile_bg" to WIDGET_INNER_RADIUS_DP,
            "watch_bg" to WIDGET_INNER_RADIUS_DP,
        )
        for ((name, radius) in radii) {
            val xml = File("src/main/res/drawable/widget_preview_$name.xml").readText()
            assertTrue(name, xml.contains("android:radius=\"${radius}dp\""))
            assertTrue(name, !xml.contains("#0A3D91"))
        }
    }

    @Test
    fun newsPreview_isOneSharedPanel() {
        val xml = File("src/main/res/layout/widget_preview_news.xml").readText()
        assertTrue(xml.contains("widget_preview_solo_bg"))
        assertTrue(!xml.contains("#CFDAF2"))
    }

    @Test
    fun compactWeather_hasNoTextUnderTheMinimum() {
        for (size in listOf(COMPACT_WEATHER_UNIT_SP, COMPACT_WEATHER_HILO_SP, COMPACT_WEATHER_CONDITION_SP)) {
            assertTrue(size >= WIDGET_MIN_TEXT_SP)
        }
    }
}
