package com.lifeops.briefing.scheduling

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.FakePartRules
import com.lifeops.briefing.tasks.withPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class PartsPlanningTest {
    private val now = Instant.parse("2027-01-04T08:00:00Z")
    private val monday = Instant.parse("2027-01-04T23:00:00Z").toEpochMilli()
    private val zone = ZoneId.of("UTC")
    private val hour = 3_600_000L

    private fun task(id: String, due: Long? = null) =
        SyncTask(id, id, hour, earliestStartEpochMillis = 0, deadlineEpochMillis = due)

    private val whole = task("w", monday).copy(noOwnWork = true, bufferBeforeMinutes = 30).withPart("a").withPart("b")
    private val tasks = listOf(whole, task("a"), task("b"))
    private val rules = FakePartRules(mapOf("w" to listOf(Blocker.OpenPart("a"), Blocker.OpenPart("b"))))

    @Test
    fun `parts are owed by the whole's date unless theirs is earlier`() {
        val early = task("a", monday - hour)
        val parts = PartsPlan(listOf(whole, early, task("b", monday + hour)), rules)
        assertEquals(mapOf("b" to monday), parts.deadlines)
        assertEquals(monday - hour, parts.deadline(early))
    }

    @Test
    fun `a task with no work of its own takes no time`() {
        val due = owedTasks(tasks, emptySet(), PartsPlan(tasks, rules)).first { it.id == "w" }
        assertEquals(Duration.ZERO, due.remaining)
        assertEquals(Duration.ZERO, due.bufferBefore)
        assertEquals(listOf("a", "b"), due.after)
    }

    @Test
    fun `two parts that cannot both fit are both short`() {
        val owed = owedTasks(tasks, emptySet(), PartsPlan(tasks, rules))
        val verdicts = fits(owed, now, WorkHours(Duration.ofMinutes(90)), zone)
        assertTrue(verdicts.getValue("a").short)
        assertTrue(verdicts.getValue("b").short)
    }

    @Test
    fun `what waits for a task with no work waits for its parts`() {
        val next = task("n").copy(dependenciesJson = "[\"w\"]")
        val all = tasks + next
        val blocked = FakePartRules(
            mapOf(
                "w" to listOf(Blocker.OpenPart("a"), Blocker.OpenPart("b")),
                "n" to listOf(Blocker.WaitsFor("w")),
            ),
        )
        assertEquals(listOf("w", "a", "b"), PartsPlan(all, blocked).waits(all)["n"])
    }

    @Test
    fun `what waits on something outside the list is held, and so is what waits for it`() {
        val all = listOf(
            task("a").copy(waitingOn = "the post"),
            task("b").copy(dependenciesJson = "[\"a\"]"),
            task("c").copy(waitingOn = " "),
        )
        // No task has parts, so the rules are not asked.
        assertEquals(setOf("a", "b"), PartsPlan(all).held)
        assertEquals(listOf("c"), owedTasks(all, emptySet()).map { it.id })
    }

    @Test
    fun `a whole with a waiting part is held and its other parts are not`() {
        val all = listOf(whole, task("a").copy(waitingOn = "the post"), task("b"))
        assertEquals(setOf("a", "w"), PartsPlan(all, rules).held)
    }

    @Test
    fun `with no parts nothing changes`() {
        val all = listOf(task("a", monday), task("b").copy(dependenciesJson = "[\"a\"]"))
        val parts = PartsPlan(all)
        assertTrue(parts.held.isEmpty())
        assertTrue(parts.deadlines.isEmpty())
        assertEquals(mapOf("b" to listOf("a")), parts.waits(all))
        assertEquals(all, parts.dated(all))
    }
}
