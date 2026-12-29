package com.lifeops.briefing

import com.lifeops.briefing.attach.ProposedStep
import com.lifeops.briefing.attach.TOTAL
import com.lifeops.briefing.attach.acceptProposal
import com.lifeops.briefing.attach.fittedMinutes
import com.lifeops.briefing.attach.parseEstimate
import com.lifeops.briefing.attach.parseProposal
import com.lifeops.briefing.sync.SyncTask
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EstimatesTest : PlatformTest() {
    private val min = 60_000L
    private val ten = SyncTask("a", "Problem set", 600 * min, earliestStartEpochMillis = 0)
    private val twelve = listOf(60, 120, 180, 360).mapIndexed { i, m -> ProposedStep("Q${i + 1}", m.toLong()) }

    @After
    fun restore() {
        defaultEstimateMillis = DEFAULT_ESTIMATE_MILLIS
    }

    private fun SyncTask.replanned() = replan(listOf(this)).single()
    private fun SyncTask.userMinutes() = items(this).map { it.userMillis / min }
    private fun SyncTask.unbroken() = unbreak(this, Learning(listOf(this)).plan(this)).replanned()

    @Test
    fun `twelve hours fit into the user's ten, one hour becoming fifty minutes`() {
        val kept = acceptProposal(ten, STEPS, twelve, keepTotal = true).replanned()
        assertEquals(listOf(50L, 100L, 150L, 300L), kept.userMinutes())
        assertEquals(600 * min, kept.estimatedDurationMillis)
        assertEquals(600 * min, kept.remainingDurationMillis)
        assertEquals(600 * min, kept.unbroken().estimatedDurationMillis)
    }

    @Test
    fun `taking Claude's total makes it the task's, also after an undo`() {
        val taken = acceptProposal(ten, STEPS, twelve, keepTotal = false).replanned()
        assertEquals(listOf(60L, 120L, 180L, 360L), taken.userMinutes())
        assertEquals(720 * min, taken.estimatedDurationMillis)
        val back = taken.withItem(items(taken)[0].id, "done" to true).replanned().unbroken()
        assertEquals(720 * min, back.estimatedDurationMillis)
        assertEquals(660 * min, back.remainingDurationMillis)
    }

    @Test
    fun `many small steps still add up exactly`() {
        val parts = fitMinutes(List(17) { 7L + it }, 200)
        assertEquals(200L, parts.sum())
        assertEquals(true, parts.all { it >= 5 && it % 5 == 0L })
        assertEquals(listOf(35L, 35L, 30L), fitMinutes(listOf(10, 10, 10), 99))
    }

    @Test
    fun `more steps than five minute slots take five each`() {
        assertEquals(List(10) { 5L }, fitMinutes(List(10) { 30L }, 20))
        val short = ten.copy(estimatedDurationMillis = 20 * min)
        val made = acceptProposal(short, STEPS, List(10) { ProposedStep("s$it", 30) }, keepTotal = true).replanned()
        assertEquals(50 * min, made.estimatedDurationMillis)
    }

    @Test
    fun `proposed times come in five minute steps, at least five`() {
        val p = parseProposal("{\"steps\":[{\"name\":\"a\",\"minutes\":1},{\"name\":\"b\",\"minutes\":23}]}", "a", 1, "")!!
        assertEquals(listOf(5L, 25L), p.steps.map { it.minutes })
    }

    @Test
    fun `steps already done keep their figure when the rest is fitted`() {
        val first = acceptProposal(ten, STEPS, twelve, keepTotal = true)
        val done = first.withItem(items(first)[0].id, "done" to true).replanned()
        assertEquals(listOf(50L, 110L, 165L, 275L), fittedMinutes(done, listOf(
            ProposedStep("Q1", 50), ProposedStep("Q2", 120), ProposedStep("Q3", 180), ProposedStep("Q4", 300),
        ), keepTotal = true))
    }

    @Test
    fun `a total Claude was asked for applies only when taken`() {
        val p = parseEstimate("Here: {\"minutes\": 93, \"why\": \"long\"}", "a", 1, "")!!
        assertEquals(TOTAL, p.shape)
        assertNull(parseEstimate("{}", "a", 1, ""))
        val taken = acceptProposal(ten, p.shape, p.steps)
        assertEquals(95 * min, taken.estimatedDurationMillis)
        assertEquals(false, taken.estimateGuessed)
        assertNull(taken.shape)
    }

    @Test
    fun `an unset total is the default chosen in settings`() {
        defaultEstimateMillis = 60 * min
        assertEquals(60 * min, learnedEstimate(null, emptyList()).millis)
    }

    @Test
    fun `progress reads as time done of the total`() {
        assertEquals("3 of 5 h", progressLabel(180 * min, 300 * min))
        assertEquals("20 of 45 min", progressLabel(20 * min, 45 * min))
        assertEquals("1 h 30 min of 5 h", progressLabel(90 * min, 300 * min))
    }

    @Test
    fun `a new total by hand moves what is left of the steps`() {
        val broken = acceptProposal(ten, STEPS, twelve, keepTotal = true).replanned()
        val shorter = withTotal(broken, 300 * min, Learning(listOf(broken)).plan(broken)).replanned()
        assertEquals(listOf(25L, 50L, 75L, 150L), shorter.userMinutes())
        assertEquals(300 * min, shorter.estimatedDurationMillis)
        assertEquals(300 * min, shorter.unbroken().estimatedDurationMillis)
    }
}
