package com.lifeops.briefing

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetVisualsTest {

    @Test
    fun gymRingTrack_showsOnBothLightAndDarkScreen() {
        // Sign.Screen's day and night colours.
        for (screen in listOf(Color(0xFFECEEEA), Color(0xFF121417))) {
            val track = GYM_RING_SCREEN_TRACK.compositeOver(screen)
            val (hi, lo) = listOf(track.luminance(), screen.luminance()).sortedDescending()
            assertTrue("track is faint on $screen", (hi + 0.05f) / (lo + 0.05f) >= 1.5f)
        }
    }

    @Test
    fun gaplessPreviews_haveNoRoundedTiles() {
        // Rounded tiles that touch leave dark notches between them.
        for (name in listOf("combo", "strip", "strip_tall")) {
            val xml = preview(name)
            assertFalse(name, xml.contains("widget_preview_tile_bg"))
            assertFalse(name, xml.contains("widget_preview_weather_bg"))
        }
    }

    @Test
    fun comboPreview_keepsTemperatureOnOneLine() {
        val temperature = preview("combo").split("<TextView")
            .single { it.contains("@string/widget_preview_weather_temp") }
        assertTrue(temperature.contains("android:maxLines=\"1\""))
        assertFalse(temperature.contains("android:layout_width=\"0dp\""))
    }

    private fun preview(name: String) = File("src/main/res/layout/widget_preview_$name.xml").readText()
}
