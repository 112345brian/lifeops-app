package com.lifeops.desktop

import com.lifeops.briefing.sync.TaskSyncState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId

/** Canvas is a fake throughout; no request leaves the test. */
class CanvasSourceTest {
    private val zone = ZoneId.of("UTC")
    private val start = Instant.parse("2027-01-04T12:00:00Z").toEpochMilli()
    private val dir: File = Files.createTempDirectory("canvas").toFile()
    private val store = TaskStore(dir, { start }, zone)

    @After
    fun clean() {
        dir.deleteRecursively()
    }

    private class Fake(var offered: List<SourcedTask>) : TaskSource {
        override val name = "canvas"
        override fun tasks() = offered
    }

    private fun at(text: String) = Instant.parse(text).toEpochMilli()

    private fun work(id: Int, due: String?, title: String = "Problem set $id") =
        SourcedTask("assignment:$id", title, due?.let(::at), list = "AS.100", notes = "https://canvas.test/$id")

    private fun tasks() = store.list().tasks

    @Test
    fun nothingIsMadeTwice() {
        val source = Fake(listOf(work(1, "2027-01-10T23:59:00Z"), work(1, "2027-01-10T23:59:00Z")))
        assertTrue(store.bringIn(source))
        assertFalse(store.bringIn(source))
        val task = tasks().single()
        assertEquals("local:canvas-assignment:1", task.id)
        assertEquals("AS.100", task.listName)
        assertEquals("[canvas-ref: assignment:1]\nhttps://canvas.test/1", task.notes)
        assertEquals(at("2027-01-10T23:59:00Z"), task.deadlineEpochMillis)

        // Without its memory, the id still says it is here.
        File(dir, "canvas-seen.json").delete()
        assertFalse(store.bringIn(source))
        assertEquals(1, tasks().size)
    }

    @Test
    fun aMarkedTaskOfAnyIdCounts() {
        val old = store.add("Renamed", 60, notes = "[canvas-ref: assignment:1:phase:2] (part 2 of 3)")
        assertFalse(store.bringIn(Fake(listOf(work(1, "2027-01-10T23:59:00Z")))))
        assertEquals(listOf(old.id), tasks().map { it.id })
    }

    @Test
    fun anUnmarkedTaskOfTheSameCourseAndTitleCounts() {
        store.add("M02: Problem set 1 [AS.100]", 60)
        store.add("Problem set 2 — Draft", 60, listName = "as.100")
        store.add("Problem set 3", 60, listName = "Home")
        store.bringIn(Fake((1..3).map { work(it, "2027-01-10T23:59:00Z") }))
        assertEquals(4, tasks().size)
        assertEquals(1, tasks().count { it.id == "local:canvas-assignment:3" })
    }

    @Test
    fun aDeadlineFollowsCanvasUnlessTheUserMovedIt() {
        val source = Fake(listOf(work(1, "2027-01-10T23:59:00Z"), work(2, "2027-01-10T23:59:00Z")))
        store.bringIn(source)
        store.edit("local:canvas-assignment:2", due = "2027-01-08 17:00")
        source.offered = listOf(work(1, "2027-01-12T23:59:00Z"), work(2, "2027-01-12T23:59:00Z"))
        assertTrue(store.bringIn(source))
        val due = tasks().associate { it.id to it.deadlineEpochMillis }
        assertEquals(at("2027-01-12T23:59:00Z"), due["local:canvas-assignment:1"])
        assertEquals(at("2027-01-08T17:00:00Z"), due["local:canvas-assignment:2"])
    }

    @Test
    fun anEarlierDateAlsoPullsInThePhasesItOvertakes() {
        store.add("Draft", 60, "2027-01-15", notes = "[canvas-ref: assignment:1:phase:1]")
        store.add("Submit", 60, "2027-01-20 23:59", notes = "[canvas-ref: assignment:1:phase:2]")
        val source = Fake(listOf(work(1, "2027-01-20T23:59:00Z")))
        store.bringIn(source)
        source.offered = listOf(work(1, "2027-01-12T23:59:00Z"))
        store.bringIn(source)
        assertEquals(List(2) { at("2027-01-12T23:59:00Z") }, tasks().map { it.deadlineEpochMillis })
    }

