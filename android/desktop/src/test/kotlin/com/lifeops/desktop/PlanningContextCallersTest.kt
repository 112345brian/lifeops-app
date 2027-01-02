package com.lifeops.desktop

import com.lifeops.briefing.ai.ABOUT_KEY
import com.lifeops.briefing.ai.Person
import com.lifeops.briefing.scheduling.WorkHours
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class PlanningContextCallersTest {
    @get:Rule val folder = TemporaryFolder()
    private val zone = ZoneId.of("UTC")
    private val at = Instant.parse("2027-01-04T12:00:00Z")
    private val store by lazy { TaskStore(folder.root, { at.toEpochMilli() }, zone) }
    private val person = Person(mapOf(ABOUT_KEY to "I study at night."))
    private val hours = WorkHours(Duration.ofHours(2))

    private fun send(method: String, params: String = "{}") = JSONObject(
        McpServer(store, { hours }, { at }, zone).handle(
            JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method).put("params", JSONObject(params)).toString(),
        )!!,
    ).getJSONObject("result")

    @Test
    fun `an MCP client is told to read the context and gets About me from it`() {
        store.changeHours(mapOf(ABOUT_KEY to "I study at night."))
        assertEquals("I study at night.", desktopPerson(store.list().stored, null).settings[ABOUT_KEY])
        assertTrue("get_context" in send("initialize").getString("instructions"))
        val tools = send("tools/list").getJSONArray("tools")
        val told = (0 until tools.length()).map { tools.getJSONObject(it) }.associate { it.getString("name") to it.getString("description") }
        for (name in listOf("list_tasks", "edit_task", "set_steps", "set_hours")) assertTrue(name, "get_context" in told.getValue(name))
        val text = send("tools/call", """{"name":"get_context","arguments":{}}""")
            .getJSONArray("content").getJSONObject(0).getString("text")
        assertTrue(text, "I study at night." in text)
    }

    @Test
    fun `the watcher's messages carry it outside the data block`() {
        val task = store.add("Essay", 60)
        val judgment = judgmentMessage(
            listOf(Trigger(TriggerKind.ASKED, "ask:1", task.id, 0)), listOf(task), emptyList(), emptyMap(), hours, at, zone,
            person = person,
        )
        val breakdown = breakdownMessage(task, emptyList(), emptyList(), listOf(task), at, zone, person = person, hours = hours)
        for (message in listOf(judgment, breakdown)) {
            assertTrue(message, "I study at night." in message.substringAfter("<<<CONTEXT "))
        }
    }

    /** Every place that asks a model about the user's work says who they are, from what is stored. */
    @Test
    fun `no caller passes an empty person`() {
        val roots = listOf("src/main/kotlin", "../app/src/main/kotlin", "../shared/src/jvmSharedMain/kotlin").map(::File)
        val sources = roots.onEach { assertTrue(it.absolutePath, it.isDirectory) }
            .flatMap { it.walk().filter { file -> file.extension == "kt" }.toList() }
        val asks = Regex("\\b(orderPrompt|askSummary|judgmentMessage|breakdownMessage)\\(")
        val callers = sources.filter { file ->
            file.readLines().any { asks.containsMatchIn(it) && !it.trimStart().startsWith("fun ") && " fun " !in it }
        }
        assertTrue(callers.size >= 5)
        for (file in callers) {
            val text = file.readText()
            assertTrue(file.name, Regex("desktopPerson\\(|phonePerson\\(|person: Person").containsMatchIn(text))
        }
        for (file in sources.filter { it.name != "PlanningContext.kt" && it.name != "JudgePrompt.kt" }) {
            assertTrue(file.name, "Person()" !in file.readText())
        }
    }
}
