package com.lifeops.briefing.tasks

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.PartsAsk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenPartsAndStampsTest {
    private fun task(id: String, done: Boolean = false) =
        SyncTask(id, id, 60_000, earliestStartEpochMillis = 0, completed = done)

    private val tasks = listOf(task("w").withPart("a").withPart("b"), task("a"), task("b", done = true))

    @Test
    fun `only open parts left behind are asked about`() {
        assertEquals("1 part is still open: a. They stay on your list.", openPartsQuestion(listOf("w"), tasks))
        assertNull(openPartsQuestion(listOf("a"), tasks))
        // Going with its whole, a part is not left behind.
        assertNull(openPartsQuestion(listOf("w", "a"), tasks))
        assertNull(openPartsQuestion(emptyList(), tasks))
        assertNull(openPartsQuestion(listOf("gone"), tasks))
    }

    @Test
    fun `nothing happens until the question is answered yes`() {
        var done = 0
        val ask = PartsAsk()
        ask.before(listOf("a"), tasks, "Finish") { done++ }
        assertEquals(1, done)
        ask.before(listOf("w"), tasks, "Finish") { done++ }
        ask.before(listOf("w"), tasks, "Delete") { done += 10 }
        assertEquals(1, done)
        ask.answer(false)
        ask.answer(true)
        ask.answer(true)
        assertEquals(11, done)
        assertTrue(ask.waiting.isEmpty())
    }

    @Test
    fun `a write stamps only what it made or finished`() {
        val old = listOf(task("was"), task("done", done = true))
        val after = listOf(task("was", done = true), task("done", done = true), task("new"))
        val out = stamped(old, after, 50).associateBy { it.id }
        assertNull(out.getValue("was").createdAtEpochMillis)
        assertEquals(50L, out.getValue("was").completedAtEpochMillis)
        assertNull(out.getValue("done").completedAtEpochMillis)
        assertEquals(50L, out.getValue("new").createdAtEpochMillis)
        val reopened = stamped(out.values.toList(), listOf(out.getValue("was").copy(completed = false)), 60).single()
        assertNull(reopened.completedAtEpochMillis)
    }
}
