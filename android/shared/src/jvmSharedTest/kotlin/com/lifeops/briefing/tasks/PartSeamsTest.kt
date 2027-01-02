package com.lifeops.briefing.tasks

import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.planParts
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.voice.VoiceCommand
import com.lifeops.briefing.voice.parseVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime

class PartSeamsTest {
    private val now = LocalDateTime.parse("2027-01-01T09:00")
    private fun task(id: String, done: Boolean = false) =
        SyncTask(id, id, 60_000, earliestStartEpochMillis = 0, completed = done)

    @Test
    fun `a task is never its own part and a removed one can be added again`() {
        assertThrows(IllegalArgumentException::class.java) { task("a").withPart("a") }
        assertThrows(IllegalArgumentException::class.java) { task("a").withPart("") }
        assertThrows(IllegalArgumentException::class.java) { task("a").withPart("b", -1) }
        val whole = task("w").withPart("a").withPart("a")
        assertEquals(listOf("a"), whole.partIds)
        assertEquals(whole, whole.withoutPart("nothing"))
        assertEquals(listOf("a"), whole.withoutPart("a").withPart("a").partIds)
        assertEquals("{\"a\\\"b\":0}", task("w").withPart("a\"b").partOrderJson)
        assertEquals(listOf("a\"b"), task("w").withPart("a\"b").partIds)
    }

    @Test
    fun `only open tasks with parts can be named, and plus names one`() {
        val tasks = listOf(task("plain"), task("w").withPart("a"), task("old", done = true).withPart("b"), task("a"), task("b"))
        val wholes = wholesIn(tasks)
        assertEquals(listOf(QuickWhole("w", "w")), wholes)
        val read = parseQuickAdd("C++ +1 review +w", now, wholes)
        assertEquals("C++ +1 review", read.title)
        assertEquals("w", read.partOf)
        val spoken = parseVoice("add task call +w", now, wholes) as VoiceCommand.Add
        assertEquals("w", spoken.task.partOf)
        assertTrue(QuickAdd("x", partOf = "w").understoodSomething)
    }

    @Test
    fun `the planner gets its tasks back as they were`() {
        val due = listOf(Due("a", Duration.ofHours(1), Instant.EPOCH))
        assertEquals(due, planParts(due))
    }

    @Test
    fun `the fake answers with what the test set and follows direct links`() {
        val rules: PartRules = FakePartRules(mapOf("w" to listOf(Blocker.OpenPart("a"))))
        val tasks = listOf(task("w"), task("a"))
        val made = (rules.addPart("w", "a", tasks) as LinkResult.Done).changed
        val after = made + task("a")
        assertEquals(listOf("a"), rules.parts("w", after).map { it.id })
        assertEquals(listOf("w"), rules.wholes("a", after).map { it.id })
        assertEquals(listOf(Blocker.OpenPart("a")), rules.blockers("w", after))
        assertEquals(LinkResult.Refused("loop"), FakePartRules(refusal = "loop").addPart("w", "a", tasks))
    }
}
