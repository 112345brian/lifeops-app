package com.lifeops.desktop

import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.scheduling.bufferChange
import com.lifeops.briefing.tasks.todayTasks
import com.lifeops.briefing.availability.NotAvailableException
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.WorkHours
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class DependenciesDesktopTest {
    private val root = File.createTempFile("deps", "").also { it.delete(); it.mkdirs() }
    private val now = Instant.parse("2027-01-04T09:00:00Z")
    private var clock = now.toEpochMilli() - 3_600_000
    private val zone = ZoneId.of("UTC")
    private val store = TaskStore(root, { clock++ }, zone)
    private val hours = WorkHours(Duration.ofHours(3))
    private val server = McpServer(store, { hours }, { now }, zone)

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun raw(name: String, args: String): JSONObject {
        val line = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
            .put("params", JSONObject().put("name", name).put("arguments", JSONObject(args))).toString()
        return JSONObject(server.handle(line)!!).getJSONObject("result")
    }

    private fun call(name: String, args: String): JSONObject {
        val result = raw(name, args)
        assertTrue(result.toString(), !result.getBoolean("isError"))
        return JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"))
    }

    @Test
    fun `the assistant tools set, show, reject and clear what a task waits for`() {
        val first = call("add_task", """{"title":"First","minutes":240}""").getString("id")
        val second = call("add_task", """{"title":"Second","due":"2027-01-04","waits_for":["$first"]}""")
        assertEquals("Waiting for First", second.getString("blocked"))
        val id = second.getString("id")

        assertEquals(1, call("list_tasks", "{}").getJSONArray("tasks").length())
        assertEquals(2, call("list_tasks", """{"include_upcoming":true}""").getJSONArray("tasks").length())
        // Four hours of undated work sit before today's deadline.
        assertEquals(2, call("deadline_fit", "{}").getInt("short_count"))
        assertTrue(raw("complete_task", """{"id":"$id"}""").getBoolean("isError"))
        assertTrue(raw("edit_task", """{"id":"$first","waits_for":["$id"]}""").getBoolean("isError"))
        assertTrue(raw("add_task", """{"title":"Third","waits_for":["nope"]}""").getBoolean("isError"))
        assertEquals(2, store.list().tasks.size)

        call("edit_task", """{"id":"$id","waits_for":[]}""")
        call("complete_task", """{"id":"$id"}""")
    }

    @Test
    fun `the window, the board and the day plan hold a waiting task back`() {
        val first = store.add("First", 60)
        val second = store.add("Second", 60, waitsFor = listOf(first.id))
        assertThrows(NotAvailableException::class.java) { store.setCompleted(second.id, true) }

        val board = todayTasks(NextTasksState(tasks = emptyList()), store.list().tasks, hours, now)
        assertEquals(listOf(first.id), board.tasks.map { it.id })
        val plan = evaluate(WatchState(), store.list().tasks, emptyList(), now.toEpochMilli(), hours, now, zone).plan
        assertEquals(listOf(first.id, second.id), plan.map { it.first })

        store.setCompleted(first.id, true)
        assertTrue(store.setCompleted(second.id, true).completed)
    }

    @Test
    fun `a follow-on waits for its task from the moment it is added`() {
        val first = store.add("First", 60)
        val next = store.add("Next", 60, extras = TaskExtras(waitsFor = listOf(first.id)))
        assertEquals("Waiting for First", call("list_tasks", """{"include_upcoming":true}""")
            .getJSONArray("tasks").let { all -> (0 until all.length()).map(all::getJSONObject) }
            .first { it.getString("id") == next.id }.getString("blocked"))
    }

    @Test
    fun `a new task takes the default buffer unless it is given one`() {
        store.changeHours(bufferChange(5))
        val plain = store.add("Plain", 60)
        assertEquals(5 to 5, plain.bufferBeforeMinutes to plain.bufferAfterMinutes)
        val given = store.add("Given", 60, extras = TaskExtras(details = TaskDetails()))
        assertEquals(0 to 0, given.bufferBeforeMinutes to given.bufferAfterMinutes)
        val id = call("add_task", """{"title":"Half","buffer_before_minutes":30}""").getString("id")
        val half = store.list().tasks.first { it.id == id }
        assertEquals(30 to 5, half.bufferBeforeMinutes to half.bufferAfterMinutes)
    }

    @Test
    fun `a start typed in a line is kept`() {
        val id = call("add_task", """{"line":"essay 2h from 2031-01-10"}""").getString("id")
        assertTrue(store.list().tasks.first { it.id == id }.earliestStartEpochMillis > now.toEpochMilli())
    }
}
