package com.lifeops.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The daily maximum is synced and counted in by `including`. A caller that puts
 * the device's own number back over it would plan against a maximum no screen shows.
 */
class HoursCallersTest {
    private val android = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private val sources = listOf("app", "desktop", "shared").flatMap { module ->
        File(android, "$module/src").walk().filter {
            it.extension == "kt" && !it.path.replace('\\', '/').contains(Regex("/src/\\w*[tT]est/"))
        }.toList()
    }.also { assertTrue(it.size > 50) }

    private fun naming(pattern: String) =
        sources.filter { Regex(pattern).containsMatchIn(it.readText()) }.map { it.name }.sorted()

    @Test
    fun `only the query override and the editor replace the maximum`() {
        assertEquals(listOf("HourSets.kt", "Limits.kt", "McpServer.kt", "WorkHours.kt", "HoursScreen.kt", "WaysOut.kt").sorted(),
            naming("""copy\(\s*(perDay|weekly) ="""))
    }

    @Test
    fun `only the device's own store reads its old maximum`() {
        assertEquals(listOf("DesktopSettings.kt", "LocalTasksRefresh.kt"), naming("""["(]hoursPerDay|KEY_HOURS\b"""))
    }

    @Test
    fun `every reader of the device's hours counts the synced ones in`() {
        // `.workHours` is the desktop's own file; each use goes through `including` where it is read.
        val bare = sources.flatMap { file ->
            file.readLines().filter { "config.workHours" in it && ".including(" !in it && "val hours = config.workHours" !in it }
                .map { "${file.name}: ${it.trim()}" }
        }
        assertEquals(emptyList<String>(), bare)
    }
}
