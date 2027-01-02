package com.lifeops.desktop

import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.tasks.FakePartRules
import com.lifeops.briefing.tasks.partIds
import com.lifeops.briefing.tasks.withoutPart
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class Issue32McpPartsTest {
    @get:Rule val folder = TemporaryFolder()
    private val zone = ZoneId.of("UTC")
    private val at = Instant.parse("2027-01-04T12:00:00Z")
    private val store by lazy { TaskStore(folder.root, { at.toEpochMilli() }, zone) }
    private val rules = FakePartRules()
    private val server by lazy {
        McpServer(store, { WorkHours(Duration.ofHours(2)) }, { at }, zone, rules = rules)
    }

    private fun call(name: String, args: String): Pair<String, Boolean> {
        val request = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
            .put("params", JSONObject().put("name", name).put("arguments", JSONObject(args)))
        val result = JSONObject(server.handle(request.toString())!!).getJSONObject("result")
        return result.getJSONArray("content").getJSONObject(0).getString("text") to result.getBoolean("isError")
    }

    private fun ok(name: String, args: String): JSONObject {
        val (text, failed) = call(name, args)
        assertTrue(text, !failed)
        return JSONObject(text)
    }

    private fun ids(array: JSONArray) = (0 until array.length()).map { array.getString(it) }

    private fun task(id: String) = store.list().tasks.single { it.id == id }

    @Test
    fun `parts and waiting-on are written, listed and cleared`() {
        val pack = store.add("Pack", 30).id
        val clean = store.add("Clean", 30).id
        val whole = ok("add_task", """{"title":"Move","parts":["$pack","$clean"],"parts_in_order":true,
            "waiting_on":"landlord","check_again":"2027-01-08"}""")
        val id = whole.getString("id")
        assertEquals(listOf(pack, clean), ids(whole.getJSONArray("parts")))
        assertEquals("landlord", whole.getString("waiting_on"))
        assertEquals("2027-01-08 00:00", whole.getString("check_again"))
        assertEquals(at.toEpochMilli(), task(id).createdAtEpochMillis)

        val only = ok("list_tasks", """{"part_of":"$id"}""").getJSONArray("tasks")
        assertEquals(listOf(pack, clean), (0 until only.length()).map { only.getJSONObject(it).getString("id") })
        assertEquals(1, ok("list_tasks", """{"waiting_on":true}""").getJSONArray("tasks").length())

        ok("edit_task", """{"id":"$id","parts":["$clean"],"waiting_on":""}""")
        assertEquals(listOf(clean), task(id).partIds)
        assertNull(task(id).waitingOn)
        assertNull(task(id).checkAgainEpochMillis)
    }

    @Test
    fun `a refused link or a bad value writes nothing`() {
        val pack = store.add("Pack", 30).id
        rules.refusal = "That would make a loop"
        val (text, failed) = call("add_task", """{"title":"Move","parts":["$pack"]}""")
        assertTrue(failed)
        assertEquals("That would make a loop", text)
        assertEquals(1, store.list().tasks.size)
        rules.refusal = null
        assertTrue(call("edit_task", """{"id":"$pack","title":"Changed","parts":["local:none"]}""").second)
        assertTrue(call("edit_task", """{"id":"$pack","title":"Changed","check_again":"2027-01-08"}""").second)
        assertEquals("Pack", task(pack).title)
    }

    @Test
    fun `finishing notes when and reopening forgets it`() {
        val id = store.add("Pack", 30).id
        ok("complete_task", """{"id":"$id"}""")
        assertNotNull(task(id).completedAtEpochMillis)
        ok("complete_task", """{"id":"$id","done":false}""")
        assertNull(task(id).completedAtEpochMillis)
    }

    private val feeds by lazy { Feeds(store, folder.root, {}, { emptyList() }, { at.toEpochMilli() }, zone, rules) }

    private fun send(vararg items: String): List<String> {
        val results = feeds.upsert("canvas", items.map(::JSONObject)).getJSONArray("results")
        return (0 until results.length()).map { results.getJSONObject(it).getString("result") }
    }

    private fun named(title: String) = store.list().tasks.single { it.title == title }

    private val essay = """{"id":"e","title":"Essay","parts":["o","d"],"parts_in_order":true,"waits_for":["r"],
        "waiting_on":"feedback","check_again":"2027-01-08"}"""
    private val others = arrayOf(
        """{"id":"o","title":"Outline"}""", """{"id":"d","title":"Draft"}""", """{"id":"r","title":"Read"}""",
    )

    @Test
    fun `a repeated feed call reports unchanged`() {
        assertEquals(List(4) { "added" }, send(essay, *others))
        assertEquals(listOf(named("Outline").id, named("Draft").id), named("Essay").partIds)
        assertEquals(listOf(named("Read").id), dependencyIds(named("Essay").dependenciesJson))
        assertEquals("feedback", named("Essay").waitingOn)
        assertEquals(at.toEpochMilli(), named("Essay").createdAtEpochMillis)
        assertEquals(List(4) { "unchanged" }, send(essay, *others))
    }

    @Test
    fun `the source drops its own links and does not put back what the user removed`() {
        send(essay, *others)
        val id = named("Essay").id
        val draft = named("Draft").id
        store.update(id) { it.withoutPart(draft) }
        assertEquals(List(4) { "unchanged" }, send(essay, *others))
        assertEquals(listOf(named("Outline").id), named("Essay").partIds)
        assertEquals(listOf("updated"), send("""{"id":"e","title":"Essay","parts":[],"waits_for":[]}"""))
        assertEquals(emptyList<String>(), named("Essay").partIds)
        assertEquals(emptyList<String>(), dependencyIds(named("Essay").dependenciesJson))
    }

    @Test
    fun `a task the source itself made wait can still be removed by it`() {
        send("""{"id":"e","title":"Essay","waits_for":["r"]}""", """{"id":"r","title":"Read"}""")
        assertEquals(1, feeds.remove("canvas", "task", listOf("e")).getInt("tasks_removed"))
    }

    @Test
    fun `a wait the user added holds the task`() {
        send("""{"id":"e","title":"Essay"}""")
        val mine = store.add("Mine", 30).id
        ok("edit_task", """{"id":"${named("Essay").id}","waits_for":["$mine"]}""")
        assertEquals(0, feeds.remove("canvas", "task", listOf("e")).getInt("tasks_removed"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a name never sent refuses the call`() {
        send("""{"id":"e","title":"Essay","parts":["nope"]}""")
    }
}
