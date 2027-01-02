package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** "+name" in a line is lost silently if a reader neither offers the wholes nor links the new task. */
class PartOfCallersTest {
    /** Reads only the due date out of a title, to offer it. */
    private val dueOnly = setOf("Suggestions.kt")

    /** The parser, and the one that hands what it read to VoiceActions. */
    private val passesOn = setOf("VoiceCommand.kt", "QuickAdd.kt")

    private val android = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    private val sources = listOf("app/src/main", "desktop/src/main", "shared/src/jvmSharedMain")
        .flatMap { File(android, it).walk().filter { file -> file.extension == "kt" }.toList() }

    @Test fun `every reader of a line offers the wholes and keeps what was named`() {
        val readers = sources.filter {
            val text = it.readText()
            "parseQuickAdd(" in text || "parseVoice(" in text || "tasks.QuickAdd\n" in text.replace("\r", "")
        }.filter { it.name !in dueOnly + passesOn }
        assertTrue(readers.map { it.name }.toString(), readers.size >= 4)
        assertEquals(emptyList<String>(), readers.filter {
            val text = it.readText()
            "wholesIn(" !in text || "partOf" !in text
        }.map { it.name })
    }

    /** The phone's form hands its draft on, so whoever creates from one must link it. */
    @Test fun `a drafted task is linked when it is made`() {
        val host = sources.single { it.path.replace('\\', '/').endsWith("app/src/main/kotlin/com/lifeops/briefing/ui/TaskEditorHost.kt") }
        assertTrue("draft.partOf" in host.readText())
    }
}
