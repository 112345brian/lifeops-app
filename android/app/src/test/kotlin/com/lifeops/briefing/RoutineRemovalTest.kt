package com.lifeops.briefing

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.provider.CalendarContract
import androidx.room.Room
import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.TaskCacheEntity
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.rules.RuleEngine
import com.lifeops.briefing.rules.RuleStore
import com.lifeops.briefing.rules.postRuleNotification
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoutineRemovalTest {
    private val context = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.systemDefault()
    private val now = at("2027-01-04T12:00:00")
    private lateinit var db: LifeOpsDatabase
    private lateinit var calendar: FakeCalendars

    private fun at(local: String) = LocalDateTime.parse(local).atZone(zone).toInstant()
    private val shown
        get() = context.getSystemService(NotificationManager::class.java).activeNotifications.map { it.tag }.toSet()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        calendar = Robolectric.setupContentProvider(FakeCalendars::class.java, CalendarContract.AUTHORITY)
        shadowOf(context).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
        )
        for (name in listOf("reminder_outputs", "lifeops_reminders", "lifeops_calendar", "rules", "task_timers",
            "pomodoro", "lifeops_routine_tasks", "lifeops_routine_removals")) {
            context.getSharedPreferences(name, 0).edit().clear().commit()
        }
    }

    @After fun close() = db.close()

    private fun routine(id: String, endsOn: String? = null, endAfter: Int? = null, countFrom: Long? = null) =
        RoutineEntity(
            id, id.replaceFirstChar(Char::uppercase), 1, 7, RoutineEntity.ANCHOR_SINCE_LAST, RoutineEntity.ON_DUE_NOTIFY,
            """{"tags":["chore"]}""", endsOn, endAfter, countFrom,
        )

    private fun add(vararg routines: RoutineEntity) = runBlocking { routines.forEach { db.routineDao().insert(it) } }

    private fun task(
        id: String, provider: String? = null, source: String? = null, json: String? = null, completed: Boolean = false,
    ) = OwnedTaskEntity(
        id = id, title = id, estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0,
        completed = completed, sourceProvider = provider, sourceId = source, sourceJson = json,
    )

    private fun put(vararg tasks: OwnedTaskEntity) = runBlocking { tasks.forEach { db.ownedTaskDao().insert(it) } }
    private fun taskIds() = runBlocking { db.ownedTaskDao().getAll().map { it.id }.toSet() }
    private fun routineIds() = runBlocking { db.routineDao().getAll().map { it.id }.toSet() }

    private fun done(id: String, local: String) = runBlocking {
        db.historyEventDao().insert(
            HistoryEventEntity(
                domain = id, timestampEpochMillis = at(local).toEpochMilli(),
                eventType = HistoryEventEntity.EVENT_COMPLETED,
            ),
        )
    }

    private fun remove(id: String) = runBlocking { RoutineRemoval.remove(context, db, id, now, zone) }
    private fun sweep(at: String = "2027-01-04T12:00:00") =
        runBlocking { RoutineRemoval.removeEnded(context, db, at(at), zone) }

    private class FakeRemote(private val tasks: MutableMap<String, String>, var down: Boolean = false) : RoutineTaskRemover {
        val deleted = mutableListOf<String>()
        override fun openTaskIds(marker: String): List<String> {
            if (down) throw IOException("down")
            return tasks.filterValues { marker in it }.keys.toList()
        }

        override fun delete(id: String) {
            deleted += id
            tasks.remove(id)
        }
    }

    /** 2027-01-04 is a Monday, so this window is open at 18:30. */
    private fun windowed(onDue: String = RoutineEntity.ON_DUE_NOTIFY, endsOn: String? = null,
                         endAfter: Int? = null) =
        routine("car", endsOn = endsOn, endAfter = endAfter)
            .copy(onDue = onDue, constraintsJson = """{"window":"mon 18:00-07:00"}""")

    private fun onDue(at: String) =
        runBlocking { runRoutineOnDue(context, db, LocalDateTime.parse(at), gymPlanned = false) }

    @Test fun anEndedRoutineAsksNothingWhenItsWindowOpens() {
        add(windowed(endsOn = "2027-01-03"))
        onDue("2027-01-04T18:30:00")
        assertTrue("routine:car" !in shown)
    }

    @Test fun aWindowedRoutineThatReachedItsCountAsksNothingBeforeItIsRemoved() {
        add(windowed(RoutineEntity.ON_DUE_SCHEDULE_TASK, endAfter = 1))
        done("car", "2026-12-28T19:00:00")
        onDue("2027-01-04T18:30:00")
        assertTrue(taskIds().isEmpty())
        assertTrue("routine:car" !in shown)
    }

    @Test fun removingAWindowedRoutineTakesItsReminderAndTask() {
        add(windowed())
        onDue("2027-01-04T18:30:00")
        assertTrue("routine:car" in shown)
        runBlocking { db.routineDao().upsert(windowed(RoutineEntity.ON_DUE_SCHEDULE_TASK)) }
        onDue("2027-01-04T18:31:00")
        assertEquals(1, taskIds().size)

        remove("car")
        onDue("2027-01-04T18:32:00")

        assertTrue(taskIds().isEmpty())
        assertTrue(routineIds().isEmpty())
        assertTrue("routine:car" !in shown)
    }

    @Test fun removingTakesOnlyTheUnfinishedTasksMadeForThatRoutine() {
        add(routine("plants"), routine("plants2"))
        put(
            task("mine", "routine", "plants"),
            task("scripted", json = """{"routine":"plants"}"""),
            task("imported", "flowsavvy", "1", """{"notes":"[routine:plants]"}"""),
            task("finished", "routine", "plants", completed = true),
            task("other", "routine", "plants2"),
            task("lookalike", "flowsavvy", "2", """{"notes":"[routine:plants2]"}"""),
            task("typed"),
        )
        done("plants", "2027-01-01T09:00:00")
        TaskTimers.start(context, "mine")

        remove("plants")

        assertEquals(setOf("finished", "other", "lookalike", "typed"), taskIds())
        assertEquals(setOf("plants2"), routineIds())
        assertTrue(TaskTimers.all(context).isEmpty())
        assertEquals(1, runBlocking { db.historyEventDao().getForDomain("plants").size })
    }

    @Test fun theDeletionReachesTheComputer() {
        add(routine("plants"))
        put(task("mine", "routine", "plants"), task("typed"))
        val before = runBlocking { db.ownedTaskDao().getAll().map { it.toSync() } }
        val phone = TaskSyncState("phone").merge(changes(emptyList(), emptyList(), before, "phone", 1_000))

        remove("plants")

        val after = runBlocking { db.ownedTaskDao().getAll().map { it.toSync() } }
        val ops = changes(phone.log, before, after, "phone", 2_000)
        assertEquals(listOf("typed"), materialize(phone.log + ops).map { it.id })
    }

    @Test fun builtInsStay() {
        runBlocking { com.lifeops.briefing.ui.RoutineLog.load(db) }
        runBlocking { db.routineDao().upsert(routine("gym", endsOn = "2020-01-01")) }
        assertThrows(IllegalArgumentException::class.java) { remove("gym") }
        sweep()
        assertTrue("gym" in routineIds())
    }

    @Test fun notificationsAndScriptValuesGoWithIt() {
        add(routine("plants"), routine("car"))
        Reminders.postOnce(context, "routine:plants", "x", "Plants", "Plants is due.")
        Reminders.postOnce(context, "routine:car", "x", "Car", "Car is due.")
        postRuleNotification(context, "lua:notify:water", "LifeOps", "Water")
        val store = RuleStore(context)
        store.notified = mapOf("lua:notify:water" to "plants")
        store.state = JSONObject("""{"keep":1,"lua":{"values":{"plants":{"n":1},"car":{"n":2}},"seen":{"plants":"a","car":"b"}}}""")
        store.labels = mapOf("plants" to "Wet", "car" to "Dirty")

        remove("plants")

        assertEquals(setOf("routine:car"), shown)
        assertEquals("""{"car":{"n":2}}""", store.state.getJSONObject("lua").getJSONObject("values").toString())
        assertEquals("""{"car":"b"}""", store.state.getJSONObject("lua").getJSONObject("seen").toString())
        assertEquals(1, store.state.getInt("keep"))
        assertEquals(mapOf("car" to "Dirty"), store.labels)
        assertEquals(listOf("plants"), store.removed.map { it.id })
        assertTrue(store.notified.isEmpty())
        // Its reminder can be posted again for a new routine of the same name.
        assertNull(context.getSharedPreferences("lifeops_reminders", 0).getString("routine:plants", null))
    }

    @Test fun upcomingCalendarEntriesGoAndPastOnesFollowTheSetting() {
        add(routine("plants"), routine("car"))
        put(task("mine", "routine", "plants"), task("typed"))
        for (removeFinished in listOf(false, true)) {
            ReminderSettings.setCalendar(context, true)
            ReminderSettings.setRemoveFinished(context, removeFinished)
            calendar.events.clear()
            val own = calendar.calendars.firstOrNull()?.get("_id") as Long?
                ?: calendar.add("calendars", "account_name" to "LifeOps", "account_type" to "LOCAL")
            fun entry(key: String, start: String) = calendar.add(
                "events", "calendar_id" to own, "_sync_id" to key, "title" to key,
                "dtstart" to at(start).toEpochMilli(), "sync_data1" to "s|",
            )
            entry("routine:plants:2027-01-01", "2027-01-01T08:00:00")
            entry("routine:plants:2027-01-08", "2027-01-08T08:00:00")
            entry("due:mine", "2027-01-09T08:00:00")
            entry("tight:mine", "2027-01-09T07:00:00")
            entry("routine:car:2027-01-01", "2027-01-01T09:00:00")
            entry("due:typed", "2027-01-09T09:00:00")
            if (db.let { runBlocking { it.routineDao().getById("plants") } } == null) {
                add(routine("plants"))
                put(task("mine", "routine", "plants"))
            }

            remove("plants")

            val left = calendar.events.map { it["_sync_id"] as String }.toSet()
            assertEquals("remove=$removeFinished", !removeFinished, "routine:plants:2027-01-01" in left)
            assertTrue(left.none { it == "routine:plants:2027-01-08" || it.endsWith(":mine") })
            // A task that was finished or deleted by the user is left to the usual rule.
            assertEquals(!removeFinished, "due:typed" in left)
        }
    }

    @Test fun flowSavvyLosesOnlyMarkedUnfinishedTasksAndRetries() = runBlocking {
        add(routine("plants"))
        db.taskCacheDao().upsertAll(listOf(TaskCacheEntity(id = "1", title = "Plants")))
        val remote = FakeRemote(mutableMapOf("1" to "[routine:plants]", "2" to "[routine:plants2]", "3" to "plants"), down = true)
        remove("plants")

        RoutineRemoval.cleanFlowSavvy(context, db, remote)
        assertTrue(remote.deleted.isEmpty())
        remote.down = false
        RoutineRemoval.cleanFlowSavvy(context, db, remote)
        assertEquals(listOf("1"), remote.deleted)
        assertNull(db.taskCacheDao().getById("1"))
        // Done once: nothing is looked for again.
        remote.down = true
        RoutineRemoval.cleanFlowSavvy(context, db, remote)
        assertEquals(listOf("1"), remote.deleted)
    }

    @Test fun aNewRoutineWithTheSameIdIsNotCleanedUp() = runBlocking {
        add(routine("plants"))
        remove("plants")
        RoutineRemoval.forget(context, "plants")
        val remote = FakeRemote(mutableMapOf("1" to "[routine:plants]"))
        RoutineRemoval.cleanFlowSavvy(context, db, remote)
        assertTrue(remote.deleted.isEmpty())
        assertTrue(RuleStore(context).removed.isEmpty())
    }

    @Test fun aRoutineEndsAfterItsLastDay() {
        add(routine("plants", endsOn = "2027-01-04"), routine("car"))
        sweep("2027-01-04T23:59:00")
        assertEquals(setOf("plants", "car"), routineIds())
        sweep("2027-01-05T00:01:00")
        assertEquals(setOf("car"), routineIds())
    }

    @Test fun aRoutineEndsAfterItsCountOnceUndoIsOver() {
        val from = at("2027-01-02T00:00:00").toEpochMilli()
        add(routine("plants", endAfter = 2, countFrom = from))
        done("plants", "2027-01-01T09:00:00") // before the limit was set
        done("plants", "2027-01-03T09:00:00")
        sweep()
        assertEquals(setOf("plants"), routineIds())
        done("plants", "2027-01-04T11:55:00")
        sweep()
        assertEquals(setOf("plants"), routineIds())
        sweep("2027-01-04T12:05:00")
        assertTrue(routineIds().isEmpty())
    }

    @Test fun anEndedRoutineAsksForNothingWhileItWaits() = runBlocking {
        add(routine("plants", endAfter = 1), routine("car", endsOn = "2027-01-01"))
        done("plants", "2026-12-01T09:00:00")
        done("car", "2026-12-01T09:00:00")
        runRoutineOnDue(context, db, LocalDateTime.parse("2027-01-04T12:00:00"), false)
        assertTrue(shown.none { it == "routine:plants" || it == "routine:car" })
        // Nothing ahead: a day the routine was still running may stay.
        assertTrue(routineMoments(db, now, zone).none {
            it.start!! > now && (it.key.startsWith("routine:plants") || it.key.startsWith("routine:car"))
        })
        assertTrue(routineMoments(db, now, zone).none { it.key.startsWith("routine:plants") })
    }

    @Test fun aScriptTaskRemembersItsRoutineAndGoesWithIt() = runBlocking {
        add(routine("plants"))
        RuleStore(context).script = "a script"
        val answer = """{"actions":[
            {"key":"a","type":"create_task","args":{"title":"Soil","routine":"plants"}},
            {"key":"b","type":"create_task","args":{"title":"Loose","routine":"nothing"}},
            {"key":"c","type":"notify","args":{"text":"Water","routine":"plants"}}]}"""
        RoutineRules.tick(context, db, LocalDateTime.parse("2027-01-04T12:00:00"), RuleEngine { _, _ -> answer }) { _, _, _ -> true }
        assertEquals("plants", RuleStore(context).notified["c"])

        remove("plants")

        assertEquals(setOf("rule:b"), taskIds())
        var given = JSONObject()
        RoutineRules.current(context, db, LocalDateTime.parse("2027-01-04T12:00:00"), RuleEngine { _, input ->
            given = JSONObject(input)
            "{}"
        })
        assertEquals("plants", given.getJSONArray("removed").getJSONObject(0).getString("id"))
    }
}
