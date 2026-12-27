package com.lifeops.briefing

import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskMathTest : PlatformTest() {
    private val min = 60_000L
    private fun task(estimate: Long = 120 * min) =
        SyncTask("a", "Essay", estimate, earliestStartEpochMillis = 0)

    private fun SyncTask.log(id: String, minutes: Long) = copy(spentJson = addLogEntry(spentJson, "log:$id:x", minutes * min))
    private fun SyncTask.plan() = Learning(listOf(this)).plan(this)

    @Test
    fun `a task past its estimate keeps a quarter of it`() {
        val left = { spent: Long -> remainingMillis(120 * min, spent * min, 15 * min, false) / min }
        assertEquals(75, left(45))
        assertEquals(1, left(119))
        assertEquals(30, left(120))
        assertEquals(30, left(245))
        assertEquals(15 * min, remainingMillis(30 * min, 90 * min, 15 * min, false))
        assertEquals(10 * min, remainingMillis(10 * min, 10 * min, 15 * min, false))
        assertEquals(0, remainingMillis(10 * min, 90 * min, 15 * min, true))
        assertEquals(1, remainingMillis(1, 5, 15 * min, false))
    }

    @Test
    fun `shown figures add up and read as hours and minutes`() {
        val spent = 110_000L
        assertEquals("1 h 58 min left", leftLabel(120 * min, spent, 120 * min - spent))
        assertEquals(2, shownMinutes(spent))
        assertEquals("12 h left", leftLabel(720 * min, 0, 720 * min))
        assertEquals("30 min left", leftLabel(120 * min, 120 * min, 30 * min))
        assertEquals("Over by 2 h 5 min, 30 min left", leftLabel(120 * min, 245 * min, 30 * min))
    }

    @Test
    fun `breaking a task into steps counts the time already spent`() {
        val steps = listOf(NewStep("outline", 20), NewStep("draft", 60), NewStep("edit", 45))
        assertEquals(125 * min, asSteps(task(), steps, false).plan().let { it.totalMillis })
        val worked = asSteps(task().log("1", 50), steps, false)
        assertEquals(125 * min, worked.plan().totalMillis)
        assertEquals(75 * min, worked.plan().totalMillis - worked.spentDurationMillis)
        // More than the steps add up to: a reserve stays.
        val over = asSteps(task().log("1", 245), steps, false)
        assertEquals(125 * min / 4, over.plan().totalMillis - over.spentDurationMillis)
    }

    @Test
    fun `time before the breakdown is not one item's time, and ticking by hand uses its figure`() {
        val steps = listOf(NewStep("outline", 20), NewStep("draft", 60), NewStep("edit", 45))
        val worked = asSteps(task().log("1", 50), steps, false)
        val outline = items(worked)[0].id
        val finished = worked.log("2", 10).let {
            it.copy(partsJson = partsJson(partMarks(it.partsJson) + ("log:2:x" to "#$outline")))
        }
        assertEquals(listOf("#$outline" to 10 * min), partDurations(finished.spentJson, finished.partsJson))
        // 60 and 45 left, less the 50 from before.
        assertEquals(55 * min, finished.plan().totalMillis - finished.spentDurationMillis)
        // Ticked with nothing timed: 20 of the 50 spent went on it.
        val ticked = worked.withItem(outline, "done" to true)
        assertEquals(75 * min, ticked.plan().totalMillis - ticked.spentDurationMillis)
    }

    @Test
    fun `a total partly filled in by the app is not called yours`() {
        val mixed = asSteps(task(), listOf(NewStep("outline", 20), NewStep("edit")), false)
        assertEquals(Source.APP, mixed.plan().estimate.source)
        val own = asSteps(task(), listOf(NewStep("outline", 20)), false)
        assertEquals(Source.YOURS, own.plan().estimate.source)
    }

    @Test
    fun `named parts are listed as typed, without breakdown items`() {
        val spent = task().log("1", 12).log("2", 5).log("3", 7)
        val parts = partsJson(mapOf("log:1:x" to "Intro", "log:2:x" to "#1", "log:3:x" to ""))
        assertEquals(listOf("Intro" to 12 * min), namedParts(spent.spentJson, parts))
    }
}
