package com.lifeops.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JudgmentScriptTest {
    @get:Rule val temp = TemporaryFolder()

    private fun dir(path: String) = File(temp.root, path).apply { mkdirs() }
    private fun script(path: String) = File(dir(path), "Invoke-Judgment.ps1").apply { writeText("") }

    @Test
    fun `found above the jar, whatever the working directory`() {
        val expected = script("repo/android/desktop/assistant")
        val jar = File(dir("repo/android/desktop/build/mcp/lib"), "desktop.jar").apply { writeText("") }
        assertEquals(expected, judgmentScript(null, jar, dir("elsewhere")))
    }

    @Test
    fun `found from a working directory anywhere in the checkout`() {
        val expected = script("repo/android/desktop/assistant")
        for (start in listOf("repo", "repo/android", "repo/android/desktop", "repo/android/desktop/build")) {
            assertEquals(expected, judgmentScript(null, null, dir(start)))
        }
    }

    @Test
    fun `--script wins, and a missing script still gives a path to report`() {
        script("repo/android/desktop/assistant")
        assertEquals(File(temp.root, "x.ps1").absoluteFile, judgmentScript(File(temp.root, "x.ps1").path, null, dir("repo")))
        assertEquals(File(dir("empty"), "assistant/Invoke-Judgment.ps1"), judgmentScript(null, null, dir("empty")))
    }

    @Test
    fun `this build finds the repository's own script from a foreign working directory`() {
        val found = judgmentScript(null, workingDir = dir("elsewhere"))
        assertTrue(found.path, found.isFile)
    }
}
