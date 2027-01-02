package com.lifeops.briefing.rules

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.withPart
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class Issue39PartsSignalsTest {
    private val day = 24 * 60 * 60_000L
    private val now = 100 * day

    private fun task(id: String, done: Boolean = false, created: Long? = 0) = SyncTask(
        id = id, title = id.uppercase(), estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0,
        completed = done, createdAtEpochMillis = created,
    )

    private fun ids(tasks: List<SyncTask>) = tasks.map { it.id }

    @Test
    fun `blocked by a part, a task waited for or something outside`() {
        val tasks = listOf(
            task("whole").withPart("part"), task("part"),
            task("after").copy(dependenciesJson = """["part"]"""),
            task("reply").copy(waitingOn = "Sam"),
            task("blank").copy(waitingOn = "  "),
        )
        val blocked = blockedTasks(tasks)
        assertEquals(setOf("whole", "after", "reply"), blocked.keys)
        assertEquals(listOf(Blocker.OpenPart("part")), blocked["whole"])
        assertEquals(listOf(Blocker.WaitsFor("part")), blocked["after"])
        assertEquals(listOf(Blocker.WaitingOn("Sam", null)), blocked["reply"])
    }

    @Test
    fun `finished tasks neither block nor are blocked`() {
        val tasks = listOf(
            task("a", done = true), task("b").copy(dependenciesJson = """["a","gone"]"""),
            task("c", done = true).copy(waitingOn = "x"),
        )
        assertEquals(emptyMap<String, List<Blocker>>(), blockedTasks(tasks))
    }

    @Test
    fun `nothing is news the first time, then what was blocked and is free`() {
        val first = unblocking(null, setOf("a"), setOf("a", "b"))
        assertEquals(Unblocking(setOf("a")), first)
        val second = unblocking(first, emptySet(), setOf("a", "b"))
        assertEquals(setOf("a"), second.pending)
        // Still to be said on a later run, until it is blocked again or finished.
        assertEquals(setOf("a"), unblocking(second, emptySet(), setOf("a")).pending)
        assertEquals(emptySet<String>(), unblocking(second, setOf("a"), setOf("a")).pending)
        assertEquals(emptySet<String>(), unblocking(second, emptySet(), emptySet()).pending)
    }

    @Test
    fun `check again is due from its time on, for open waiting tasks only`() {
        val tasks = listOf(
            task("due").copy(waitingOn = "Sam", checkAgainEpochMillis = now),
            task("later").copy(waitingOn = "Sam", checkAgainEpochMillis = now + 5),
            task("done", done = true).copy(waitingOn = "Sam", checkAgainEpochMillis = 1),
            task("free").copy(checkAgainEpochMillis = now + 1),
            task("never").copy(waitingOn = "Sam"),
        )
        assertEquals(listOf("due"), ids(checkAgainDue(tasks, now)))
        assertEquals(now + 5, nextCheckAgain(tasks, now))
        assertNull(nextCheckAgain(tasks, now + 5))
    }

    @Test
    fun `stalled only when nothing under it has moved for a week`() {
        val whole = task("whole").withPart("a").withPart("b")
        val still = listOf(whole, task("a"), task("b"))
        assertEquals(listOf("whole"), ids(stalledWholes(still, now)))
        val finished = listOf(whole, task("a", done = true).copy(completedAtEpochMillis = now - day), task("b"))
        assertEquals(emptyList<String>(), ids(stalledWholes(finished, now)))
        val worked = listOf(whole, task("a").copy(spentJson = """{"timer:${now - day}":1000}"""), task("b"))
        assertEquals(emptyList<String>(), ids(stalledWholes(worked, now)))
        val fresh = listOf(whole.copy(createdAtEpochMillis = now - day), task("a"), task("b"))
        assertEquals(emptyList<String>(), ids(stalledWholes(fresh, now)))
        val untimed = listOf(whole.copy(createdAtEpochMillis = null), task("a", created = null), task("b", created = null))
        assertEquals(listOf("whole"), ids(stalledWholes(untimed, now)))
    }

    @Test
    fun `waiting, not started and finished wholes are not stalled, and only the outer one is named`() {
        val parts = listOf(task("mid").withPart("leaf"), task("leaf"))
        val outer = task("outer").withPart("mid")
        assertEquals(listOf("outer"), ids(stalledWholes(parts + outer, now)))
        assertEquals(listOf("mid"), ids(stalledWholes(parts + outer.copy(waitingOn = "x"), now)))
        assertEquals(listOf("mid"), ids(stalledWholes(parts + outer.copy(earliestStartEpochMillis = now + 1), now)))
        val done = listOf(task("whole").withPart("a"), task("a", done = true))
        assertEquals(emptyList<String>(), ids(stalledWholes(done, now)))
    }

    @Test
    fun `the review week starts Monday at nine`() {
        val monday = LocalDateTime.parse("2027-01-04T09:00")
        assertEquals(monday, reviewWeek(monday))
        assertEquals(monday, reviewWeek(LocalDateTime.parse("2027-01-10T23:59")))
        assertEquals(monday.minusWeeks(1), reviewWeek(LocalDateTime.parse("2027-01-04T08:59")))
    }

    @Test
    fun `facts are added beside what is there`() {
        val facts = JSONObject().put("tasks", "kept")
        val tasks = listOf(task("whole").withPart("a").withPart("b"), task("a", done = true), task("b"))
        addPartsFacts(facts, tasks, now, ZoneOffset.UTC)
        assertEquals("kept", facts.getString("tasks"))
        val whole = facts.getJSONArray("wholes").getJSONObject(0)
        assertEquals(1, whole.getInt("open"))
        assertEquals(1, whole.getInt("done"))
        assertEquals(2, whole.getJSONArray("parts").length())
        val blocked = facts.getJSONArray("blockedTasks")
        assertEquals(1, blocked.length())
        assertEquals("part", blocked.getJSONObject(0).getJSONArray("by").getJSONObject(0).getString("type"))
        assertFalse(facts.has("blockedDays"))
    }
}
