package com.lifeops.briefing.tasks

import com.lifeops.briefing.ai.applyDraft
import com.lifeops.briefing.attach.parseProposal
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.calendar.planDays
import com.lifeops.briefing.scheduling.DailyHours
import com.lifeops.briefing.scheduling.PRIORITY_ASAP
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.isPaced
import com.lifeops.briefing.scheduling.mergedRanges
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset

class ReviewFindingsTest {
    private val hour = 3_600_000L

    private fun task(id: String, parent: String? = null, done: Boolean = false) = SyncTask(
        id, id, hour, earliestStartEpochMillis = 0, parentId = parent, completed = done,
    )

    private fun List<SyncTask>.named(id: String) = single { it.id == id }

    /** What a device says of [tasks], as it would first put them in the log. */
    private fun log(tasks: List<SyncTask>) = changes(emptyList(), emptyList(), tasks, "phone", 10)

    @Test
    fun `a task finished while older parts were open stays finished`() {
        val old = listOf(
            task("w", done = true).copy(partOrderJson = """{"a":0}""", completedAtEpochMillis = 5),
            task("local:s", done = true).copy(dependenciesJson = """["local:sub-s-1"]"""),
            task("a"), task("local:sub-s-1"),
        )
        val upgraded = settled(adopted(old))
        assertTrue(upgraded.named("w").completed && upgraded.named("local:s").completed)
        assertEquals(5L, upgraded.named("w").completedAtEpochMillis)
        assertEquals(upgraded, settled(adopted(upgraded)))
        val synced = materialize(log(old))
        assertTrue(synced.named("w").completed && synced.named("local:s").completed)
        // One a newer build adds under it still opens it.
        assertFalse(settled(upgraded + task("new", "w")).named("w").completed)
    }

    @Test
    fun `taking out an older build's subtask stays after a reload`() {
        val stored = log(listOf(task("local:w").copy(dependenciesJson = """["local:sub-w-1"]"""), task("local:sub-w-1")))
        val here = materialize(stored)
        val removed = (DefaultPartRules.removePart("local:w", "local:sub-w-1", here) as LinkResult.Done).changed
        val after = here.map { t -> removed.find { it.id == t.id } ?: t }
        val reloaded = materialize(stored + changes(stored, here, after, "phone", 100))
        assertEquals(emptyList<String>(), dependencyIds(reloaded.named("local:w").dependenciesJson))
        assertNull(TaskTree(reloaded).parent("local:sub-w-1"))
    }

    @Test
    fun `an older build's removal and move reach a newer subtask`() {
        val had = listOf(task("p").withPart("c"), task("q"), task("c", "p"))
        val removed = had.map { if (it.id == "p") it.withoutPart("c") else it }
        assertNull(TaskTree(removed).parent("c"))
        assertNull(adopted(removed).named("c").parentId)
        val moved = removed.map { if (it.id == "q") it.withPart("c") else it }
        assertEquals("q", TaskTree(moved).parent("c"))
        assertEquals("q", adopted(moved).named("c").parentId)
    }

    @Test
    fun `a manual subtask starts no sooner than its parent and waits as it does`() {
        val parent = task("p").copy(earliestStartEpochMillis = 500, dependenciesJson = """["x"]""")
        val made = newSubtask(parent, "c", "C", hour, now = 100)
        assertEquals(500L, made.earliestStartEpochMillis)
        assertEquals(listOf("x"), dependencyIds(made.dependenciesJson))
    }

    @Test
    fun `an existing task moved under another is fresh each repeat and costs the parent nothing`() {
        val all = listOf(task("p"), task("c"))
        val changed = (DefaultPartRules.addPart("p", "c", all) as LinkResult.Done).changed
        assertTrue(changed.named("c").freshEachRepeat)
        assertEquals(hour, changed.named("p").estimatedDurationMillis)
        val quick = madeSubtask(listOf(task("p").copy(estimatedDurationMillis = 3 * hour), task("c")), "p", "c")
        assertEquals(2 * hour, quick.named("p").estimatedDurationMillis)
        assertTrue(quick.named("c").freshEachRepeat)
    }

    @Test
    fun `a draft does not take a task waited for as a step, nor count a held step twice`() {
        val whole = task("local:w").copy(estimatedDurationMillis = 5 * hour, dependenciesJson = """["other"]""")
        val held = task("held", "local:w").copy(title = "Write", estimatedDurationMillis = 2 * hour)
        val steps = parseProposal(
            """{"steps":[{"name":"other","minutes":10},{"name":"Write","steps":[{"name":"Draft","minutes":120}]}]}""",
            whole.id, 1, "",
        )!!.steps
        val out = applyDraft(listOf(whole, held, task("other")), whole.id, "s", steps, keepTotal = false)
        assertEquals(2, out.count { it.title == "other" })
        assertTrue(out.named("held").noOwnWork)
        // Two hours ten in the draft, and the whole's wrapping up: the held two hours are not added again.
        assertTrue(treeHours(whole.id, out).totalMillis <= 150 * 60_000L)
    }

    @Test
    fun `what the planner does not spread out has no pace`() {
        val long = task("a").copy(estimatedDurationMillis = 30 * hour, deadlineEpochMillis = 100 * hour)
        val day = Duration.ofHours(8)
        assertTrue(isPaced(long, day))
        assertFalse(isPaced(long.copy(priority = PRIORITY_ASAP), day))
        assertFalse(isPaced(long.copy(wholeBlock = true), day))
        assertFalse(isPaced(long, day, ignored = setOf("a")))
    }

    @Test
    fun `a blocked subtask does not take the day's share from a free one`() {
        val now = Instant.parse("2027-01-04T08:00:00Z")
        val due = Instant.parse("2027-01-20T17:00:00Z").toEpochMilli()
        fun dated(id: String, parent: String?) = task(id, parent).copy(
            estimatedDurationMillis = 5 * hour, deadlineEpochMillis = due,
            earliestStartEpochMillis = now.toEpochMilli(),
        )
        val all = listOf(
            dated("w", null).copy(noOwnWork = true),
            // Listed first, and so first in line for the day's share.
            dated("blocked", "w").copy(dependenciesJson = """["gate"]""", priority = 1),
            dated("free", "w"),
            // Not today: it only starts in three days.
            task("gate").copy(earliestStartEpochMillis = now.toEpochMilli() + 72 * hour),
        ).map { if (it.id == "w") it.withPart("blocked").withPart("free") else it }
        val today = now.atZone(ZoneOffset.UTC).toLocalDate()
        val plan = planDays(all, emptyList(), WorkHours(Duration.ofHours(8)), now, today, ZoneOffset.UTC)
        assertTrue(plan.blocks.any { it.first == "free" })
    }

    @Test
    fun `painting over an overnight range keeps its next morning`() {
        fun at(h: Int, m: Int = 0) = LocalTime.of(h, m)
        val night = DailyHours(at(23), at(2))
        val merged = mergedRanges(listOf(DailyHours(at(0), at(23, 30)), night))
        assertEquals(listOf(DailyHours(at(0), at(23)), night), merged)
        assertEquals(merged, mergedRanges(merged))
    }
}
