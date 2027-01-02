package com.lifeops.briefing

import com.lifeops.briefing.routines.saveRoutine
import java.time.DayOfWeek
import com.lifeops.briefing.scheduling.maxChanges
import com.lifeops.briefing.scheduling.daysOffChanges
import org.junit.Assert.assertThrows
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.availability.NotAvailableException
import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.TaskOptions
import com.lifeops.briefing.data.hourSets
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.data.setHourSettings
import com.lifeops.briefing.data.shortOfTime
import com.lifeops.briefing.data.withOwnedTasks
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.defaultChange
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.scheduling.tagHoursChange
import com.lifeops.briefing.scheduling.nameChange
import com.lifeops.briefing.scheduling.weekChange
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import com.lifeops.briefing.routines.RoutineLog

@RunWith(RobolectricTestRunner::class)
class HourSettingsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()

    @After
    fun tearDown() = db.close()

    @Test
    fun `a change is stamped after what it replaces and repeating it writes nothing`() = runBlocking {
        db.setHourSettings(nameChange("w", "Work"), now = 100)
        db.setHourSettings(nameChange("w", "Job"), now = 50)
        db.setHourSettings(nameChange("w", "Job"), now = 500)
        assertEquals(101L, db.hourSettingDao().getAll().single().changedAt)
        assertEquals("Job", db.hourSets().sets.single().name)
    }

    @Test
    fun `a list's hours reach the verdicts and a set name can be typed on a task`() = runBlocking {
        db.setHourSettings(nameChange("w", "Work") + weekChange("w", "mon 09:00-10:00") + tagHoursChange("Job", "w"))
        val repository = OwnedTaskRepository(db)
        val now = Instant.parse("2027-01-04T08:00:00Z")
        val due = Instant.parse("2027-01-05T00:00:00Z").toEpochMilli()
        val listed = repository.create("Report", 7_200_000, 0, due, options = TaskOptions(tags = listOf("Job")))
        val typed = repository.create("Mail", 60_000, 0, due, options = TaskOptions(hours = "work"))
        assertEquals("@w", typed.hoursSpec)
        val hours = WorkHours(Duration.ofHours(8)).including(db.hourSets())
        val tasks = db.ownedTaskDao().getAll()
        assertTrue(ownedFits(tasks, hours, now, ZoneOffset.UTC).getValue(listed.id).short)
        // The widget and the compute tick read the same tasks another way.
        val assignments = assignmentsFromTasks(withOwnedTasks(emptyList(), tasks, ZoneOffset.UTC),
            LocalDateTime.parse("2027-01-04T08:00"))
        assertTrue(shortOfTime(assignments, LocalDateTime.parse("2027-01-04T08:00"), hours, ZoneOffset.UTC)
            .any { it.title == "Report" })
    }

    @Test
    fun `several sets are stored on a task and limit a routine`() = runBlocking {
        db.setHourSettings(nameChange("w", "Work") + weekChange("w", "mon 09:00-10:00") +
            nameChange("s", "School") + weekChange("s", "mon 10:00-11:00"))
        val repository = OwnedTaskRepository(db)
        val due = Instant.parse("2027-01-05T00:00:00Z").toEpochMilli()
        val task = repository.create("Report", 7_200_000, 0, due, options = TaskOptions(hours = "@s,@w"))
        assertEquals("@s,@w", task.hoursSpec)
        db.saveRoutine(RoutineDefaults.ALL.first().copy(constraintsJson = """{"window":"@s,@w"}"""), LocalDate.parse("2027-01-04"))
        val id = RoutineDefaults.ALL.first().id
        fun millis(text: String) = LocalDateTime.parse(text).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        RoutineLog.record(db, id, skipped = false, atEpochMillis = millis("2027-01-04T10:30"))
        assertThrows(NotAvailableException::class.java) {
            runBlocking { RoutineLog.record(db, id, skipped = false, atEpochMillis = millis("2027-01-04T12:00")) }
        }
        Unit
    }

    @Test
    fun `the daily maximum kept on the phone moves into the shared hours once`() {
        val prefs = context.getSharedPreferences("planning", android.content.Context.MODE_PRIVATE)
        prefs.edit().putInt("hoursPerDay", 6).putString("workHours", "1=60;").commit()
        assertEquals(Duration.ofHours(6), planningHours(context).perDay)
        assertEquals(Duration.ofHours(1), planningHours(context).weekly[DayOfWeek.MONDAY])
        // A change made since, here or on the computer, wins over what the phone once kept.
        runBlocking { saveHourSettings(context, maxChanges(WorkHours(Duration.ofHours(4)))) }
        assertEquals(Duration.ofHours(4), planningHours(context).perDay)
        assertEquals(emptyMap<DayOfWeek, Duration>(), planningHours(context).weekly)
        prefs.edit().remove("hoursPerDay").remove("workHours").commit()
    }

    @Test
    fun `days off kept on the phone move into the shared hours once`() {
        val day = LocalDate.parse("2027-01-06")
        val prefs = context.getSharedPreferences("planning", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString("workHours", ";$day").commit()
        assertEquals(setOf(day), planningHours(context).daysOff)
        assertEquals(";", prefs.getString("workHours", null))
        assertEquals(setOf(day), planningHours(context).daysOff)
        runBlocking { saveHourSettings(context, daysOffChanges(setOf(day), emptySet())) }
        assertEquals(emptySet<LocalDate>(), planningHours(context).daysOff)
        runBlocking { saveHourSettings(context, defaultChange(null)) }
    }
}
