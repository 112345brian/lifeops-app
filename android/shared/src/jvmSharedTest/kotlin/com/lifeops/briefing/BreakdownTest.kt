package com.lifeops.briefing

import com.lifeops.briefing.attach.Attachment
import com.lifeops.briefing.attach.Kind
import com.lifeops.briefing.attach.Proposal
import com.lifeops.briefing.attach.acceptProposal
import com.lifeops.briefing.attach.attachProblem
import com.lifeops.briefing.attach.cleanLink
import com.lifeops.briefing.attach.cleanName
import com.lifeops.briefing.attach.parseProposal
import com.lifeops.briefing.attach.signature
import com.lifeops.briefing.attach.storedExtension
import com.lifeops.briefing.sync.Ask
import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BreakdownTest {
    private val task = SyncTask("t1", "Essay", 3_600_000, earliestStartEpochMillis = 0)

    @Test
    fun `a line about an attachment comes back as it was, and a bad one is dropped`() {
        val link = Attachment("0123456789abcdef", "t1", 5, Kind.LINK, url = "https://example.com/a")
        assertEquals(link, Attachment.parse(link.toLine()))
        val local = Attachment("0123456789abcdef", "t1", 5, Kind.FILE, "a.pdf", size = 3)
        assertEquals(local, Attachment.parse(local.toLine()))
        assertNull(Attachment.parse(local.copy(id = "../../etc").toLine()))
        assertNull(Attachment.parse(local.copy(name = "a.exe").toLine()))
        assertNull(Attachment.parse(local.copy(chunks = 5, sha = "0".repeat(64)).toLine()))
        assertNull(Attachment.parse(link.copy(url = "file:///c:/x").toLine()))
        assertNull(Attachment.parse(Ask("a", 5, "t1", true).toLine()))
    }

    @Test
    fun `what can be attached`() {
        assertEquals("txt", storedExtension("Brief.DOCX"))
        assertNull(storedExtension("a.exe"))
        assertEquals("Over 10 MB", attachProblem("a.pdf", 11L * 1024 * 1024, emptyList()))
        assertNull(cleanLink("javascript:alert(1)"))
        assertEquals("pdf", cleanName("x".repeat(300) + ".pdf").substringAfterLast('.'))
        val a = Attachment("aaaaaaaaaaaa", "t1", 1, Kind.NOTE, text = "x")
        assertEquals("aaaaaaaaaaaa", signature(listOf(a, a.copy(id = "bbbbbbbbbbbb", kind = Kind.REMOVE))))
    }

    @Test
    fun `an ask for steps keeps its kind on the wire`() {
        assertTrue(Ask.parse(Ask("a", 5, "t1", true).toLine())!!.breakdown)
        assertTrue(!Ask.parse(Ask("a", 5, "t1").toLine())!!.breakdown)
    }

    @Test
    fun `a reply becomes a proposal for the task asked about, whatever it names`() {
        val p = parseProposal(
            "Here: {\"task\":\"other\",\"shape\":\"units\",\"steps\":[{\"name\":\"Q1\",\"minutes\":20},{\"name\":\"\",\"minutes\":5}," +
                "{\"name\":\"Q2\",\"minutes\":0}],\"questions\":[\"Which edition?\"]}",
            "t1", 9, "sig",
        )!!
        assertEquals("t1", p.task)
        assertEquals(listOf("Q1"), p.steps.map { it.name })
        assertEquals(listOf("Which edition?"), p.questions)
        assertEquals(p, Proposal.from(p.toJson()))
        assertNull(parseProposal("no json", "t1", 9, ""))
        assertNull(parseProposal("{\"steps\":[]}", "t1", 9, ""))
    }

    @Test
    fun `accepting keeps the proposed number and an edit counts as the user's own`() {
        val p = parseProposal(
            "{\"steps\":[{\"name\":\"Outline\",\"minutes\":30},{\"name\":\"Draft\",\"minutes\":90}]}", "t1", 9, "",
        )!!
        val made = acceptProposal(task, p.shape, listOf(p.steps[0], p.steps[1].copy(minutes = 120)))
        val (outline, draft) = items(made)
        assertEquals(STEPS, made.shape)
        assertEquals(30 * 60_000L, outline.claudeMillis)
        // The accepted plan is what the user agreed to, so the steps add up to the total.
        assertEquals(30 * 60_000L, outline.userMillis)
        assertEquals(150 * 60_000L, made.estimatedDurationMillis)
        assertEquals(90 * 60_000L, draft.claudeMillis)
        assertEquals(120 * 60_000L, draft.userMillis)
    }

    @Test
    fun `long names and reasons are cut between words, not mid-word`() {
        assertEquals("short", clipWords("short", 40))
        assertEquals("alpha beta…", clipWords("alpha beta gamma", 12))
        // The word ends exactly where the cut falls.
        assertEquals("alpha beta…", clipWords("alpha beta gamma", 11))
        assertEquals("x".repeat(9) + "…", clipWords("x".repeat(30), 10))
        val why = "Reading both chapters, then the worked examples, with some allowance for code that fails at first run"
        val name = "Q2: When median beats mean, and when it does not at all"
        val p = parseProposal("{\"steps\":[{\"name\":\"$name\",\"minutes\":30,\"why\":\"$why\"}]}", "t1", 9, "")!!
        assertEquals("Q2: When median beats mean, and when it…", p.steps[0].name)
        assertEquals(why, p.steps[0].why)
        assertEquals(why, items(acceptProposal(task, p.shape, p.steps))[0].why)
        assertEquals(why, items(acceptProposal(task, UNITS, p.steps))[0].why)
        val long = parseProposal("{\"steps\":[{\"name\":\"a\",\"minutes\":1,\"why\":\"${"word ".repeat(100)}\"}]}", "t1", 9, "")!!
        assertTrue(long.steps[0].why.length <= MAX_WHY && long.steps[0].why.endsWith("word…"))
    }

    @Test
    fun `problem items are units in order with their names`() {
        val p = parseProposal(
            "{\"shape\":\"units\",\"steps\":[{\"name\":\"Q1\",\"minutes\":10},{\"name\":\"Q2\",\"minutes\":15}]}", "t1", 9, "",
        )!!
        val made = acceptProposal(task, p.shape, p.steps)
        assertEquals(UNITS, made.shape)
        assertEquals(listOf("Q1", "Q2"), items(made).map { it.name })
        assertEquals(15 * 60_000L, items(made)[1].claudeMillis)
    }
}