    @Test
    fun finishedStaysFinished() {
        val source = Fake(listOf(work(1, "2027-01-10T23:59:00Z")))
        store.bringIn(source)
        store.setCompleted("local:canvas-assignment:1", true)
        source.offered = listOf(work(1, "2027-01-20T23:59:00Z"))
        assertFalse(store.bringIn(source))
        val task = tasks().single()
        assertTrue(task.completed)
        assertEquals(at("2027-01-10T23:59:00Z"), task.deadlineEpochMillis)
    }

    @Test
    fun whatWasDeletedStaysDeleted() {
        val source = Fake(listOf(work(1, "2027-01-10T23:59:00Z")))
        store.bringIn(source)
        store.delete("local:canvas-assignment:1")
        assertFalse(store.bringIn(source))
        File(dir, "canvas-seen.json").delete()
        val ops = TaskSyncState.load(File(dir, "tasks-state.jsonl")).log.size
        assertFalse(store.bringIn(source))
        assertEquals(emptyList<String>(), tasks().map { it.id })
        assertEquals(ops, TaskSyncState.load(File(dir, "tasks-state.jsonl")).log.size)
    }

    @Test
    fun workAlreadyPastDueIsNotAddedUntilItMovesAhead() {
        val source = Fake(listOf(work(1, "2027-01-01T23:59:00Z"), work(2, null)))
        store.bringIn(source)
        assertEquals(listOf("local:canvas-assignment:2"), tasks().map { it.id })
        source.offered = listOf(work(1, "2027-01-09T23:59:00Z"), work(2, "2027-01-11T23:59:00Z"))
        store.bringIn(source)
        assertEquals(2, tasks().size)
        assertEquals(
            at("2027-01-11T23:59:00Z"),
            tasks().first { it.id == "local:canvas-assignment:2" }.deadlineEpochMillis,
        )
    }

    @Test
    fun aFailedReadWritesNothing() {
        val source = object : TaskSource {
            override val name = "canvas"
            override fun tasks(): List<SourcedTask> = throw IOException("no")
        }
        assertThrows(IOException::class.java) { store.bringIn(source) }
        assertFalse(File(dir, "tasks-state.jsonl").exists())
    }

    @Test
    fun canvasIsReadPageByPageWithTheTokenInTheHeader() {
        val urls = mutableListOf<String>()
        val source = CanvasSource("https://canvas.test/", " secret ") { url, headers ->
            urls += url
            assertEquals("Bearer secret", headers["Authorization"])
            when {
                "page=2" in url -> "[]"
                "/assignments" !in url -> """[{"id":7,"course_code":"AS.100"},{"id":8,"access_restricted_by_date":true}]"""
                else -> """[{"id":1,"name":"Essay","due_at":"2027-01-10T23:59:00Z","unlock_at":null},
                    {"id":2,"name":"Draft","published":false}]"""
            }
        }
        val work = source.tasks().single()
        assertEquals("assignment:1", work.ref)
        assertEquals("AS.100", work.list)
        assertEquals(at("2027-01-10T23:59:00Z"), work.due)
        assertNull(work.availableFrom)
        assertTrue(urls.none { "secret" in it })
        assertEquals("https://canvas.test/api/v1/courses?enrollment_state=active&per_page=100&page=1", urls.first())
    }

    @Test
    fun noActiveCourseIsNothing() {
        assertEquals(emptyList<SourcedTask>(), CanvasSource("https://canvas.test", "t") { _, _ -> "[]" }.tasks())
    }

    @Test
    fun theTokenNeverGoesInTheClear() {
        assertThrows(IllegalArgumentException::class.java) { CanvasSource("http://canvas.test", "t") }
    }

    @Test
    fun theTokenIsStoredSealedAndTurningOffRemovesIt() {
        val file = File(dir, "desktop.properties")
        val reverse = object : SecretCipher {
            override fun encrypt(plain: String) = plain.reversed()
            override fun decrypt(stored: String) = stored.reversed()
        }
        val settings = DesktopSettings(file, reverse)
        assertEquals("", settings.load().canvasToken)
        settings.save(DesktopConfig(canvasUrl = "https://canvas.test", canvasToken = "secret-token"))
        assertFalse("secret-token" in file.readText())
        assertEquals("secret-token", settings.load().canvasToken)
        settings.save(settings.load().copy(canvasToken = ""))
        assertFalse("canvas.token" in file.readText())
    }
}
