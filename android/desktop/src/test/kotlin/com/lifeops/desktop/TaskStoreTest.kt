package com.lifeops.desktop

import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.data.NextTasksState
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import com.lifeops.briefing.scheduling.WorkHours
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class TaskStoreTest {
    private val root = File.createTempFile("tasks", "").also { it.delete(); it.mkdirs() }
    private var clock = Instant.parse("2027-01-04T09:00:00Z").toEpochMilli()

    private fun store(name: String) = TaskStore(File(root, name), { clock++ }, ZoneId.of("UTC"))

    private val server = McpServer(
        store("mcp"), { WorkHours(Duration.ofHours(2)) }, { Instant.parse("2027-01-04T09:00:00Z") }, ZoneId.of("UTC"),
        phone = { phone },
    )
    private var phone: PhoneSnapshot? = null

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun `the old sync folder is taken in once, without losing anything`() {
        val folder = File(root, "old").apply { mkdirs() }
        val op = TaskOp("phone", 5, "local:x", mapOf("title" to "From the phone", "estimatedDurationMillis" to 60_000L,
            "earliestStartEpochMillis" to 0L))
        File(folder, "tasks-ops-phone.jsonl").writeText(op.toLine() + "\n")
        File(folder, "lifeops-snapshot.json").writeText("old snapshot")
        val desk = store("desk")
        desk.add("Mine", 30)
        desk.importFolder(folder)
        assertEquals(setOf("Mine", "From the phone"), desk.list().tasks.map { it.title }.toSet())
        assertEquals("old snapshot", File(root, "desk/lifeops-snapshot.json").readText())
        desk.delete("local:x")
        desk.importFolder(folder)
        assertEquals(listOf("Mine"), desk.list().tasks.map { it.title })
        assertEquals(2, folder.listFiles()!!.size)
        // A folder that is not there is tried again, not marked as done.
        val other = store("other")
        other.importFolder(File(root, "nowhere"))
        other.importFolder(folder)
        assertEquals("From the phone", other.list().tasks.single().title)
    }

    @Test
    fun `bad input is refused and nothing is written`() {
        val desk = store("desk")
        listOf<() -> Unit>(
            { desk.add("  ", 30) },
            { desk.add("x", 0) },
            { desk.add("x", 30, "tomorrow") },
            { desk.add("x", 30, priority = 9) },
            { desk.edit("nope", title = "x") },
        ).forEach { assertTrue(runCatching(it).exceptionOrNull() is IllegalArgumentException) }
        assertTrue(desk.list().tasks.isEmpty())
    }

    @Test
    fun `two stores on one state folder lose nothing`() {
        val threads = (1..4).map { n ->
            Thread { repeat(5) { TaskStore(File(root, "desk")).add("t$n-$it", 15) } }.apply { start() }
        }
        threads.forEach { it.join() }
        assertEquals(20, store("desk").list().tasks.size)
    }

    @Test
    fun `the phone's calendar is listed and counts against deadlines`() {
        fun at(text: String) = Instant.parse(text)
        val busy = CalendarEvent("Exam", TimeSpan(at("2027-01-04T09:00:00Z"), at("2027-01-04T16:00:00Z")), false, true)
        val day = CalendarEvent("Holiday", TimeSpan(at("2027-01-06T00:00:00Z"), at("2027-01-07T00:00:00Z")), true, false)
        tool("add_task", JSONObject("""{"title":"Essay","minutes":120,"due":"2027-01-04 17:00"}"""))
        assertEquals(0, tool("deadline_fit").first.getInt("short_count"))
        assertEquals(0, tool("list_events").first.getJSONArray("events").length())
        phone = PhoneSnapshot(
            at("2027-01-04T08:00:00Z").toEpochMilli(), BriefingState.empty(), NextTasksState(emptyList()),
            emptyList(), emptyList(), calendar = listOf(day, busy),
        )
        assertEquals(1, tool("deadline_fit").first.getInt("short_count"))
        val events = tool("list_events").first.getJSONArray("events")
        assertEquals("Exam", events.getJSONObject(0).getString("title"))
        assertEquals("2027-01-06", events.getJSONObject(1).getString("end"))
        assertEquals(1, tool("list_events", JSONObject("""{"days":1}""")).first.getJSONArray("events").length())
        assertTrue(tool("list_events", JSONObject("""{"days":30}""")).second)
    }

    private fun send(method: String, params: JSONObject? = null): JSONObject = JSONObject(
        server.handle(JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method).putOpt("params", params).toString())!!,
    )

    private fun tool(name: String, arguments: JSONObject = JSONObject()): Pair<JSONObject, Boolean> {
        val result = send("tools/call", JSONObject().put("name", name).put("arguments", arguments)).getJSONObject("result")
        val text = result.getJSONArray("content").getJSONObject(0).getString("text")
        val failed = result.getBoolean("isError")
        return (if (failed) JSONObject().put("message", text) else JSONObject(text)) to failed
    }

    @Test
    fun `the server speaks the protocol`() {
        val hello = send("initialize", JSONObject().put("protocolVersion", "2025-06-18")).getJSONObject("result")
        assertEquals("2025-06-18", hello.getString("protocolVersion"))
        assertTrue(hello.getJSONObject("capabilities").has("tools"))
        assertNull(server.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
        assertEquals(6, send("tools/list").getJSONObject("result").getJSONArray("tools").length())
        assertEquals(-32601, send("resources/list").getJSONObject("error").getInt("code"))
        assertEquals(-32602, send("tools/call", JSONObject().put("name", "delete_task")).getJSONObject("error").getInt("code"))
        assertEquals(-32700, JSONObject(server.handle("{oops")!!).getJSONObject("error").getInt("code"))
        assertEquals(-32600, JSONObject(server.handle("[]")!!).getJSONObject("error").getInt("code"))
    }

    @Test
    fun `the tools add, edit, complete and judge deadlines`() {
        val added = tool("add_task", JSONObject("""{"title":"Essay","minutes":180,"due":"2027-01-04 17:00"}""")).first
        val id = added.getString("id")
        val fit = tool("deadline_fit").first
        assertEquals(1, fit.getInt("short_count"))
        val row = fit.getJSONArray("with_deadline").getJSONObject(0)
        assertEquals("Late by 1 day. Move this", row.getString("verdict"))
        assertEquals(1, row.getInt("late_days"))
        assertEquals(0, tool("deadline_fit", JSONObject("""{"hours_per_day":8}""")).first.getInt("short_count"))
        assertEquals("Essay 2", tool("edit_task", JSONObject().put("id", id).put("title", "Essay 2")).first.getString("title"))
        assertTrue(tool("complete_task", JSONObject().put("id", id)).first.getBoolean("done"))
        assertEquals(0, tool("list_tasks").first.getJSONArray("tasks").length())
        assertEquals(1, tool("list_tasks", JSONObject("""{"include_done":true}""")).first.getJSONArray("tasks").length())
        assertTrue(tool("add_task", JSONObject("""{"title":"x","minutes":"ten"}""")).second)
        assertTrue(tool("complete_task", JSONObject("""{"id":"nope"}""")).second)
        assertFalse(store("mcp").list().tasks.isEmpty())
    }

    @Test
    fun `add_task reads a line, and a preview saves nothing`() {
        // Monday 2027-01-04, 09:00 UTC.
        val line = JSONObject().put("line", "essay 2h @friday !high every week")
        val preview = tool("add_task", JSONObject(line.toString()).put("preview", true)).first
        assertEquals("essay", preview.getString("title"))
        assertEquals("2 h · Due Fri Jan 8, 11:59 PM · High · Every week", preview.getString("understood"))
        assertTrue(store("mcp").list().tasks.isEmpty())

        val saved = tool("add_task", line).first
        assertEquals("essay", saved.getString("title"))
        assertEquals(120, saved.getInt("minutes"))
        assertEquals("2027-01-08 23:59", saved.getString("due"))
        assertEquals(1, saved.getInt("priority"))
        assertEquals("week", JSONObject(store("mcp").list().tasks.single().recurrenceJson!!).getString("unit"))

        // Fields given win; a line without a time takes 30 minutes.
        val other = tool("add_task", JSONObject("""{"line":"call friday","due":"2027-01-05","priority":2}""")).first
        assertEquals(listOf("call", 30, "2027-01-05 23:59", 2),
            listOf(other.getString("title"), other.getInt("minutes"), other.getString("due"), other.getInt("priority")))
        // A title is taken as written, and still needs minutes.
        assertEquals("Read Friday", tool("add_task", JSONObject("""{"title":"Read Friday","minutes":5}""")).first.getString("title"))
        assertTrue(tool("add_task", JSONObject("""{"title":"x"}""")).second)
        assertTrue(tool("add_task", JSONObject("""{"title":"x","line":"y","minutes":5}""")).second)
        assertTrue(tool("add_task", JSONObject("""{"line":"  "}""")).second)
    }

    @Test
    fun `a tick goes to the right place`() {
        val desk = store("desk")
        val task = desk.add("Mine", 30)
        val ticked = mutableListOf<String>()
        val commands = object : TaskCommands {
            override fun add(title: String, minutes: Long, due: String, priority: Int, recurrenceJson: String?) = Unit
            override fun edit(id: String, title: String, minutes: Long, due: String, priority: Int) = Unit
            override fun setCompleted(id: String, completed: Boolean) {
                ticked.add("shared:$id")
            }
            override fun delete(id: String) = Unit
        }
        val complete = completer(desk.list().tasks, commands) { ticked.add("remote:$it") }!!
        complete(task.id)
        complete("77")
        assertEquals(listOf("shared:${task.id}", "remote:77"), ticked)

        val board = withSharedTasks(NextTasksState(listOf(NextTask("77", "Theirs", null))), desk.list().tasks,
            WorkHours(Duration.ofHours(3)), Instant.parse("2027-01-04T09:00:00Z"))
        assertEquals(listOf("77", task.id), board.tasks.map { it.id })
    }
}
