package com.lifeops.briefing.data

import androidx.room.Room
import com.lifeops.briefing.RawTaskItem
import com.lifeops.briefing.scheduling.WorkHours
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import com.lifeops.briefing.withLocalTasks

@RunWith(RobolectricTestRunner::class)
class FlowSavvyImportFieldsTest {
    private lateinit var db: LifeOpsDatabase
    private val zone = ZoneId.systemDefault()

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private fun millis(at: String) = LocalDateTime.parse(at).atZone(zone).toInstant().toEpochMilli()
    private suspend fun all() = db.ownedTaskDao().getAll()
    private val now = millis("2027-01-04T09:00:00")

    private suspend fun import(vararg open: String, done: List<String> = emptyList()) = importFromFlowSavvy(
        db, { completed -> JSONObject().put("items", JSONArray((if (completed) done else open.toList()).map { JSONObject(it) })) },
        now = now, listNames = mapOf("7" to "Home"), hoursById = mapOf("3" to "daily 09:00-17:00"),
    )

    private val bins = """{"id":"1","title":"Bins","dueDateTime":"2027-01-05T20:00:00","canBeStartedAt":"2027-01-05T08:00:00",
        "durationMinutes":30,"minLengthMinutes":30,"priority":"high","listId":"7","schedulingHoursId":"3",
        "recurrenceRule":"FREQ=WEEKLY;INTERVAL=1","isAutoIgnored":true,"cancelledOccurrenceDates":["2027-01-12"]}"""

    @Test fun aNewTaskBringsEveryField() = runBlocking {
        assertEquals(FlowSavvyImportResult(1, 0), import(bins))
        val task = all().single()
        assertEquals(1, task.priority)
        assertEquals("Home", task.tags.firstOrNull())
        assertEquals("daily 09:00-17:00", db.hourSets().label(task.hoursSpec))
        assertEquals(millis("2027-01-05T08:00:00"), task.earliestStartEpochMillis)
        assertTrue(task.wholeBlock && task.dropIfMissed)
        val rule = Recurrence.parse(task.recurrenceJson)!!
        assertEquals(Recurrence.Unit.WEEK, rule.unit)
        assertEquals(720L, rule.leadMinutes)
        assertEquals(setOf(java.time.LocalDate.of(2027, 1, 12)), rule.except)
        assertEquals(FlowSavvyImportResult(0, 0), import(bins))
    }

    /** As the importer before repeats left it: a snapshot with no "filled". */
    private suspend fun older(snapshot: String, listName: String? = null) {
        val source = JSONObject(snapshot)
        db.ownedTaskDao().insertIfAbsent(listOf(OwnedTaskEntity(
            id = "flowsavvy:1", title = "Mine", estimatedDurationMillis = 45 * 60_000L, earliestStartEpochMillis = 1,
            deadlineEpochMillis = null, tags = listOfNotNull(listName), sourceProvider = FLOWSAVVY_SOURCE, sourceId = "1",
            sourceJson = source.toString(),
        )))
    }

    @Test fun anOlderCopyIsFilledOnceWithoutOverwriting() = runBlocking {
        older(bins, listName = "Chosen here")
        assertEquals(FlowSavvyImportResult(0, 0, filled = 1), import(bins))
        val task = all().single()
        assertEquals("Mine", task.title)
        assertEquals("Chosen here", task.tags.firstOrNull())
        assertEquals(1, task.priority)
        assertEquals("daily 09:00-17:00", db.hourSets().label(task.hoursSpec))
        assertNotNull(Recurrence.parse(task.recurrenceJson))
        // The old import brought the due date, so its absence here is the user's doing.
        assertNull(task.deadlineEpochMillis)

        db.ownedTaskDao().update(task.copy(priority = 0, hoursSpec = null, recurrenceJson = null))
        assertEquals(FlowSavvyImportResult(0, 0), import(bins))
        assertNull(all().single().recurrenceJson)
        assertEquals(0, all().single().priority)
    }

    @Test fun aValueAddedRemotelyLaterIsFilled() = runBlocking {
        import("""{"id":"1","title":"A"}""")
        assertTrue(all().single().estimateGuessed)
        assertEquals(FlowSavvyImportResult(0, 0, filled = 1), import("""{"id":"1","title":"A","dueDateTime":"2027-02-01"}"""))
        assertEquals(millis("2027-02-01T23:59:00"), all().single().deadlineEpochMillis)
    }

