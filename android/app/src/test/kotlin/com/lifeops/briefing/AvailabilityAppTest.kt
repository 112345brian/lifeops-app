package com.lifeops.briefing

import com.lifeops.briefing.routines.saveRoutine
import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import com.lifeops.briefing.availability.NotAvailableException
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.TaskOptions
import com.lifeops.briefing.data.flowSavvyHours
import com.lifeops.briefing.data.hourSets
import com.lifeops.briefing.data.flowSavvyListHours
import com.lifeops.briefing.data.flowSavvyListNames
import com.lifeops.briefing.data.importFromFlowSavvy
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.scheduling.WorkHours
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import com.lifeops.briefing.routines.RoutineLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AvailabilityAppTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: LifeOpsDatabase
    private lateinit var repository: OwnedTaskRepository
    private val zone = ZoneId.systemDefault()
    private val manager get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** A Monday. */
    private val monday = LocalDateTime.of(2027, 1, 4, 12, 0)
    private fun millis(at: LocalDateTime) = at.atZone(zone).toInstant().toEpochMilli()

    private val car = RoutineEntity(
        "car", "Move the car", 1, 7, RoutineEntity.ANCHOR_WINDOW, RoutineEntity.ON_DUE_NOTIFY,
        """{"window":"mon 18:00-07:00"}""",
    )

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        repository = OwnedTaskRepository(db)
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun close() = db.close()

    private fun posted() = shadowOf(manager).allNotifications.map { it.extras.getString("android.text").orEmpty() }

    @Test fun aTaskNotYetAvailableIsHiddenAndCannotBeFinished() = runBlocking {
        val later = System.currentTimeMillis() + 86_400_000
        val task = repository.create("Later", 600_000, later)
        assertThrows(NotAvailableException::class.java) { runBlocking { repository.setCompleted(task.id, true) } }
        assertThrows(NotAvailableException::class.java) { runBlocking { TaskCompletion.set(context, db, task.id, true) } }
        // The widget's tick is swallowed, and changes nothing.
        assertTrue(completeOwnedTask(context, db, task.id))
        assertFalse(db.ownedTaskDao().getById(task.id)!!.completed)
        val shown = withLocalTasks(NextTasksState(emptyList()), db.ownedTaskDao().getAll(), WorkHours(Duration.ofHours(3)))
        assertTrue(shown.tasks.isEmpty())
        assertTrue(repository.setCompleted(task.id, true, later).completed)
    }

    @Test fun aTaskNotYetAvailableStillWarnsThatTimeIsShort() = runBlocking {
        val now = monday.atZone(zone).toInstant()
        repository.create("Lab", 8 * 3_600_000L, millis(monday.plusDays(1)), millis(monday.plusDays(2)))
        DeadlineReminders.check(context, db.ownedTaskDao().getAll(), now, WorkHours(Duration.ofHours(3)), zone)
        assertEquals(1, posted().size)
    }

    @Test fun optionsAreSavedAndAMissedRepeatMovesOn() = runBlocking {
        val due = millis(monday)
        val task = repository.create(
            "Bins", 600_000, due - 3_600_000, due, 0, Recurrence(1, Recurrence.Unit.WEEK),
            options = TaskOptions(tags = listOf(" Home "), hours = "daily 18:00-22:00", dropIfMissed = true),
        )
        assertEquals("Home", task.tags.firstOrNull())
        assertEquals("daily 18:00-22:00", task.hoursSpec)
        assertEquals(1, repository.rollMissed(due + 1))
        val next = db.ownedTaskDao().getAll().single()
        assertEquals(millis(monday.plusWeeks(1)), next.deadlineEpochMillis)
        assertEquals("Home", next.tags.firstOrNull())
        assertEquals(0, repository.rollMissed(due + 1))
    }

    @Test fun aWindowedRoutineIsTickedOnlyInsideItsWindow() = runBlocking {
        db.saveRoutine(car, monday.toLocalDate())
        assertThrows(NotAvailableException::class.java) {
            runBlocking { RoutineLog.record(db, "car", skipped = false, atEpochMillis = millis(monday)) }
        }
        assertThrows(NotAvailableException::class.java) {
            runBlocking { RoutineLog.record(db, "car", skipped = true, atEpochMillis = millis(monday)) }
        }
        val closed = RoutineLog.load(db, monday).single { it.routine.id == "car" }
        assertFalse(closed.isOpen(monday))
        assertFalse(closed.status.due)
        val evening = monday.withHour(19)
        val open = RoutineLog.load(db, evening).single { it.routine.id == "car" }
        assertTrue(open.status.due)
        assertEquals("Due Tue 7:00 AM", open.label)
        RoutineLog.record(db, "car", skipped = false, atEpochMillis = millis(evening))
        assertFalse(RoutineLog.load(db, evening.plusHours(1)).single { it.routine.id == "car" }.status.due)
        // Next week it is due again.
        assertTrue(RoutineLog.load(db, evening.plusWeeks(1)).single { it.routine.id == "car" }.status.due)
    }

    @Test fun aWindowedRoutineRemindsOnceAndTheReminderGoesWhenItCloses() = runBlocking {
        // Only the car: the built-ins are saved as silent ones.
        RoutineDefaults.ALL.forEach { db.saveRoutine(it.copy(onDue = "nothing"), monday.toLocalDate()) }
        db.saveRoutine(car, monday.toLocalDate())
        runRoutineOnDue(context, db, monday, false)
        assertTrue(posted().isEmpty())
        val evening = monday.withHour(18).withMinute(30)
        runRoutineOnDue(context, db, evening, false)
        assertEquals(listOf("Due Tue 7:00 AM"), posted())
        manager.cancelAll()
        runRoutineOnDue(context, db, evening.plusHours(6), false)
        assertTrue(posted().isEmpty())
        runRoutineOnDue(context, db, evening.plusWeeks(1), false)
        assertEquals(1, posted().size)
        runRoutineOnDue(context, db, monday.plusDays(8), false)
        assertTrue(posted().isEmpty())
    }

    @Test fun closedRoutinesAreSilencedWithoutAScript() = runBlocking {
        db.saveRoutine(car, monday.toLocalDate())
        assertTrue("car" in RoutineRules.current(context, db, monday).silenced)
        assertFalse("car" in RoutineRules.current(context, db, monday.withHour(19)).silenced)
    }

    @Test fun flowSavvyPriorityBlockListAndHoursComeOver() = runBlocking {
        val lists = JSONObject("""{"lists":[{"id":"7","title":"School","schedulingHoursId":"3"}]}""")
        val names = flowSavvyListNames(lists)
        val hours = flowSavvyHours(
            JSONObject(
                """{"schedulingHours":[{"id":"3","recurringHours":{"monday":[{"startTime":"18:00","endTime":"00:00"}],"sunday":[]}}]}""",
            ),
        )
        val item = JSONObject(
            """{"id":"1","title":"Essay","durationMinutes":60,"minLengthMinutes":60,"priority":"asap","listId":7}""",
        )
        importFromFlowSavvy(db, { done -> JSONObject().put("items", JSONArray(if (done) listOf() else listOf(item))) },
            listNames = names, hoursById = hours, listHours = flowSavvyListHours(lists))
        val task = db.ownedTaskDao().getAll().single()
        assertEquals(2, task.priority)
        assertEquals("School", task.tags.firstOrNull())
        assertTrue(task.wholeBlock)
        assertEquals("mon 18:00-00:00", db.hourSets().label(task.hoursSpec))
        assertTrue(flowSavvyListNames(JSONObject("""{"unexpected":true}""")).isEmpty())
    }
}
