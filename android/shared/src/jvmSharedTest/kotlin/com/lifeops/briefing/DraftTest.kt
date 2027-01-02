package com.lifeops.briefing

import com.lifeops.briefing.ai.applyDraft
import com.lifeops.briefing.ai.draftMinutes
import com.lifeops.briefing.ai.draftTotal
import com.lifeops.briefing.ai.moved
import com.lifeops.briefing.ai.outline
import com.lifeops.briefing.ai.withStep
import com.lifeops.briefing.ai.withoutBranch
import com.lifeops.briefing.ai.withAssessment
import com.lifeops.briefing.attach.Proposal
import com.lifeops.briefing.attach.parseProposal
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftTest {
    private val min = 60_000L
    private val essay = SyncTask("local:essay", "Essay", 300 * min, estimateGuessed = false, earliestStartEpochMillis = 0)
        .withAssessment("Three parts")

    private val reply = """{"shape":"units","steps":[
        {"name":"Research","steps":[{"name":"Read","minutes":120},{"name":"Notes"}]},
        {"name":"Write","minutes":150,"steps":[{"name":"Draft"},{"name":"Edit"}]},
        {"name":"Submit","minutes":5}]}"""
    private val proposal = parseProposal(reply, essay.id, 1, "", id = "p")!!

    private fun named(minutes: Map<String, Long>) =
        proposal.steps.associate { it.name to minutes.getValue(it.id) }

    @Test
    fun `a nested reply keeps its tree, order and missing estimates`() {
        // Nested counted items are a list of steps.
        assertEquals(STEPS, proposal.shape)
        assertEquals(
            listOf("Research" to 0, "Read" to 1, "Notes" to 1, "Write" to 0, "Draft" to 1, "Edit" to 1, "Submit" to 0),
            outline(proposal.steps).map { it.first.name to it.second },
        )
        assertEquals(0L, proposal.steps.first { it.name == "Notes" }.minutes)
        assertEquals(proposal, Proposal.from(proposal.toJson()))
    }

    @Test
    fun `leaves without estimates share the parent's figure`() {
        val got = named(draftMinutes(essay, proposal.steps, keepTotal = false))
        assertEquals(75L, got["Draft"])
        assertEquals(75L, got["Edit"])
        // Research has no figure of its own: it takes what 300 leaves after 150 and 5.
        assertEquals(120L, got["Read"])
        assertEquals(25L, got["Notes"])
        assertEquals(145L, got["Research"])
    }

    @Test
    fun `keeping the total fits the leaves to it`() {
        val small = essay.copy(estimatedDurationMillis = 200 * min)
        val kept = draftMinutes(small, proposal.steps, keepTotal = true)
        assertEquals(200L, draftTotal(proposal.steps, kept))
    }

    @Test
    fun `applying makes a task per node that the one above waits for`() {
        val linked = mutableMapOf<String, String>()
        val out = applyDraft(listOf(essay), essay.id, proposal.id, proposal.steps, false) { child, parent ->
            linked[child.title] = parent
            child
        }
        val by = out.associateBy { it.title }
        assertEquals(8, out.size)
        val whole = by.getValue("Essay")
        assertEquals(
            listOf("Research", "Write", "Submit").map { by.getValue(it).id }, dependencyIds(whole.dependenciesJson),
        )
        assertEquals(
            listOf("Draft", "Edit").map { by.getValue(it).id }, dependencyIds(by.getValue("Write").dependenciesJson),
        )
        assertEquals(by.getValue("Write").id, linked["Draft"])
        assertEquals(essay.id, linked["Write"])
        assertEquals(essay.assessment, whole.assessment)
        assertEquals(5 * min, whole.estimatedDurationMillis)
        assertEquals(out, applyDraft(out, essay.id, proposal.id, proposal.steps, false))
    }

    @Test
    fun `a smaller draft never shrinks a kept total`() {
        val steps = parseProposal("{\"steps\":[{\"name\":\"Submit\",\"minutes\":10}]}", essay.id, 1, "")!!.steps
        val out = applyDraft(listOf(essay), essay.id, "q", steps, keepTotal = true)
        assertEquals(300 * min, out.filter { it.id != essay.id }.sumOf { it.estimatedDurationMillis })
    }

    @Test
    fun `editing the tree moves among siblings and removes whole branches`() {
        val steps = proposal.steps
        val write = steps.first { it.name == "Write" }
        assertEquals(listOf("Research", "Read", "Notes", "Submit"), withoutBranch(steps, write.id).map { it.name })
        assertEquals(
            listOf("Write", "Draft", "Edit", "Research", "Read", "Notes", "Submit"),
            outline(moved(steps, write.id, -1)).map { it.first.name },
        )
        assertTrue(outline(withStep(steps, write.id)).map { it.second }.count { it == 1 } == 5)
    }

    @Test
    fun `a very deep or very long reply is capped, not a crash`() {
        var json = "{\"name\":\"leaf\",\"minutes\":5}"
        repeat(300) { json = "{\"name\":\"n\",\"steps\":[$json]}" }
        val deep = parseProposal("{\"steps\":[$json]}", essay.id, 1, "")!!
        assertEquals(100, deep.steps.size)
    }
}
