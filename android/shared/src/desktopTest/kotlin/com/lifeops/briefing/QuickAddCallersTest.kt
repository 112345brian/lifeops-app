package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A read line's start date is easy to drop: every place that reads one must use it. */
class QuickAddCallersTest {
    /** Reads only the due date out of a title, to offer it. */
    private val dueOnly = setOf("Suggestions.kt")

    /** Hands the whole line on; VoiceActions saves it, and is listed here. */
    private val passesOn = setOf("VoiceCommand.kt", "QuickAdd.kt")

    @Test fun `every reader of a line uses its start date`() {
        val android = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val readers = listOf("app/src/main", "desktop/src/main", "shared/src").flatMap { root ->
            File(android, root).walk().filter { it.extension == "kt" && "Test" !in it.path }.toList()
        }.filter { file ->
            val text = file.readText()
            "parseQuickAdd(" in text || "tasks.QuickAdd\n" in text.replace("\r", "")
        }.filter { it.name !in dueOnly + passesOn }
        assertTrue(readers.map { it.name }.toString(), readers.size >= 4)
        assertEquals(emptyList<String>(), readers.filter { "startAt" !in it.readText() }.map { it.name })
    }
}
