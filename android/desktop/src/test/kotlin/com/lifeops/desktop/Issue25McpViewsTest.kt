package com.lifeops.desktop

import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.views.SavedView
import com.lifeops.briefing.views.TaskFilter
import com.lifeops.briefing.views.savedViewJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class Issue25McpViewsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val at = Instant.parse("2027-01-04T12:00:00Z")
    private val zone = ZoneId.of("UTC")
    private val store by lazy { TaskStore(folder.root, { at.toEpochMilli() }, zone) }
    private val server by lazy { McpServer(store, { WorkHours(Duration.ofHours(2)) }, { at }, zone) }

    private fun call(name: String, args: String): Pair<String, Boolean> {
        val request = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
            .put("params", JSONObject().put("name", name).put("arguments", JSONObject(args)))
        val result = JSONObject(server.handle(request.toString())!!).getJSONObject("result")
        return result.getJSONArray("content").getJSONObject(0).getString("text") to result.getBoolean("isError")
    }

    private fun list(args: String): JSONObject {
        val (text, failed) = call("list_tasks", args)
        assertTrue(text, !failed)
        return JSONObject(text)
    }

    private fun titles(answer: JSONObject): List<String> {
        val tasks: JSONArray = answer.getJSONArray("tasks")
        return (0 until tasks.length()).map { tasks.getJSONObject(it).getString("title") }
    }

    @Test
    fun `a view lists what the apps show in it, finished tasks included`() {
        store.add("Loose", 30)
        val tagged = store.add("Tagged", 30).id
        store.update(tagged) { it.copy(tags = listOf("Course"), completed = true) }
        assertEquals(listOf("Loose"), titles(list("""{"view":"inbox"}""")))
        assertEquals(listOf("Tagged"), titles(list("""{"view":"done"}""")))
        assertEquals(listOf("Tagged"), titles(list("""{"view":"list:Course"}""")))
    }

    @Test
    fun `a saved view is found by name, and a grouped one says its groups`() {
        store.add("Write essay", 30)
        store.add("Laundry", 30)
        store.changeHours(mapOf("view:1" to savedViewJson(SavedView("1", "Essays", TaskFilter(text = "essay")))))
        assertEquals(listOf("Write essay"), titles(list("""{"view":"essays"}""")))
        val board = list("""{"view":"Board"}""")
        assertEquals("Ready", board.getJSONArray("groups").getJSONObject(0).getString("title"))
        assertEquals(2, board.getJSONArray("groups").getJSONObject(0).getJSONArray("ids").length())
    }

    @Test
    fun `an unknown view is refused with the ones there are`() {
        val (text, failed) = call("list_tasks", """{"view":"nothing"}""")
        assertTrue(failed)
        assertTrue(text, "Has steps" in text)
    }
}
