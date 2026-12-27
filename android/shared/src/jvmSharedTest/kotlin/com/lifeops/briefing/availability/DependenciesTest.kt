package com.lifeops.briefing.availability

import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.dayPlan
import com.lifeops.briefing.scheduling.fits
import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class DependenciesTest {
    private fun task(id: String, vararg after: String, done: Boolean = false) = SyncTask(
        id, "Task $id", 60_000, earliestStartEpochMillis = 0, completed = done,
        dependenciesJson = after.joinToString(",", "[", "]") { "\"$it\"" },
    )

    @Test
    fun `waits for open tasks only`() {
        val tasks = listOf(task("a"), task("b", done = true), task("c", "a", "b", "gone", "c"))
        assertEquals(mapOf("c" to listOf("a")), waitingOn(tasks))
    }

    @Test
    fun `damaged text holds nothing back`() {
        for (text in listOf("", "  ", "null", "{}", "[1,null,\"\"]", "[\"a\"")) {
            assertEquals(text, emptyList<String>(), dependencyIds(text))
        }
    }

    @Test
    fun `a loop made on two devices blocks neither, and leaves the rest of the chain`() {
        val tasks = listOf(task("a", "b"), task("b", "a"), task("c", "a"))
        assertEquals(mapOf("c" to listOf("a")), waitingOn(tasks))
    }

    @Test
    fun `a new loop, a missing id and itself are rejected`() {
        val all = listOf(task("a"), task("b", "a"), task("c", "b"))
        for (wanted in listOf("c", "b", "a", "nope", "")) {
            assertThrows(wanted, IllegalArgumentException::class.java) { all[0].withDependencies(listOf(wanted), all) }
        }
        assertEquals("[\"a\",\"b\"]", all[2].withDependencies(listOf("a", "b", "a"), all).dependenciesJson)
        assertEquals("[]", all[2].withDependencies(emptyList(), all).dependenciesJson)
    }

    @Test
    fun `a stored id that is gone is dropped on the next change`() {
        val all = listOf(task("a"), task("b", "gone"))
        assertEquals("[\"a\"]", all[1].withDependencies(listOf("gone", "a"), all).dependenciesJson)
    }

    @Test
    fun `choices leave out done tasks and ones that would loop`() {
        val all = listOf(task("a"), task("b", "a"), task("c"), task("d", done = true))
        assertEquals(listOf("c"), dependencyChoices("a", all).map { it.id })
        assertEquals(listOf("a", "c"), dependencyChoices("b", all).map { it.id })
    }

    @Test
    fun `a waiting task cannot be finished until what it waits for is`() {
        val all = listOf(task("a"), task("b", "a"))
        val refused = assertThrows(NotAvailableException::class.java) { all[1].completedAs(true, 1, all) }
        assertEquals("Waiting for Task a", refused.message)
        assertTrue(all[1].completedAs(true, 1, listOf(all[0].copy(completed = true), all[1])).completed)
        assertTrue(!all[1].isAvailable(1, waitingOn(all)))
    }

    private val now = Instant.parse("2027-01-04T08:00:00Z")
    private val zone = ZoneId.of("UTC")
    private val hours = WorkHours(Duration.ofHours(3))
    private val monday = Instant.parse("2027-01-04T23:00:00Z")

    private fun due(id: String, minutes: Long, deadline: Instant, vararg after: String) =
        Due(id, Duration.ofMinutes(minutes), deadline, after = after.toList())

    @Test
    fun `work waited for counts toward the deadline after it`() {
        val verdicts = fits(listOf(due("a", 120, Instant.MAX), due("b", 120, monday, "a")), now, hours, zone)
        assertTrue(verdicts.getValue("b").short)
        assertTrue(verdicts.getValue("a").short)
        assertEquals(verdicts.getValue("b").spare, verdicts.getValue("a").spare)
    }

    @Test
    fun `the whole chain carries the last deadline`() {
        val verdicts = fits(
            listOf(due("c", 60, Instant.MAX), due("b", 60, Instant.MAX, "c"), due("a", 90, monday, "b")),
            now, hours, zone,
        )
        assertEquals(Duration.ofMinutes(-30), verdicts.getValue("c").spare)
    }

    @Test
    fun `without a deadline anywhere in the chain there is no verdict`() {
        val verdicts = fits(listOf(due("a", 60, Instant.MAX), due("b", 60, Instant.MAX, "a")), now, hours, zone)
        assertNull(verdicts["a"])
        assertTrue(verdicts.isEmpty())
    }

    @Test
    fun `the day schedule places a task after what it waits for`() {
        val window = TimeSpan(Instant.parse("2027-01-04T09:00:00Z"), Instant.parse("2027-01-04T12:00:00Z"))
        val plan = dayPlan(listOf(due("b", 60, Instant.MAX, "a"), due("a", 60, Instant.MAX)), window, now, zone = zone)
        assertEquals(listOf("a", "b"), plan.map { it.first })
    }

    @Test
    fun `the day schedule holds back what cannot follow today`() {
        val window = TimeSpan(Instant.parse("2027-01-04T09:00:00Z"), Instant.parse("2027-01-04T12:00:00Z"))
        val long = dayPlan(listOf(due("a", 600, Instant.MAX), due("b", 60, Instant.MAX, "a")), window, now, zone = zone)
        assertEquals(listOf("a"), long.map { it.first })
        assertTrue(dayPlan(listOf(due("b", 60, Instant.MAX, "absent")), window, now, zone = zone).isEmpty())
    }
}
