package com.lifeops.desktop

import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.asUnits
import com.lifeops.briefing.items
import com.lifeops.briefing.withItem
import com.lifeops.briefing.ai.assessmentOf
import com.lifeops.briefing.ai.ownAssessment
import com.lifeops.briefing.ai.withAssessment
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class AssessmentCallersTest {
    private val zone = ZoneOffset.UTC
    private val dir = kotlin.io.path.createTempDirectory("assessment").toFile()
    private var now = Instant.parse("2027-01-04T08:00:00Z")
    private var reply = ""
    private var duringRun: () -> Unit = {}
    private val messages = mutableListOf<String>()
    private val grants = mutableListOf<Grant>()
    private val store = TaskStore(dir, { now.toEpochMilli() }, zone)
    private val attachments = AttachmentStore(dir) { now.toEpochMilli() }
    private val config = WatcherConfig(enabled = true, judge = true, worksheetFolders = listOf(dir.absolutePath),
        maxCallsPerDay = 0)
    private val hours = WorkHours(Duration.ofHours(3))

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun poll() = Watcher(
        dir, store,
        sync = { null },
        snapshot = {
            PhoneSnapshot(now.toEpochMilli(), BriefingState.empty(), NextTasksState(emptyList()), emptyList(), emptyList(),
                calendar = emptyList())
        },
        hours = { hours },
        config = { config },
        judge = { message, grant -> messages += message; grants += grant; duringRun(); Reply.Answered(reply) },
        now = { now },
        zone = zone,
    ).poll().also { now = now.plusSeconds(60) }

    private fun breakDown(id: String) {
        store.ask(id, now.toEpochMilli(), breakdown = true)
        poll()
    }

    private fun task(id: String): SyncTask = store.list().tasks.first { it.id == id }

    private fun steps(assessment: String, read: String = "[1]") = """{"shape":"steps",""" +
        """"steps":[{"name":"Outline","minutes":30,"why":"w"}],"assessment":"$assessment","read":$read}"""

    @Test
    fun `an unchanged file is sent once, a changed one again`() {
        val essay = store.add("Essay", 120)
        val brief = File(dir, "brief.txt").apply { writeText("Write 2000 words.") }
        attachments.addFile(essay.id, brief)
        reply = steps("2000 words, so by section")
        breakDown(essay.id)
        assertEquals(1, grants.last().files.size)
        assertEquals("2000 words, so by section", task(essay.id).ownAssessment!!.text)

        reply = steps("still by section", "[]")
        breakDown(essay.id)
        assertTrue(grants.last().files.isEmpty())
        val second = messages.last()
        assertTrue(second, "2000 words, so by section" in second.substringAfter("<<<DATA"))
        assertTrue(second, "\"covered\":\"not sent\"" in second)
        assertEquals("still by section", task(essay.id).ownAssessment!!.text)

        // Edited on this computer.
        attachments.localFiles(essay.id).single().second.writeText("Write 3000 words.")
        reply = steps("3000 words")
        breakDown(essay.id)
        assertEquals(1, grants.last().files.size)
        breakDown(essay.id)
        assertTrue(grants.last().files.isEmpty())

        // Cleared by the user: the file goes again.
        store.update(essay.id) { it.withAssessment("") }
        breakDown(essay.id)
        assertEquals(1, grants.last().files.size)
    }

    @Test
    fun `a file not read, or a reply without an assessment, covers nothing`() {
        val essay = store.add("Essay", 120)
        attachments.addFile(essay.id, File(dir, "brief.txt").apply { writeText("Brief.") })
        reply = steps("guessed from the title", "[]")
        breakDown(essay.id)
        breakDown(essay.id)
        assertEquals(1, grants.last().files.size)
        reply = """{"shape":"steps","steps":[{"name":"Outline","minutes":30}],"read":[1]}"""
        breakDown(essay.id)
        breakDown(essay.id)
        assertEquals(1, grants.last().files.size)
        assertEquals("guessed from the title", task(essay.id).ownAssessment!!.text)
    }

    @Test
    fun `breaking down a part reads and updates its whole`() {
        val essay = store.add("Essay", 240)
        val draft = store.add("Draft", 60)
        store.update(essay.id) { it.copy(partOrderJson = "{\"${draft.id}\":0}").withAssessment("argues for trams") }
        reply = steps("argues for trams; draft is two passes")
        breakDown(draft.id)
        assertTrue("argues for trams" in messages.last())
        assertTrue("\"part_of\":\"Essay\"" in messages.last())
        assertEquals("argues for trams; draft is two passes", task(essay.id).ownAssessment!!.text)
        assertNull(task(draft.id).assessment)
    }

    @Test
    fun `asking about one task sends its assessment and keeps the new one out of the answer`() {
        val essay = store.add("Essay", 900, "2027-01-05 22:00")
        store.update(essay.id) { it.withAssessment("sources must be primary") }
        poll()
        store.ask(essay.id, now.toEpochMilli())
        reply = "Start tonight.\nASSESSMENT T1: sources must be primary; allow for the archive"
        poll()
        assertTrue("sources must be primary" in messages.single().substringAfter("<<<DATA"))
        assertTrue("ASSESSMENT T1:" in messages.single())
        assertEquals("sources must be primary; allow for the archive", task(essay.id).ownAssessment!!.text)
        assertFalse("archive" in loadStatuses(dir).single().text)
        assertFalse("archive" in File(dir, "suggestions.jsonl").readText())
    }

    @Test
    fun `a rated worksheet is read again only when it changes`() {
        val sheet = File(dir, "set.txt").apply { writeText("1. Easy 2. Hard") }
        val set = store.add("Problem set", 120)
        store.update(set.id) { asUnits(it, 2).copy(sheet = sheet.absolutePath) }
        duringRun = {
            store.update(set.id) {
                var out = it
                items(it).forEach { item -> out = out.withItem(item.id, "effort" to 100) }
                out
            }
        }
        reply = "Fine.\nASSESSMENT T1: the second is a proof"
        fun ask() {
            store.ask(set.id, now.toEpochMilli())
            poll()
        }
        ask()
        assertEquals(sheet, grants.last().sheet)
        duringRun = {}
        ask()
        assertNull(grants.last().sheet)
        assertTrue("unchanged, covered by the assessment, not sent" in messages.last())
        sheet.writeText("1. Easy 2. Harder")
        ask()
        assertEquals(sheet, grants.last().sheet)
    }

    @Test
    fun `an MCP agent reads it through a part and writes it to the whole`() {
        val essay = store.add("Essay", 240)
        val draft = store.add("Draft", 60)
        store.update(essay.id) { it.copy(partOrderJson = "{\"${draft.id}\":0}") }
        val server = McpServer(store, { hours }, { now }, zone)
        fun call(name: String, args: JSONObject): JSONObject {
            val request = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                .put("params", JSONObject().put("name", name).put("arguments", args))
            val result = JSONObject(server.handle(request.toString())!!).getJSONObject("result")
            val text = result.getJSONArray("content").getJSONObject(0).getString("text")
            assertFalse(text, result.getBoolean("isError"))
            return JSONObject(text)
        }
        val said = call("set_estimate", JSONObject().put("id", draft.id).put("minutes", 90).put("assessment", "two passes"))
        assertEquals("two passes", said.getString("assessment"))
        assertEquals(essay.id, said.getString("assessment_of"))
        assertEquals("two passes", task(essay.id).ownAssessment!!.text)
        assertNull(task(draft.id).assessment)
        val all = store.list().tasks
        assertEquals("two passes", assessmentOf(task(draft.id), all)!!.text)

        val made = call("set_steps", JSONObject().put("id", essay.id).put("assessment", "by section")
            .put("steps", org.json.JSONArray().put(JSONObject().put("name", "Outline"))))
        assertEquals("by section", made.getString("assessment"))
        val listed = call("list_tasks", JSONObject()).getJSONArray("tasks")
        assertTrue((0 until listed.length()).any { listed.getJSONObject(it).optString("assessment") == "by section" })
        call("edit_task", JSONObject().put("id", draft.id).put("assessment", ""))
        assertNull(task(essay.id).assessment)
    }
}