    @Test fun anUnreadRuleIsReportedAndTriedAgain() = runBlocking {
        val odd = """{"id":"1","title":"A","recurrenceRule":"FREQ=HOURLY"}"""
        assertEquals(FlowSavvyImportResult(1, 0, unreadRepeats = 1), import(odd))
        assertNull(all().single().recurrenceJson)
        assertEquals(FlowSavvyImportResult(0, 0), import(odd))
        assertEquals(1, import(odd.replace("HOURLY", "DAILY")).filled)
    }

    @Test fun aRolledRepeatOrANewSeriesIdIsNotImportedTwice() = runBlocking {
        import(bins)
        val task = all().single()
        db.ownedTaskDao().deleteById(task.id)
        db.ownedTaskDao().insertIfAbsent(listOf(nextInstance(task, now)!!))
        assertEquals(0, import(bins).added)
        assertEquals(0, import(bins.replace("\"id\":\"1\"", "\"id\":\"9\"")).added)
        assertEquals(listOf("flowsavvy:1~1"), all().map { it.id })
    }

    /** Every user of the superseded ids counts a repeat made here in place of the remote series. */
    @Test fun aRepeatStandsForItsRemoteSeriesEverywhere() {
        val next = OwnedTaskEntity(
            id = "flowsavvy:1~1", title = "Bins", estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0,
        )
        assertEquals(setOf("1"), supersededRemoteIds(listOf(next)))
        val remote = listOf(RawTaskItem("1", "Bins", null, 30, 0))
        assertEquals(listOf("flowsavvy:1~1"), withOwnedTasks(remote, listOf(next)).map { it.id })
        val shown = withLocalTasks(
            com.lifeops.briefing.data.NextTasksState(listOf(NextTask("1", "Bins", null))), listOf(next),
            WorkHours(Duration.ofHours(2)), now,
        )
        assertEquals(listOf("flowsavvy:1~1"), shown.tasks.map { it.id })
    }

    @Test fun asapIsListedBeforeWorkShortOfTime() {
        fun task(id: String, priority: Int, deadline: Long?) = OwnedTaskEntity(
            id = id, title = id, estimatedDurationMillis = 20 * 3_600_000L, earliestStartEpochMillis = 0,
            deadlineEpochMillis = deadline, priority = priority,
        )
        val shown = withLocalTasks(
            com.lifeops.briefing.data.NextTasksState(emptyList()),
            listOf(task("short", 0, now + 3_600_000), task("asap", 2, null)), WorkHours(Duration.ofHours(2)), now,
        )
        assertEquals(listOf("asap", "short"), shown.tasks.map { it.id })
    }

    @Test fun whatATaskWaitsForComesOverOnceAndHoursBecomeASet() = runBlocking {
        val first = """{"id":"1","title":"Shop","schedulingHoursId":"3","blocksIds":["2"]}"""
        val second = """{"id":"2","title":"Cook","blockedByIds":["1","gone"]}"""
        import(first, second)
        val byId = all().associateBy { it.id }
        assertEquals("[\"flowsavvy:1\"]", byId.getValue("flowsavvy:2").dependenciesJson)
        assertEquals("daily 09:00-17:00", db.hourSets().sets.single().name)
        assertEquals("@" + db.hourSets().sets.single().id, byId.getValue("flowsavvy:1").hoursSpec)
        db.ownedTaskDao().update(byId.getValue("flowsavvy:2").copy(dependenciesJson = "[]"))
        assertEquals(FlowSavvyImportResult(0, 0), import(first, second))
        assertEquals("[]", all().single { it.id == "flowsavvy:2" }.dependenciesJson)
    }

    @Test fun everyPageIsRead() {
        val asked = mutableListOf<String?>()
        val answer = allItems { token ->
            asked += token
            JSONObject().put("items", JSONArray().put(JSONObject().put("id", "${asked.size}")))
                .put("nextPageToken", if (token == null) "more" else JSONObject.NULL)
        }
        assertEquals(listOf(null, "more"), asked)
        assertEquals(2, answer.getJSONArray("items").length())
    }
}
