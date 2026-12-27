package com.lifeops.briefing

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShapesTest : PlatformTest() {
    private val min = 60_000L
    private fun task(id: String, kind: String = "calculus") =
        SyncTask(id, "Problem set", 30 * min, earliestStartEpochMillis = 0, kind = kind, estimateGuessed = true)

    /** Finishes [item] after [minutes] of work. */
    private fun SyncTask.done(item: Int, minutes: Long): SyncTask {
        val entry = "log:$item:x"
        return copy(spentJson = addLogEntry(spentJson, entry, minutes * min),
            partsJson = partsJson(partMarks(partsJson) + (entry to "#$item")))
    }

    private fun SyncTask.plan(vararg others: SyncTask) = Learning(listOf(this) + others).plan(this)

    @Test
    fun `the pace within a set updates what is left, cautiously`() {
        val fresh = asUnits(task("a"), 20)
        val before = fresh.plan()
        assertEquals(20, before.items.size)
        assertEquals(200 * min, before.estimate.typical)
        assertTrue(before.estimate.upper > before.estimate.typical)
        val slow = fresh.done(1, 25).done(2, 30).done(3, 20).plan()
        assertEquals(3, slow.items.count { it.done })
        val each = slow.items.last().estimate
        // Pulled from the 10 minute prior toward the 25 seen, not all the way.
        assertTrue(each.typical in 12 * min..22 * min)
        assertTrue(each.upper > each.typical)
        // The estimate the enough-time check sees is spent plus the cautious rest.
        assertEquals(75 * min + slow.estimate.upper, slow.totalMillis)
        val replanned = replan(listOf(fresh.done(1, 25).done(2, 30).done(3, 20))).single()
        assertEquals(slow.estimate.upper, replanned.remainingDurationMillis)
    }

    @Test
    fun `a new set starts from its course, then from everything`() {
        var old = asUnits(task("old"), 10)
        (1..10).forEach { old = old.done(it, 30) }
        val sameCourse = asUnits(task("new"), 10).plan(old.copy(completed = true))
        val otherCourse = asUnits(task("other", "history"), 10).plan(old.copy(completed = true))
        assertTrue(sameCourse.estimate.typical > otherCourse.estimate.typical)
        assertTrue(otherCourse.estimate.typical > 100 * min)
    }

    @Test
    fun `the user wins over Claude, Claude over the app, and either can be taken back`() {
        val units = asUnits(task("a"), 3)
        val rated = units.withItem("2", "effort" to 200, "why" to "proof").withItem("3", "claude" to 40 * min)
        val plan = rated.plan()
        assertEquals(listOf(Source.APP, Source.CLAUDE, Source.CLAUDE), plan.items.map { it.estimate.source })
        assertEquals(20 * min, plan.items[1].estimate.typical)
        assertEquals("proof", plan.items[1].estimate.why)
        assertEquals(40 * min, plan.items[2].estimate.typical)
        val mine = rated.withItem("3", "user" to 5 * min).withItem("3", "claude" to 90 * min).plan()
        assertEquals(Estimate(5 * min, 5 * min, Source.YOURS), mine.items[2].estimate)

        val plain = task("p").copy(claudeMillis = 50 * min, claudeWhy = "long reading")
        assertEquals(Source.CLAUDE, plain.plan().estimate.source)
        val own = plain.copy(estimateGuessed = false)
        assertEquals(30 * min, own.plan().totalMillis)
        assertEquals(own, replan(listOf(own)).single())
        assertEquals(Source.APP, useSuggestion(own).plan().estimate.source)
    }

    @Test
    fun `ratings and optimistic minutes are corrected by what happened`() {
        var past = asUnits(task("old"), 4)
        listOf("1" to 100, "2" to 100, "3" to 200, "4" to 200).forEach { past = past.withItem(it.first, "effort" to it.second) }
        // Items rated twice as hard took four times as long.
        past = past.done(1, 10).done(2, 10).done(3, 40).done(4, 40)
        assertTrue(Learning(listOf(past)).effortWeight("calculus") > 1.4)
        assertEquals(1.0, Learning(listOf(past)).effortWeight("history"), 1e-9)

        var optimistic = asUnits(task("claude"), 5)
        (1..5).forEach { optimistic = optimistic.withItem("$it", "claude" to 10 * min).done(it, 20) }
        assertTrue(Learning(listOf(optimistic)).claudeBias("calculus") > 1.4)
    }

    @Test
    fun `steps of the same name learn across tasks and the rest is their sum`() {
        var essay = asSteps(task("one", "essay"), parseSteps("Outline 20\nDraft"), byClaude = false)
        val (outline, draft) = items(essay)
        assertEquals(20 * min, outline.userMillis)
        essay = essay.copy(
            spentJson = addLogEntry("{}", "log:1:x", 90 * min), partsJson = partsJson(mapOf("log:1:x" to "#${draft.id}")))
        val next = asSteps(task("two", "essay"), listOf(NewStep("draft"), NewStep("edit")), byClaude = false)
        val plan = next.plan(essay)
        assertTrue(plan.items[0].estimate.typical > plan.items[1].estimate.typical)
        assertEquals(plan.items.sumOf { it.estimate.typical }, plan.estimate.typical)
        val half = next.withItem(plan.items[0].item.id, "done" to true).plan(essay)
        assertEquals(plan.items[1].estimate.typical, half.estimate.typical)
        // Named marks are parts of a kind; item marks are not.
        assertEquals(emptyMap<String, Typical>(), partTypicals("essay", listOf(essay.toPastTask())))
    }

    @Test
    fun `items merge between devices and ratings arrive offline`() {
        val start = changes(emptyList(), emptyList(), listOf(asUnits(task("a"), 3)), "phone", 10)
        val base = materialize(start)
        val phone = changes(start, base, listOf(base.single().withItem("1", "user" to 5 * min)), "phone", 20)
        val desk = changes(start, base, listOf(base.single().withItem("2", "effort" to 150, "why" to "long")
            .copy(sheet = "C:/sheet.pdf")), "desk", 20)
        val both = materialize((start + phone + desk).map { TaskOp.parse(it.toLine())!! }).single()
        assertEquals(listOf(5 * min, 0L, 0L), items(both).map { it.userMillis })
        assertEquals(150, items(both)[1].effort)
        assertEquals("C:/sheet.pdf", both.sheet)
        val back = changes(start + phone + desk, listOf(both), listOf(both.withItem("1", "user" to 0L)), "phone", 30)
        assertEquals(0L, items(materialize(start + phone + desk + back).single())[0].userMillis)
        assertEquals(2, items(asUnits(both, 2)).size)
    }
}
