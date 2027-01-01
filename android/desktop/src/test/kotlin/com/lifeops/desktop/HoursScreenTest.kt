package com.lifeops.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.hourSets
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.scheduling.listChange
import com.lifeops.briefing.scheduling.nameChange
import com.lifeops.briefing.scheduling.scriptChange
import com.lifeops.briefing.scheduling.weekChange
import com.lifeops.briefing.ui.HourChips
import com.lifeops.briefing.ui.HourWheel
import com.lifeops.briefing.ui.HoursScreen
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.ScriptDocs
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.LocalDate

@OptIn(ExperimentalTestApi::class)
class HoursScreenTest {
    private val today = LocalDate.parse("2027-01-04")
    private val sample = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }.resolve("samples/third-friday-hours.js").readText()
    private val start = nameChange("w", "Work") + weekChange("w", "weekdays 09:00-17:00") +
        nameChange("e", "Evenings") + weekChange("e", "daily 18:00-22:00") +
        ("default" to "w") + listChange("Chores", "@e") + ("max" to "240") + ("max:6" to "60") +
        ("off:2027-01-18" to "1") + ("set:w:date:2027-01-11" to "off")
    private val written = mutableListOf<Map<String, String>>()

    @Composable
    private fun Screen(values: Map<String, String> = start, first: String? = null, width: Int = 400) = LifeOpsTheme(darkTheme = true) {
        val stored = remember { mutableStateMapOf<String, String>().apply { putAll(values) } }
        var open by remember { mutableStateOf(first) }
        Surface {
            Column(Modifier.width(width.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
                HoursScreen(
                    hours = WorkHours(Duration.ofHours(3)).including(hourSets(stored.toMap())),
                    lists = listOf("Chores"), tasks = listOf("Laundry" to "@w"), routines = listOf("Gym" to "@w,@e"),
                    today = today, open = open, onOpen = { open = it },
                    onChange = { written += it; stored.putAll(it) },
                    pickScript = { ScriptButton(it) },
                )
            }
        }
    }

    private fun ComposeUiTest.press(label: String) {
        val node = onNodeWithText(label)
        // A dialog's buttons sit in nothing that scrolls.
        runCatching { node.performScrollTo() }
        node.performClick()
        waitForIdle()
    }

    @Test
    fun `a wide screen shows the list and a set side by side`() = runComposeUiTest {
        setContent { Screen(width = 900) }
        onNodeWithText("Mon-Fri 9 AM-5 PM").assertExists()
        onNodeWithText("Dates").assertExists()
        onNodeWithText("‹ All hours").assertDoesNotExist()
    }

    @Test
    fun `the list opens a set and deleting it asks first, naming what uses it`() = runComposeUiTest {
        setContent { Screen() }
        onNodeWithText("Mon-Fri 9 AM-5 PM").performClick()
        waitForIdle()
        press("⋮")
        onNodeWithText("Delete").performClick()
        waitForIdle()
        onNodeWithText("Used by: Default, Laundry, Gym").assertExists()
        press("Cancel")
        assertEquals(emptyList<Map<String, String>>(), written)
        press("⋮")
        onNodeWithText("Delete").performClick()
        waitForIdle()
        onNodeWithText("Delete").performClick()
        waitForIdle()
        assertEquals(listOf(mapOf("set:w:name" to "", "default" to "")), written)
        onNodeWithText("+ New").assertExists()
    }

    @Test
    fun `a new set asks a name and starts Monday to Friday`() = runComposeUiTest {
        setContent { Screen(emptyMap()) }
        press("+ New")
        onNodeWithText("OK").assertExists()
        onNodeWithText("Name").performTextInput("School")
        press("OK")
        assertEquals("School", written.single().values.first())
        // It opens where it was made, with the week filled in.
        onNodeWithText("‹ All hours").assertExists()
        assertEquals(5, onAllNodesWithText("9 AM-5 PM").fetchSemanticsNodes().size)
    }

    @Test
    fun `weekdays picked together are set once`() = runComposeUiTest {
        setContent { Screen(first = "w") }
        press("×")
        onAllNodesWithText("Remove").also { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        waitForIdle()
        assertEquals((1..5).associate { "set:w:day:$it" to "" }, written.single())
        press("Sa")
        onAllNodesWithText("+ Time")[0].performScrollTo().performClick()
        waitForIdle()
        assertEquals((1..6).associate { "set:w:day:$it" to "09:00-17:00" }, written.last())
    }

    @Test
    fun `a date and a script are only removed once confirmed`() = runComposeUiTest {
        setContent { Screen(start + scriptChange("w", sample, "third-friday-hours.js"), first = "w") }
        onNodeWithText("third-friday-hours.js").assertExists()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Fri Jan 15").fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText("Remove")[0].performScrollTo().performClick()
        press("Cancel")
        onAllNodesWithText("Remove")[1].performScrollTo().performClick()
        press("Cancel")
        assertEquals(emptyList<Map<String, String>>(), written)
        onAllNodesWithText("Remove")[1].performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Remove script?").assertExists()
        onAllNodesWithText("Remove").also { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        waitForIdle()
        assertEquals(listOf(scriptChange("w", "")), written)
    }

    @Test
    fun `a time is only removed once confirmed`() = runComposeUiTest {
        setContent { Screen(first = "w") }
        press("×")
        onNodeWithText("Remove time?").assertExists()
        press("Cancel")
        assertEquals(emptyList<Map<String, String>>(), written)
        press("×")
        onAllNodesWithText("Remove").also { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        waitForIdle()
        assertEquals((1..5).associate { "set:w:day:$it" to "" }, written.last())
    }

    @Test
    fun `a script that fails says so`() = runComposeUiTest {
        setContent { Screen(start + scriptChange("w", "function hours(day) {", "bad.js"), first = "w") }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("SyntaxError", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `hours typed before show as a chip of their own`() = runComposeUiTest {
        var picked: String? = null
        setContent {
            LifeOpsTheme { HourChips(hourSets(start), "mon 09:00-10:00", { picked = it }) }
        }
        onNodeWithText("mon 9 AM-10 AM").assertIsSelected()
        onNodeWithText("mon 9 AM-10 AM").performClick()
        assertEquals(null, picked)
        press("Work")
        assertEquals("@w", picked)
    }

    @Test
    fun `the wheel picks one row and leaves typed hours until another is tapped`() = runComposeUiTest {
        var picked: String? = null
        setContent {
            LifeOpsTheme { HourWheel(hourSets(start), "mon 09:00-10:00", { picked = it }) }
        }
        waitForIdle()
        onNodeWithText("mon 9 AM-10 AM").assertIsSelected()
        assertEquals(null, picked)
        press("Any time")
        assertEquals(com.lifeops.briefing.scheduling.ANY_TIME, picked)
    }

    @Test
    fun `the hours screens render`() {
        val out = File("build/screens").apply { mkdirs() }
        val values = start + scriptChange("w", sample, "third-friday-hours.js")
        for ((name, width, height, open) in listOf(
            Shot("hours-phone", 380, 1300, null), Shot("hours-set-phone", 380, 1500, "w"),
            Shot("hours-desktop", 960, 1000, null), Shot("hours-set-desktop", 960, 1200, "w"),
        )) {
            val scene = ImageComposeScene(width, height, Density(1f)) { Screen(values, open, width) }
            try {
                scene.render()
                // The script's dates are worked out off the UI thread.
                Thread.sleep(1_500)
                scene.render(1_600_000_000)
                val png = scene.render(2_000_000_000).encodeToData(EncodedImageFormat.PNG)!!.bytes
                File(out, "$name.png").writeBytes(png)
                assertTrue(png.size > 1_000)
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun `the script docs render`() {
        val scene = ImageComposeScene(380, 3200, Density(1f)) {
            LifeOpsTheme(darkTheme = true) { Surface { ScriptDocs(Modifier.padding(16.dp)) } }
        }
        try {
            val png = scene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
            File("build/screens").apply { mkdirs() }.resolve("hours-docs.png").writeBytes(png)
            assertTrue(png.size > 1_000)
        } finally {
            scene.close()
        }
    }

    private data class Shot(val name: String, val width: Int, val height: Int, val open: String?)
}
