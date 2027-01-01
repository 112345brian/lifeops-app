package com.lifeops.desktop

import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.sync.EventRequest
import com.lifeops.briefing.sync.feedColumns
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId

/** Event requests are caught here; no calendar is written. */
class FeedsTest {
    private val zone = ZoneId.of("UTC")
    private val start = Instant.parse("2027-01-04T12:00:00Z").toEpochMilli()
    private val dir: File = Files.createTempDirectory("feeds").toFile()
    private val store = TaskStore(dir, { start }, zone)
    private val sent = mutableListOf<EventRequest>()
    private val feeds = Feeds(
        store, dir, { sent += it }, { listOf(CalCalendar(3, "Home", writable = true)) }, { start }, zone,
    )

    @After
    fun clean() {
        dir.deleteRecursively()
    }

    private fun items(vararg json: String) = json.map(::JSONObject)

    private fun upsert(vararg json: String): List<String> {
        val results = feeds.upsert("canvas", items(*json)).getJSONArray("results")
        return (0 until results.length()).map { results.getJSONObject(it).getString("result") }
    }

    private fun essay(due: String = "2027-01-10 17:00", title: String = "Essay") =
        """{"id":"a1","title":"$title","due":"$due","list":"Stats"}"""

    private fun at(text: String) = Instant.parse(text).toEpochMilli()

    private fun tasks() = store.list().tasks

    @Test
    fun oneIdIsOneTaskAndDatesMove() {
        assertEquals(listOf("added"), upsert(essay()))
        assertEquals(listOf("unchanged"), upsert(essay()))
        assertEquals(listOf("updated"), upsert(essay("2027-01-12T23:59:00-01:00")))
        val task = tasks().single()
        assertEquals("Essay", task.title)
        assertEquals("Stats", task.tags.firstOrNull())
        assertEquals(at("2027-01-13T00:59:00Z"), task.deadlineEpochMillis)
    }

    @Test
    fun whatTheUserChangedStaysAndTheRestFollows() {
        upsert(essay())
        val id = tasks().single().id
        store.edit(id, title = "My essay")
        upsert(essay("2027-01-11 17:00", "Essay 2"))
        assertEquals("My essay", tasks().single().title)
        assertEquals(at("2027-01-11T17:00:00Z"), tasks().single().deadlineEpochMillis)
        store.edit(id, due = "2027-01-08 09:00")
        upsert(essay("2027-01-20 17:00", "Essay 2"))
        assertEquals(at("2027-01-08T09:00:00Z"), tasks().single().deadlineEpochMillis)
    }

    @Test
    fun finishedAndDeletedAreLeft() {
        upsert(essay(), """{"id":"a2","title":"Quiz"}""")
        val (one, two) = listOf("Essay", "Quiz").map { title -> tasks().single { it.title == title }.id }
        store.setCompleted(one, true)
        store.delete(two)
        assertEquals(listOf("left", "left"), upsert(essay("2027-02-01"), """{"id":"a2","title":"Quiz"}"""))
        assertEquals(listOf(one), tasks().map { it.id })
        assertEquals(at("2027-01-10T17:00:00Z"), tasks().single().deadlineEpochMillis)
    }

    @Test
    fun removingASourceTakesItsThingsOnly() {
        store.add("Mine", 60)
        upsert(essay(), """{"id":"a2","title":"Quiz"}""")
        store.setCompleted(tasks().single { it.title == "Quiz" }.id, true)
        assertEquals(2, feeds.remove("canvas", null, null).getInt("tasks_removed"))
        assertEquals(listOf("Mine"), tasks().map { it.title })
        // The open one may be offered again; the finished one stays finished.
        assertEquals(listOf("added", "left"), upsert(essay(), """{"id":"a2","title":"Quiz"}"""))
        assertEquals(2, tasks().size)
    }

    @Test
    fun aBadItemStopsTheWholeCall() {
        assertThrows(IllegalArgumentException::class.java) { upsert(essay(), """{"id":"a2","due":"2027-01-09"}""") }
        assertThrows(IllegalArgumentException::class.java) { feeds.upsert("Bad Name", items(essay())) }
        assertEquals(0, tasks().size)
    }

    @Test
    fun eventsAreSentOnceAndRemovedByTheSameKey() {
        val lecture = """{"kind":"event","id":"e1","title":"Lecture","start":"2027-01-06 15:00","location":"Room 1"}"""
        assertEquals(listOf("added"), upsert(lecture))
        assertEquals(listOf("unchanged"), upsert(lecture))
        assertEquals(listOf("updated"), upsert(lecture.replace("Room 1", "Room 2")))
        assertEquals(1, feeds.remove("canvas", "event", listOf("e1")).getInt("events_removed"))
        assertEquals(listOf(false, false, true), sent.map { it.remove })
        assertEquals(1, sent.map { it.key }.distinct().size)
        assertEquals(3L, sent.first().calendar)
        assertEquals(sent[1], EventRequest.parse(sent[1].toLine()))
        assertTrue(sent.first().toLine().contains("feed-event"))
    }

    @Test
    fun theServerOffersTheDoorAndWaitsForSync() {
        val server = McpServer(store, { error("not asked") }, zone = zone, feeds = feeds, pull = { "offline" })
        val reply = server.handle(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"feed_upsert","arguments":{"source":"canvas","items":[${essay()}]}}}""",
        )!!
        assertTrue(JSONObject(reply).getJSONObject("result").getBoolean("isError"))
        assertEquals(0, tasks().size)
    }

    @Test
    fun anUpdateWritesOnlyWhatIsStillTheSources() {
        val written = mapOf("title" to "A", "eventLocation" to "1", "dtstart" to "10")
        val current = written + ("title" to "Mine")
        val next = mapOf("title" to "B", "eventLocation" to "2", "dtstart" to "10")
        assertEquals(setOf("eventLocation"), feedColumns(current, written, next))
    }
}
