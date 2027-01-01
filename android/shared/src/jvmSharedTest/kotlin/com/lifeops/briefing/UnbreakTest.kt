package com.lifeops.briefing

import com.lifeops.briefing.attach.ProposedStep
import com.lifeops.briefing.attach.acceptProposal
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.estimateBeforeBreakdown
import com.lifeops.briefing.sync.materialize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnbreakTest : PlatformTest() {
    private val min = 60_000L

    /** A task the user gave 3 hours, with everything that must come back untouched. */
    private val original = SyncTask(
        "a", "Essay", 180 * min, earliestStartEpochMillis = 5, deadlineEpochMillis = 99_000_000,
        priority = 2, splittable = true, minimumBlockMillis = 20 * min, dependenciesJson = "[\"b\"]",
        pinnedBlocksJson = "[{\"start\":1,\"end\":2}]", sourceProvider = "flowsavvy", sourceId = "77",
        tags = listOf("Course"), notes = "n", kind = "essay",
    )
    private val steps = listOf(ProposedStep("Outline", 30), ProposedStep("Draft", 90), ProposedStep("Edit", 60))

    private fun SyncTask.replanned() = replan(listOf(this)).single()
    private fun SyncTask.broken() = acceptProposal(this, STEPS, steps, keepTotal = true).replanned()
    private fun SyncTask.id(name: String) = items(this).single { it.name == name }.id
    private fun SyncTask.tick(name: String) = withItem(id(name), "done" to true).replanned()
    private fun SyncTask.timed(name: String, minutes: Long): SyncTask {
        val entry = "log:${1000 + minutes}:x"
        return copy(
            spentJson = addLogEntry(spentJson, entry, minutes * min),
            partsJson = partsJson(partMarks(partsJson) + (entry to "#${id(name)}")),
        ).withItem(id(name), "done" to true).replanned()
    }
    private fun SyncTask.unbroken(recovered: Long? = null) =
        unbreak(this, Learning(listOf(this)).plan(this), recovered).replanned()

    /** Everything but the breakdown and the time worked. */
    private fun SyncTask.settings() = copy(
        spentJson = "{}", partsJson = "{}", itemsJson = "{}", shape = null, completedDurationMillis = 0,
    )

    @Test
    fun `with nothing done the original comes back as it was`() {
        val back = original.broken().unbroken()
        assertNull(back.shape)
        assertTrue(items(back).isEmpty())
        assertEquals(original.settings(), back.settings())
        assertEquals(180 * min, back.remainingDurationMillis)
    }

    @Test
    fun `finished subtasks count as progress, timed or only ticked`() {
        val some = original.broken().timed("Outline", 25).tick("Draft")
        val back = some.unbroken()
        assertEquals(180 * min, back.estimatedDurationMillis)
        // 25 timed, and the ticked draft at its planned 90.
        assertEquals(115 * min, back.spentDurationMillis)
        assertEquals(65 * min, back.remainingDurationMillis)
        // History keeps what was finished, by name.
        assertEquals(listOf("Draft" to 90 * min, "Outline" to 25 * min), namedParts(back.spentJson, back.partsJson))
    }

    @Test
    fun `with every subtask done the task stays open, with its reserve left`() {
        val all = original.broken().tick("Outline").tick("Draft").tick("Edit")
        val back = all.unbroken()
        assertFalse(back.completed)
        assertEquals(180 * min, back.spentDurationMillis)
        // A quarter is kept for what is evidently not finished.
        assertEquals(45 * min, back.remainingDurationMillis)
    }

    @Test
    fun `a finished task stays finished`() {
        val back = original.broken().tick("Outline").copy(completed = true).unbroken()
        assertTrue(back.completed)
        assertNull(back.shape)
        assertEquals(30 * min, back.spentDurationMillis)
    }

    @Test
    fun `credit for a ticked subtask is not a timed session to learn from`() {
        val back = original.broken().tick("Outline").unbroken().copy(completed = true)
        assertFalse(back.toPastTask().timed)
        assertTrue(partTypicals("essay", List(3) { back.toPastTask() }).isEmpty())
    }

    @Test
    fun `an app estimate is the app's again`() {
        val guessed = original.copy(estimateGuessed = true, estimatedDurationMillis = 30 * min).replanned()
        // Steps made by hand accept no total.
        val back = asSteps(guessed, listOf(NewStep("Outline", 30)), byClaude = false).replanned().unbroken()
        assertTrue(back.estimateGuessed)
        assertEquals(guessed.estimatedDurationMillis, back.estimatedDurationMillis)
    }

    @Test
    fun `it can be broken down and undone again`() {
        val again = original.broken().tick("Outline").unbroken().broken()
        assertEquals(3, items(again).size)
        assertTrue(items(again).none { isDone(it, again) })
        val back = again.tick("Outline").unbroken()
        assertEquals(180 * min, back.estimatedDurationMillis)
        assertEquals(60 * min, back.spentDurationMillis)
    }

    @Test
    fun `a set of items starts blank when made again`() {
        val set = asUnits(original, 3).withItem("1", "done" to true, "user" to 10 * min).replanned()
        val again = asUnits(set.unbroken(), 3)
        assertTrue(items(again).none { isDone(it, again) })
        assertTrue(items(again).all { it.userMillis == 0L && it.name.isEmpty() })
    }

    @Test
    fun `an older breakdown gets its estimate from the sync log, else keeps the total`() {
        // As made before the breakdown recorded anything.
        val old = original.broken().let { it.copy(itemsJson = itemsJson(itemMap(it.itemsJson) - "_was")) }
        val log = changes(emptyList(), emptyList(), listOf(original), "phone", 1_000)
        val after = log + changes(log, listOf(original), listOf(old), "phone", 2_000)
        assertEquals(180 * min, estimateBeforeBreakdown(after, "a"))
        assertEquals(180 * min, old.unbroken(estimateBeforeBreakdown(after, "a")).estimatedDurationMillis)
        val arrivedBroken = changes(emptyList(), emptyList(), listOf(old), "phone", 1_000)
        assertNull(estimateBeforeBreakdown(arrivedBroken, "a"))
        assertEquals(old.estimatedDurationMillis, old.unbroken().estimatedDurationMillis)
    }

    @Test
    fun `the removal syncs and a stale device cannot bring the subtasks back`() {
        val start = changes(emptyList(), emptyList(), listOf(original), "phone", 1_000)
        val broken = original.broken()
        val shared = start + changes(start, listOf(original), listOf(broken), "phone", 2_000)
        val back = broken.tick("Outline").unbroken()
        val phone = shared + changes(shared, listOf(broken), listOf(back), "phone", 3_000)
        // The computer had not heard, and finishes a subtask.
        val desktop = changes(shared, listOf(broken), listOf(broken.tick("Draft")), "desktop", 4_000)
        val merged = materialize(phone + desktop as List<TaskOp>).single()
        assertNull(merged.shape)
        assertTrue(items(merged).isEmpty())
        assertEquals(180 * min, merged.estimatedDurationMillis)
        assertEquals(30 * min, merged.spentDurationMillis)
    }

    @Test
    fun `undoing twice counts the work once`() {
        val ticked = original.broken().tick("Outline")
        val one = ticked.unbroken()
        assertEquals(one, unbreak(one, Learning(listOf(one)).plan(one)))
        assertEquals(one.spentJson, ticked.unbroken().spentJson)
    }
}
