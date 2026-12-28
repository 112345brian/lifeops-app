package com.lifeops.briefing.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Task rows are written by the repository alone, so its rules cannot be skipped. */
class TaskWritesTest {
    @Test
    fun `only the repository writes task rows`() {
        val sources = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
            .walk().filter { it.extension == "kt" }.toList()
        val writers = sources.filter { file ->
            val text = file.readText()
            // The DAO by its own name, and by every name a file gives it.
            val names = Regex("""va[lr]\s+(\w+)\s*=\s*[\w.]*ownedTaskDao\(\)|(\w+)\s*:\s*OwnedTaskDao\b""")
                .findAll(text).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                .map { "\\b$it\\b" }.toList()
            val receiver = (names + """ownedTaskDao\(\)""").joinToString("|")
            Regex("""($receiver)\s*\??\.\s*(insert|insertIfAbsent|update|deleteById)\(""").containsMatchIn(text)
        }.map { it.name }
        assertTrue(sources.isNotEmpty())
        assertEquals(listOf("OwnedTaskRepository.kt"), writers)
    }
}
