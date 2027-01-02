package com.lifeops.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.lifeops.briefing.ui.FormIcons
import com.lifeops.briefing.ui.FormSection
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.SectionBar
import com.lifeops.briefing.ui.rememberOpenSections
import org.junit.Assert.assertTrue
import org.junit.Test

/** A section that is on shows its icon, not a blank disc. */
class SectionBarTest {
    private fun iconPixels(dark: Boolean): Int {
        var ink = Color.Unspecified
        val scene = ImageComposeScene(64, 64, Density(1f)) {
            LifeOpsTheme(darkTheme = dark) {
                ink = MaterialTheme.colorScheme.onPrimary
                Surface {
                    val sections = listOf(FormSection("notes", "Notes", FormIcons.Notes, true))
                    SectionBar(sections, rememberOpenSections("t", sections))
                }
            }
        }
        try {
            scene.render(0)
            val pixels = scene.render(1_000_000_000).toComposeImageBitmap().toPixelMap()
            return (0 until 64).sumOf { x -> (0 until 64).count { y -> pixels[x, y].toArgb() == ink.toArgb() } }
        } finally {
            scene.close()
        }
    }

    @Test
    fun `the checked icon shows in light`() = assertTrue(iconPixels(false) > 20)

    @Test
    fun `the checked icon shows in dark`() = assertTrue(iconPixels(true) > 20)
}
