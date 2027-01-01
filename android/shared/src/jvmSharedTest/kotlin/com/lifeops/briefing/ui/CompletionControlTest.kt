package com.lifeops.briefing.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Marking something done is [RoundCheck], a circle, everywhere. A square box is only for
 * picking things and switching settings on, and each of those is counted here. A new one
 * fails this test: if it finishes something, use RoundCheck; if it does not, add it.
 */
class CompletionControlTest {
    private val square = Regex("""\b(TriState)?Check[Bb]ox\(|\bTickBox\(|Role\.Checkbox|[☐☑]""")

    private val allowed = mapOf(
        // The circle itself, which is a checkbox to a screen reader.
        "TodayComponents.kt" to 1,
        // Picking several tasks.
        "TaskListParts.kt" to 2,
        // What the calendar shows.
        "CalendarBoard.kt" to 1,
        // Days of the week in a set of hours.
        "HoursScreen.kt" to 1,
        // Settings.
        "SettingsScreen.kt" to 4,
        "SettingsAlerts.kt" to 2,
        "DailyBriefingPage.kt" to 1,
        "BoardFields.kt" to 3,
        // The task editors still tick with a box; lower these to nothing once they use RoundCheck.
        "TaskEditor.kt" to 2,
        "TaskForm.kt" to 1,
    )

    @Test fun noSquareBoxFinishesAnything() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val sources = listOf("app", "shared", "desktop").flatMap { module ->
            File(root, "$module/src").walk()
                .filter { it.extension == "kt" && !it.path.contains("Test${File.separator}") && !it.path.contains("${File.separator}test${File.separator}") }
                .toList()
        }
        assertTrue("no sources found under $root", sources.any { it.name == "TodayComponents.kt" })
        val wrong = sources.mapNotNull { file ->
            val found = file.readLines().filterNot { it.trimStart().startsWith("import ") }.sumOf { square.findAll(it).count() }
            "${file.name}: $found square boxes, ${allowed[file.name] ?: 0} allowed".takeIf { found > (allowed[file.name] ?: 0) }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }
}
