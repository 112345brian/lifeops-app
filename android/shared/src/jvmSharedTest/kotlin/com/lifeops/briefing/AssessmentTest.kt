package com.lifeops.briefing

import com.lifeops.briefing.ai.ASSESSMENT_MAX
import com.lifeops.briefing.ai.assessmentHolder
import com.lifeops.briefing.ai.assessmentOf
import com.lifeops.briefing.ai.breakdownAssessment
import com.lifeops.briefing.ai.ownAssessment
import com.lifeops.briefing.ai.splitAssessments
import com.lifeops.briefing.ai.wholeOf
import com.lifeops.briefing.ai.withAssessment
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.tasks.duplicated
import com.lifeops.briefing.tasks.splitSteps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssessmentTest {
    private fun task(id: String) = SyncTask(id, "Task $id", 60 * 60_000L, earliestStartEpochMillis = 0)

    private fun whole(id: String, vararg parts: String) =
        task(id).copy(partOrderJson = parts.withIndex().joinToString(",", "{", "}") { "\"${it.value}\":${it.index}" })

    @Test
    fun `it is capped, cleaned, and cleared by blank text with what it covered`() {
        val kept = task("a").withAssessment("x".repeat(ASSESSMENT_MAX + 500), mapOf("f" to "1"))
        assertEquals(ASSESSMENT_MAX, kept.ownAssessment!!.text.length)
        assertTrue(kept.ownAssessment!!.covers("f", "1"))
        assertTrue(!kept.ownAssessment!!.covers("f", "2"))
        assertEquals("one\ntwo", task("a").withAssessment(" one\r\ntwo\u0000 ").ownAssessment!!.text)
        // An edit keeps what was read.
        assertEquals(mapOf("f" to "1"), kept.withAssessment("mine").ownAssessment!!.seen)
        assertNull(kept.withAssessment("  ").assessment)
        assertNull(task("a").copy(assessment = "not json").ownAssessment)
    }

    @Test
    fun `a part and a step reach their whole's, which is where a new one goes`() {
        val essay = whole("essay", "draft").withAssessment("by sections")
        val draft = whole("draft", "intro")
        val all = listOf(essay, draft, task("intro"))
        assertEquals("by sections", assessmentOf(all[2], all)!!.text)
        assertEquals("essay", wholeOf(all[2], all).id)
        assertNull(all[2].assessment)
        // One a part had from before it was a part gives way to its whole's.
        val older = all.map { if (it.id == "intro") it.withAssessment("old") else it }
        assertEquals("essay", assessmentHolder(older[2], older)!!.id)

        val listed = task("local:p").copy(shape = STEPS).withItem("s1", "name" to "Outline", "order" to 1)
        val split = splitSteps(listOf(listed.withAssessment("why steps")))
        val step = split.last()
        assertNull(step.assessment)
        assertEquals("why steps", assessmentOf(step, split)!!.text)
    }

    @Test
    fun `it syncs as a task attribute, and new work does not inherit it`() {
        val noted = task("a").withAssessment("why", mapOf("f" to "1"))
        val op = TaskOp("d", 1, "a", mapOf("title" to "A", "estimatedDurationMillis" to 1L,
            "earliestStartEpochMillis" to 0L, "assessment" to noted.assessment))
        assertEquals(noted.assessment, materialize(listOf(TaskOp.parse(op.toLine())!!)).single().assessment)
        assertNull(duplicated(noted, "b").assessment)
    }

    @Test
    fun `replies give the assessment apart from the rest`() {
        val (rest, found) = splitAssessments("Move it.\nASSESSMENT T1: long\nreading\n**ASSESSMENT T2:** short")
        assertEquals("Move it.", rest)
        assertEquals(mapOf("T1" to "long\nreading", "T2" to "short"), found)
        assertEquals("Move it." to emptyMap<String, String>(), splitAssessments("Move it."))
        assertEquals("why" to setOf(1, 2), breakdownAssessment("```{\"assessment\":\"why\",\"read\":[1,2]}```"))
        assertEquals("" to emptySet<Int>(), breakdownAssessment("no"))
        assertEquals("" to emptySet<Int>(), breakdownAssessment("{\"assessment\":null}"))
    }
}
