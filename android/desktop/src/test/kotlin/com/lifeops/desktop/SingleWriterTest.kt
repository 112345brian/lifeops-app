package com.lifeops.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The phone is the only automatic writer: two devices running the chore, gym or
 * YNAB cycles would duplicate tasks and overwrite budgets. The cycles live in
 * :app; this checks desktop cannot reach them, and does not write FlowSavvy by
 * hand beyond ticking a task off.
 */
class SingleWriterTest {
    private val sources = File("src/main/kotlin").walk().filter { it.extension == "kt" }.toList()

    @Test
    fun `desktop does not depend on the phone app`() {
        assertTrue(File("build.gradle.kts").readText().let { "project(\":app\")" !in it })
    }

    @Test
    fun `the only FlowSavvy write is completing a task`() {
        assertTrue("no sources scanned", sources.isNotEmpty())
        val writes = Regex("""\b(createTask|updateTask|createEvent|updateEvent|deleteItem|recalculate)\b""")
        val found = sources.flatMap { file -> writes.findAll(file.readText()).map { "${file.name}: ${it.value}" }.toList() }
        assertEquals(emptyList<String>(), found)
    }

    /** A new write method on the shared client must be added to the list above. */
    @Test
    fun `the shared client has no write this test does not know about`() {
        val client = File("../shared/src/jvmSharedMain/kotlin/com/lifeops/briefing/FlowSavvyClient.kt").readText()
        val writers = Regex("""fun (\w+)\([^)]*\)[^=\n]*=\s*\n?\s*(post|put|delete)\(""").findAll(client)
            .map { it.groupValues[1] }.toSet()
        assertEquals(
            setOf("createTask", "updateTask", "completeTask", "createEvent", "updateEvent", "deleteItem", "recalculate"),
            writers,
        )
    }
}
