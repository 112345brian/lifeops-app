package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Domain packages stay below the screens: none of them may reach into `ui`. */
class BoundariesTest {
    @Test
    fun domainPackagesDoNotUseTheUi() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }
        val domain = listOf("availability", "calendar", "data", "routines", "rules", "scheduling", "tasks")
        val sources = listOf("app/src/main", "shared/src/commonMain", "shared/src/jvmSharedMain")
            .map { File(root, "$it/kotlin/com/lifeops/briefing") }
        val wrong = sources.flatMap { source ->
            domain.flatMap { File(source, it).walkTopDown().filter { f -> f.extension == "kt" }.toList() }
        }.filter { "com.lifeops.briefing.ui." in it.readText() }.map { it.name }
        assertEquals(emptyList<String>(), wrong)
    }
}
