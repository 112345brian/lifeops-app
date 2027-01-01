package com.lifeops.desktop

import com.lifeops.briefing.ai.AiKind
import com.lifeops.briefing.ai.AiSettings
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.PhoneSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.LocalDateTime

class DesktopDataTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val now = LocalDateTime.of(2026, 12, 26, 12, 0)
    private fun state(vararg titles: String) = NextTasksState(tasks = titles.map { NextTask(id = it, title = it, start = null) })
    private val snapshot = PhoneSnapshot(1_000L, BriefingState.empty(), state("from phone"), emptyList(), emptyList())

    private class FakeTasks(var result: () -> NextTasksState) : Tasks {
        override fun upNext(now: LocalDateTime) = result()
        override fun complete(taskId: String) = Unit
    }

    private fun written() = folder.newFile("s.json").apply { writeText(snapshot.toJson()) }

    @Test
    fun `missing file says so and keeps going`() {
        val result = refresh(DesktopState(), File(folder.root, "nope.json"), null, now)
        assertNull(result.snapshot)
        assertNotNull(result.snapshotProblem)
    }

    @Test
    fun `half-synced file keeps the last good snapshot`() {
        val file = written()
        val good = refresh(DesktopState(), file, null, now)
        for (bad in listOf("", snapshot.toJson().dropLast(10))) {
            file.writeText(bad)
            val result = refresh(good, file, null, now)
            assertEquals("from phone", result.tasks.tasks.single().title)
            assertNotNull(result.snapshotProblem)
        }
    }

    @Test
    fun `live tasks replace the phone's, and fall back when FlowSavvy fails`() {
        val file = written()
        val tasks = FakeTasks { state("live") }
        val first = refresh(DesktopState(), file, tasks, now)
        assertTrue(first.live)
        assertEquals("live", first.tasks.tasks.single().title)

        tasks.result = { throw IOException("offline") }
        val second = refresh(first, file, tasks, now)
        assertEquals(false, second.live)
        assertEquals("from phone", second.tasks.tasks.single().title)
        assertEquals("FlowSavvy: offline", second.tasksProblem)
    }

    @Test
    fun `age reads in the largest sensible unit`() {
        assertEquals("updated just now", ageText(1_000L, 500L))
        assertEquals("updated 5 min ago", ageText(0L, 5 * 60_000L))
        assertEquals("updated 3 h ago", ageText(0L, 3 * 3_600_000L))
        assertEquals("updated 2 d ago", ageText(0L, 2 * 86_400_000L))
    }

    private val reverse = object : SecretCipher {
        override fun encrypt(plain: String) = plain.reversed()
        override fun decrypt(stored: String) = stored.reversed()
    }

    @Test
    fun `settings round trip without storing the token as typed`() {
        val file = File(folder.root, "sub/desktop.properties")
        val config = DesktopConfig("https://example.test", "secret-token", 4, "6=0;2027-01-05")
        DesktopSettings(file, reverse).save(config)
        assertTrue("secret-token" !in file.readText())
        assertEquals(config, DesktopSettings(file, reverse).load())
    }

    @Test
    fun `model keys are stored encrypted and round trip`() {
        val file = File(folder.root, "desktop.properties")
        val ai = AiSettings(AiKind.OPENAI, "anthropic-secret", "m1", "openai-secret", "http://localhost:11434/v1", "m2",
            "https://panel.test", "plan-secret")
        DesktopSettings(file, reverse).save(DesktopConfig(ai = ai))
        val stored = file.readText()
        assertTrue("anthropic-secret" !in stored && "openai-secret" !in stored && "plan-secret" !in stored)
        assertEquals(ai, DesktopSettings(file, reverse).load().ai)
        DesktopSettings(file, reverse).save(DesktopConfig())
        assertEquals(AiSettings(), DesktopSettings(file, reverse).load().ai)
    }

    @Test
    fun `an undecryptable token reads as not set`() {
        val file = File(folder.root, "desktop.properties")
        DesktopSettings(file, reverse).save(DesktopConfig("u", "t"))
        val broken = object : SecretCipher by reverse {
            override fun decrypt(stored: String): String = error("another user's file")
        }
        assertEquals("", DesktopSettings(file, broken).load().flowSavvyToken)
    }
}
