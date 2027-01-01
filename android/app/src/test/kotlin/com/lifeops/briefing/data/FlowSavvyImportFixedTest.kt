package com.lifeops.briefing.data

import androidx.room.Room
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.calendar.pins
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.dateChange
import java.time.LocalDate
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

@RunWith(RobolectricTestRunner::class)
class FlowSavvyImportFixedTest {
    private lateinit var db: LifeOpsDatabase
    private val zone = ZoneId.systemDefault()

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private fun millis(at: String) = LocalDateTime.parse(at).atZone(zone).toInstant().toEpochMilli()
    private fun span(from: String, to: String) =
        TimeSpan(java.time.Instant.ofEpochMilli(millis(from)), java.time.Instant.ofEpochMilli(millis(to)))

    private suspend fun task() = db.ownedTaskDao().getAll().single()

    private suspend fun import(
        vararg open: String,
        hours: Map<String, String> = emptyMap(),
        listHours: Map<String, String> = emptyMap(),
    ) = importFromFlowSavvy(
        db, { completed -> JSONObject().put("items", JSONArray((if (completed) emptyList() else open.toList()).map { JSONObject(it) })) },
        now = millis("2027-01-04T09:00:00"), listNames = mapOf("7" to "Home"), hoursById = hours, listHours = listHours,
    )

    private val dentist = """{"id":"1","title":"Dentist","isAutoScheduled":false,
        "startDateTime":"2027-01-05T14:00:00","endDateTime":"2027-01-05T15:30:00"}"""
    private val dentistSpan = span("2027-01-05T14:00:00", "2027-01-05T15:30:00")

    @Test fun aFixedTimeTaskComesOverPinnedAndUnsplit() = runBlocking {
        import(dentist)
        val task = task()
        assertEquals(listOf(dentistSpan), pins(task.pinnedBlocksJson))
        assertEquals(90 * 60_000L, task.estimatedDurationMillis)
        assertTrue(task.wholeBlock)
    }

    @Test fun anAutoScheduledTaskWithATimeIsNotPinned() = runBlocking {
        import(dentist.replace("false", "true"))
        assertEquals("[]", task().pinnedBlocksJson)
    }

    /** As the importer before this left a fixed-time task: movable. */
    private suspend fun movable(change: (OwnedTaskEntity) -> OwnedTaskEntity = { it }) {
        db.ownedTaskDao().insertIfAbsent(listOf(change(OwnedTaskEntity(
            id = "flowsavvy:1", title = "Dentist", estimatedDurationMillis = 90 * 60_000L,
            earliestStartEpochMillis = dentistSpan.start.toEpochMilli(),
            deadlineEpochMillis = dentistSpan.end.toEpochMilli(),
            sourceProvider = FLOWSAVVY_SOURCE, sourceId = "1",
            sourceJson = JSONObject(dentist).put("filled", JSONArray(listOf("due", "from"))).toString(),
        ))))
    }

    @Test fun aReimportPinsOneImportedAsMovableOnlyOnce() = runBlocking {
        movable()
        assertEquals(1, import(dentist).filled)
        assertEquals(listOf(dentistSpan), pins(task().pinnedBlocksJson))
        assertTrue(task().wholeBlock)
        db.ownedTaskDao().update(task().copy(pinnedBlocksJson = "[]"))
        assertEquals(0, import(dentist).filled)
        assertEquals("[]", task().pinnedBlocksJson)
    }

    @Test fun aRepairLeavesLaterEditsAlone() = runBlocking {
        val mine = encodePins(listOf(span("2027-01-06T10:00:00", "2027-01-06T11:00:00")))
        val edits = listOf<(OwnedTaskEntity) -> OwnedTaskEntity>(
            { it.copy(pinnedBlocksJson = mine) },
            { it.copy(deadlineEpochMillis = millis("2027-01-09T12:00:00")) },
            { it.copy(deadlineEpochMillis = null) },
            { it.copy(estimatedDurationMillis = 20 * 60_000L) },
            { it.copy(earliestStartEpochMillis = millis("2027-01-08T09:00:00")) },
        )
        for (edit in edits) {
            db.ownedTaskDao().deleteById("flowsavvy:1")
            movable(edit)
            val before = task()
            import(dentist)
            assertEquals(before.pinnedBlocksJson, task().pinnedBlocksJson)
            assertEquals(before.deadlineEpochMillis, task().deadlineEpochMillis)
            assertEquals(before.estimatedDurationMillis, task().estimatedDurationMillis)
        }
    }

    private val answer = JSONObject(
        """{"schedulingHours":[{"id":"3","title":"Work",
            "recurringHours":{"monday":[{"startTime":"09:00","endTime":"17:00"}]},
            "dateOverrides":{"2027-01-11":[],"2027-01-12":[{"startTime":"10:00","endTime":"12:00"}],
              "nonsense":[],"2027-01-13":[{"startTime":"x","endTime":"y"}]}}]}""",
    )

    private val filing = """{"id":"2","title":"Filing","listId":"7","schedulingHoursId":"3"}"""

    @Test fun dateOverridesComeOverAndLaterEditsStay() = runBlocking {
        import(filing, hours = flowSavvyHours(answer))
        var set = db.hourSets().sets.single()
        assertEquals(setOf(LocalDate.of(2027, 1, 11), LocalDate.of(2027, 1, 12)), set.dates.keys)
        assertTrue(set.dates.getValue(LocalDate.of(2027, 1, 11)).isEmpty())
        assertEquals("10:00", set.dates.getValue(LocalDate.of(2027, 1, 12)).single().start.toString())
        db.setHourSettings(dateChange(set.id, LocalDate.of(2027, 1, 12), null) +
            dateChange(set.id, LocalDate.of(2027, 1, 11), "13:00-14:00"))
        import(filing, hours = flowSavvyHours(answer))
        set = db.hourSets().sets.single()
        assertEquals(setOf(LocalDate.of(2027, 1, 11)), set.dates.keys)
        assertEquals(1, set.dates.getValue(LocalDate.of(2027, 1, 11)).size)
    }

    @Test fun aListKeepsItsDefaultHoursUnlessChosenHere() = runBlocking {
        import(filing, hours = flowSavvyHours(answer), listHours = mapOf("7" to "3"))
        val sets = db.hourSets()
        assertEquals(sets.sets.single().id, sets.lists["Home"])
        db.setHourSettings(mapOf("list:Home" to "any"))
        import(filing, hours = flowSavvyHours(answer), listHours = mapOf("7" to "3"))
        assertEquals("any", db.hourSets().lists["Home"])
    }
}
