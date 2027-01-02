package com.lifeops.briefing.data

import androidx.room.Room
import com.lifeops.briefing.FlowSavvyFetch
import com.lifeops.briefing.FlowSavvyFetchResult
import com.lifeops.briefing.RawTaskItem
import com.lifeops.briefing.completeOwnedTask
import com.lifeops.briefing.runComputeTick
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.Duration
import com.lifeops.briefing.scheduling.WorkHours
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import com.lifeops.briefing.TaskDetails
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LocalTaskFirstClassTest {
    private lateinit var db: LifeOpsDatabase
    private lateinit var repository: OwnedTaskRepository
    private val zone = ZoneId.systemDefault()

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
            .allowMainThreadQueries().build()
        repository = OwnedTaskRepository(db)
    }

    @After fun close() = db.close()

    private fun millis(at: LocalDateTime) = at.atZone(zone).toInstant().toEpochMilli()
    private suspend fun all() = db.ownedTaskDao().getAll()
    private suspend fun byId(id: String) = db.ownedTaskDao().getById(id)

    private fun items(vararg json: String) = JSONObject().put("items", JSONArray(json.map { JSONObject(it) }))

    @Test fun importIsIdempotentAndKeepsLocalEdits() = runBlocking {
        val remote = items(
            """{"id":"1","title":"Essay","dueDateTime":"2027-01-09T17:00:00","durationMinutes":120,"progressMinutes":30}""",
            """{"id":"2","title":"No length","dueDateTime":null,"durationMinutes":null}""",
            """{"id":"3","title":"  "}""",
        )
        var done = items()
        val list = { completed: Boolean -> if (completed) done else remote }
        assertEquals(FlowSavvyImportResult(2, 0), importFromFlowSavvy(db, list, now = 5))
        val essay = byId("flowsavvy:1")!!
        assertEquals(90 * 60_000L, essay.remainingDurationMillis)
        assertEquals(millis(LocalDateTime.of(2027, 1, 9, 17, 0)), essay.deadlineEpochMillis)
        assertEquals(30 * 60_000L, byId("flowsavvy:2")!!.estimatedDurationMillis)

        repository.edit("flowsavvy:1", "Mine", 200 * 60_000L, null, 2, null)
        assertEquals(FlowSavvyImportResult(0, 0), importFromFlowSavvy(db, list, now = 9))
        assertEquals("Mine", byId("flowsavvy:1")!!.title)
        assertEquals(2, all().size)

        // Finished in FlowSavvy: marked once, and an undo here then stands.
        done = items("""{"id":"2","title":"No length","completed":true}""")
        assertEquals(FlowSavvyImportResult(0, 1), importFromFlowSavvy(db, list))
        assertTrue(byId("flowsavvy:2")!!.completed)
        repository.setCompleted("flowsavvy:2", false)
        assertEquals(FlowSavvyImportResult(0, 0), importFromFlowSavvy(db, list))
        assertFalse(byId("flowsavvy:2")!!.completed)
    }

    @Test fun aFailedReadImportsNothing() = runBlocking {
        try {
            importFromFlowSavvy(db, { completed -> if (completed) throw IOException("offline") else items("""{"id":"1","title":"A"}""") })
            fail()
        } catch (_: IOException) { }
        assertTrue(all().isEmpty())
    }

    @Test fun tickCountsPhoneTasksOnceAndFlagsShortDeadlines() = runBlocking {
        val now = LocalDateTime.of(2027, 1, 4, 9, 0)
        // 5 h due tomorrow evening fits at 3 h a day; 8 h does not.
        val big = repository.create("Big", 8 * 3_600_000L, millis(now), millis(now.plusDays(1).withHour(21)))
        db.ownedTaskDao().insert(OwnedTaskEntity("flowsavvy:7", "Copy", 3_600_000, earliestStartEpochMillis = 0,
            deadlineEpochMillis = millis(now.plusDays(3)), sourceProvider = "flowsavvy", sourceId = "7"))
        val fetch = FlowSavvyFetch {
            FlowSavvyFetchResult(emptyList(), listOf(RawTaskItem("7", "Original", now.plusDays(3).toString(), 600, 0)))
        }
        val result = runComputeTick(db, fetch, null, now)
        assertTrue(result.hasLocalTasks)
        assertEquals(9.0, result.courseworkHoursNext7d, 0.001)
        assertTrue(result.attention.reasons.any { "Big" in it.title })
        assertFalse(result.attention.reasons.any { "Original" in it.title })

        repository.setCompleted(big.id, true, millis(now))
        repository.setCompleted("flowsavvy:7", true)
        val after = runComputeTick(db, fetch, null, now)
        assertEquals(0.0, after.courseworkHoursNext7d, 0.001)
    }

    @Test fun tickCountsTheStartAndDaysOffAndSaysHowLate() = runBlocking {
        val now = LocalDateTime.of(2027, 1, 4, 9, 0)
        // Plenty of days until the 14th, but it cannot start before the 13th.
        repository.create("Lab", 8 * 3_600_000L, millis(now.plusDays(9).withHour(0)), millis(now.plusDays(10).withHour(0)))
        val fetch = FlowSavvyFetch {
            FlowSavvyFetchResult(emptyList(), listOf(RawTaskItem("8", "Paper", now.plusDays(2).toString(), 60, 0,
                earliestDateTime = now.plusDays(4).toString())))
        }
        val titles = runComputeTick(db, fetch, null, now).attention.reasons.map { it.title }
        assertTrue(titles.toString(), titles.any { "Lab, late by" in it })
        assertTrue(titles.toString(), titles.any { "Paper, late by" in it })
        val off = runComputeTick(db, FlowSavvyFetch { FlowSavvyFetchResult(emptyList(), emptyList()) }, null, now,
            hours = WorkHours(Duration.ZERO))
        assertTrue(off.attention.reasons.any { "Lab, short by 8 h" in it.title })
    }

    @Test fun finishingARepeatingTaskMakesOneNextInstanceAndUndoRemovesIt() = runBlocking {
        val due = LocalDateTime.now().plusDays(1).withNano(0)
        val task = repository.create("Water", 600_000, 0, millis(due), 1, Recurrence(1, Recurrence.Unit.WEEK))
        repository.setCompleted(task.id, true)
        repository.setCompleted(task.id, true)
        val next = all().single { !it.completed }
        assertEquals(millis(due.plusWeeks(1)), next.deadlineEpochMillis)
        assertEquals(millis(due.toLocalDate().plusDays(1).atStartOfDay()), next.earliestStartEpochMillis)

        repository.setCompleted(task.id, false)
        assertEquals(listOf(task.id), all().map { it.id })

        repository.setCompleted(task.id, true)
        assertEquals(2, all().size)
        repository.edit(next.id, "Water plants", 600_000, next.deadlineEpochMillis, 1, Recurrence(1, Recurrence.Unit.WEEK))
        repository.setCompleted(task.id, false)
        assertEquals("an edited instance is kept", 2, all().size)

        repository.setCompleted(next.id, true, next.earliestStartEpochMillis)
        assertTrue(all().any { it.id == task.id + "~2" })
    }

    @Test fun missedPeriodsAreSkippedAndMonthEndDoesNotDrift() {
        val task = OwnedTaskEntity("a", "Rent", 60_000, earliestStartEpochMillis = 0,
            deadlineEpochMillis = millis(LocalDateTime.of(2027, 1, 31, 9, 0)),
            recurrenceJson = Recurrence(1, Recurrence.Unit.MONTH, 31).toJson())
        val feb = nextInstance(task, millis(LocalDateTime.of(2027, 1, 31, 10, 0)))!!
        assertEquals(millis(LocalDateTime.of(2027, 2, 28, 9, 0)), feb.deadlineEpochMillis)
        assertEquals(millis(LocalDateTime.of(2027, 3, 31, 9, 0)),
            nextInstance(feb, millis(LocalDateTime.of(2027, 2, 28, 10, 0)))!!.deadlineEpochMillis)
        assertEquals(millis(LocalDateTime.of(2027, 6, 30, 9, 0)),
            nextInstance(task, millis(LocalDateTime.of(2027, 6, 2, 0, 0)))!!.deadlineEpochMillis)
        for (bad in listOf(null, "", "{}", "[1]", "{\"every\":0,\"unit\":\"day\"}", "{\"every\":1,\"unit\":\"hour\"}")) {
            assertNull(Recurrence.parse(bad))
        }
    }

    @Test fun editKeepsProgressAndRules() = runBlocking {
        val task = repository.create("A\u0000 ", 3_600_000, 0)
        assertEquals("A", task.title)
        repository.recordProgress(task.id, 1_800_000)
        for (bad in listOf<suspend () -> Unit>(
            { repository.edit(task.id, " \u0000", 3_600_000, null, 0, null) },
        )) {
            try { bad(); fail() } catch (_: IllegalArgumentException) { }
        }
        db.ownedTaskDao().update(byId(task.id)!!.copy(recurrenceJson = "{\"weekly\":true}"))
        val edited = repository.edit(task.id, "B", 7_200_000, 9, 2, null)
        assertEquals(1_800_000L, edited.spentDurationMillis)
        assertEquals("{\"weekly\":true}", edited.recurrenceJson)
    }

    @Test fun widgetCompletionHandlesOnlyPhoneTasks() = runBlocking {
        val task = repository.create("A", 60_000, 0)
        assertFalse(completeOwnedTask(RuntimeEnvironment.getApplication(), db, "123"))
        assertTrue(completeOwnedTask(RuntimeEnvironment.getApplication(), db, task.id))
        assertTrue(completeOwnedTask(RuntimeEnvironment.getApplication(), db, task.id))
        assertTrue(byId(task.id)!!.completed)
    }

    /** Finishing also stops the timer and clears reminders, so nothing else calls the repository. */
    @Test fun onlyTaskCompletionFinishesTasks() {
        val sources = File("src/main/kotlin")
        assertTrue(sources.isDirectory)
        val callers = sources.walk()
            .filter { it.extension == "kt" && it.name != "OwnedTaskRepository.kt" }
            .filter { "setCompleted(" in it.readText() }.map { it.name }.toList()
        // A routine's tick and its undo go through the same repository gate.
        assertEquals(listOf("RoutineStore.kt", "TaskCompletion.kt"), callers.sorted())
    }

    /** Completion has to go through the repository, or a repeating task stops repeating. */
    @Test fun onlyTheRepositoryAndImportSetCompleted() {
        val sources = File("src/main/kotlin")
        assertTrue(sources.isDirectory)
        val offenders = sources.walk()
            .filter { it.extension == "kt" && it.name !in setOf("OwnedTaskRepository.kt", "FlowSavvyImport.kt", "Recurrence.kt") }
            .filter { file -> file.readText().let { "ownedTaskDao().update" in it && Regex("""\bcompleted\s*=\s*(true|if|args)""").containsMatchIn(it) } }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun importKeepsDetailsAndEditsCanClearThem() = runBlocking {
        val remote = items(
            """{"id":"9","title":"Visit","notes":"<p>Bring ID</p>","location":"Town hall","customColor":"#ff0000",""" +
                """"bufferBeforeMinutes":15,"bufferAfterMinutes":30}""",
        )
        importFromFlowSavvy(db, { completed -> if (completed) items() else remote }, now = 5)
        val task = byId("flowsavvy:9")!!
        assertEquals("Bring ID", task.notes)
        assertEquals("Town hall", task.location)
        assertEquals("#FF0000", task.colour)
        assertEquals(15, task.bufferBeforeMinutes)
        assertEquals(30, task.bufferAfterMinutes)
        // An edit that does not mention them leaves them.
        repository.edit(task.id, "Visit", 60_000, null, 0, null, options = TaskOptions())
        assertEquals("Bring ID", byId(task.id)!!.notes)
        repository.edit(task.id, "Visit", 60_000, null, 0, null, options = TaskOptions(details = TaskDetails()))
        assertNull(byId(task.id)!!.notes)
        assertEquals(0, byId(task.id)!!.bufferBeforeMinutes)
    }
}
