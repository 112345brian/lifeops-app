package com.lifeops.briefing

import com.lifeops.briefing.scheduling.WorkHours
import android.app.NotificationManager
import androidx.room.Room
import android.database.sqlite.SQLiteDatabase
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.TaskCacheEntity
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.data.toPast
import com.lifeops.briefing.ui.repeatLabel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TimeAndReminderTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: LifeOpsDatabase
    private lateinit var repository: OwnedTaskRepository
    private val zone = ZoneOffset.UTC

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        repository = OwnedTaskRepository(db)
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun close() = db.close()

    private fun at(day: Int, hour: Int = 8) = LocalDateTime.of(2027, 1, day, hour, 0).toInstant(zone)
    private fun millis(day: Int, hour: Int = 8) = at(day, hour).toEpochMilli()
    private val posted get() = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications

    @Test fun theTimerNotificationFollowsTheTimerAndStopsIt() = runBlocking {
        val task = repository.create("Essay", 3_600_000, 0)
        TaskTimers.start(context, task.id, System.currentTimeMillis() - 120_000)
        TimerNotice.sync(context, db.ownedTaskDao())
        TimerNotice.sync(context, db.ownedTaskDao())
        val shown = posted.single()
        assertEquals("Essay", shown.extras.getString("android.title"))
        assertEquals("Stop", shown.actions.single().title)
        assertTrue(shown.flags and android.app.Notification.FLAG_ONGOING_EVENT != 0)
        TaskTimers.discard(context, task.id)
        TimerNotice.sync(context, db.ownedTaskDao())
        assertTrue(posted.isEmpty())
    }

    @Test fun fixingASessionBringsAStepEstimateUpToDate() = runBlocking {
        val task = repository.create("Essay", 3_600_000, 0)
        repository.change(task.id) { asSteps(it, listOf(NewStep("draft", 120)), false) }
        repository.addSession(task.id, "timer:1", 60 * 60_000L)
        val fixed = repository.fixSession(task.id, "timer:1", 10 * 60_000L)
        assertEquals(120 * 60_000L, fixed.estimatedDurationMillis)
        assertEquals(110 * 60_000L, fixed.remainingDurationMillis)
    }

    @Test fun pomodoroBreaksNeverCountAsTaskTime() = runBlocking {
        val task = repository.create("A", 3_600_000, 0)
        val alarms = shadowOf(context.getSystemService(android.app.AlarmManager::class.java))
        fun spent() = runBlocking { db.ownedTaskDao().getById(task.id)!!.spentDurationMillis }
        // Off by default: a timer is just a timer.
        TaskTimers.start(context, task.id, 0)
        Pomodoro.started(context, repository, task.id, 0)
        assertNull(Pomodoro.current(context))
        TaskTimers.discard(context, task.id)
        Pomodoro.save(context, PomodoroSettings(on = true, every = 2))

        TaskTimers.start(context, task.id, 1_000)
        Pomodoro.started(context, repository, task.id, 1_000)
        val end = 1_000 + 25 * 60_000L
        assertEquals(end, alarms.nextScheduledAlarm!!.triggerAtTime)
        Pomodoro.end(context, repository, end - 5_000)
        assertEquals(0L, spent())
        // The alarm comes late; only the block counts.
        Pomodoro.end(context, repository, end + 600_000)
        assertEquals(25 * 60_000L, spent())
        assertEquals(end + 5 * 60_000L, Pomodoro.current(context)!!.endsAt)
        assertEquals("5 min break", posted.single().extras.getString("android.title"))
        assertEquals("Skip break", posted.single().actions.single().title)

        Pomodoro.next(context, repository, end + 700_000)
        assertEquals(mapOf(task.id to end + 700_000), TaskTimers.all(context))
        // Stopped by hand long after the block ran out.
        TaskTimers.stop(context, repository, task.id, end + 700_000 + 3_600_000)
        assertEquals(50 * 60_000L, spent())

        TaskTimers.start(context, task.id, 0)
        Pomodoro.started(context, repository, task.id, 0)
        Pomodoro.end(context, repository, 25 * 60_000L)
        assertEquals("15 min break", posted.single().extras.getString("android.title"))
        Pomodoro.end(context, repository, 40 * 60_000L)
        assertEquals("Break over", posted.single().extras.getString("android.title"))
        assertEquals(emptyMap<String, Long>(), TaskTimers.all(context))
        Pomodoro.stopped(context, task.id)
        assertNull(Pomodoro.current(context))
    }

    @Test fun timerIsLoggedOnceAndSurvivesARestart() = runBlocking {
        val task = repository.create("A", 60_000, 0)
        TaskTimers.start(context, task.id, 1_000)
        TaskTimers.start(context, task.id, 50_000)
        assertEquals(mapOf(task.id to 1_000L), TaskTimers.all(context))
        // The session was saved but the process died before the timer was cleared.
        repository.addSession(task.id, "timer:1000", 120_000)
        TaskTimers.stop(context, repository, task.id, 121_000)
        assertEquals(120_000L, db.ownedTaskDao().getById(task.id)!!.spentDurationMillis)
        assertEquals(emptyMap<String, Long>(), TaskTimers.all(context))
        TaskTimers.start(context, "gone", 1)
        TaskTimers.stop(context, repository, "gone", 100)
        assertEquals(emptyMap<String, Long>(), TaskTimers.all(context))
    }

    @Test fun weekdaysSkipTheWeekendAndAfterDoneCountsFromFinishing() {
        // 2027-01-01 is a Friday.
        val daily = OwnedTaskEntity("t", "T", 60_000, earliestStartEpochMillis = 0, deadlineEpochMillis = millis(1, 17),
            recurrenceJson = Recurrence(1, Recurrence.Unit.DAY, weekdays = true).toJson())
        assertEquals(millis(4, 17), nextInstance(daily, millis(1, 18), zone)!!.deadlineEpochMillis)
        val weekly = daily.copy(deadlineEpochMillis = millis(1, 17),
            recurrenceJson = Recurrence(1, Recurrence.Unit.WEEK, afterDone = true).toJson())
        val next = nextInstance(weekly, millis(5, 9), zone)!!
        assertEquals(millis(12, 17), next.deadlineEpochMillis)
        assertEquals(millis(6, 0), next.earliestStartEpochMillis)
        assertEquals(millis(8, 17), nextInstance(weekly.copy(
            recurrenceJson = Recurrence(1, Recurrence.Unit.WEEK).toJson()), millis(5, 9), zone)!!.deadlineEpochMillis)
        assertEquals("Every weekday", repeatLabel(daily.recurrenceJson))
        assertEquals("Every week after done", repeatLabel(weekly.recurrenceJson))
        assertEquals(Recurrence(1, Recurrence.Unit.DAY, weekdays = true), Recurrence.parse(daily.recurrenceJson))
    }

    @Test fun deadlineReminderOnceAgainWhenWorseAndAfterSnooze() {
        fun task(minutes: Long) = OwnedTaskEntity("a", "Essay", minutes * 60_000, earliestStartEpochMillis = 0,
            deadlineEpochMillis = millis(2))
        val hours = WorkHours(java.time.Duration.ofHours(3))
        fun check(minutes: Long, now: java.time.Instant = at(1)) =
            DeadlineReminders.check(context, listOf(task(minutes)), now, hours, zone)
        check(30)
        assertEquals(0, posted.size)
        check(300) // tight
        assertEquals(1, posted.size)
        assertEquals("Tomorrow", posted.single().actions.single().title)
        context.getSystemService(NotificationManager::class.java).cancelAll()
        check(300)
        assertEquals(0, posted.size)
        check(600) // short
        assertEquals(1, posted.size)
        DeadlineReminders.snooze(context, "a", at(1, 9), zone)
        assertEquals(0, posted.size)
        check(600, at(1, 20))
        assertEquals(0, posted.size)
        DeadlineReminders.check(context, listOf(task(600).copy(deadlineEpochMillis = millis(3))), at(2, 9), hours, zone)
        assertEquals(1, posted.size)
        DeadlineReminders.check(context, emptyList(), at(2, 9), hours, zone)
        assertEquals(0, posted.size)
    }

    @Test fun learnedEstimatesReachOnlyTasksWithoutOne() = runBlocking {
        val given = repository.create("Essay nine", 600_000, 0, kind = "essay")
        repeat(3) { n ->
            val done = repository.create("Essay $n", 1_800_000, 0, kind = "essay")
            TaskTimers.start(context, done.id, 1_000L + n)
            TaskTimers.stop(context, repository, done.id, part = "draft", millis = 7_800_000)
            repository.setCompleted(done.id, true)
        }
        val guessed = repository.create("Essay ten", 1_800_000, 0, kind = "Essay", estimateGuessed = true)
        // Planned at the cautious end of what was learned, not the middle.
        assertTrue(guessed.estimatedDurationMillis in 7_800_001L..12_000_000L)
        assertEquals(600_000L, db.ownedTaskDao().getById(given.id)!!.estimatedDurationMillis)
        val past = db.ownedTaskDao().getAll().map { it.toPast() }
        assertEquals("usually 2 h 10 min, 3 times", learnedEstimate("essay", past).why)
        assertEquals("draft usually 2 h 10 min", partsLabel("essay", past))
        // A correction replaces what that session counted for.
        repository.addSession(given.id, "timer:5", 3_600_000)
        assertEquals(60_000L, repository.fixSession(given.id, "timer:5", 60_000).spentDurationMillis)
        assertEquals(0L, repository.fixSession(given.id, "timer:5", 0).spentDurationMillis)
    }

    @Test fun migrationFromV4KeepsTasksAndProgress() = runBlocking {
        val name = "spent-migration-test.db"
        context.deleteDatabase(name)
        Room.databaseBuilder(context, LifeOpsDatabase::class.java, name).allowMainThreadQueries().build().run {
            taskCacheDao().insert(TaskCacheEntity("keep", "Keep"))
            close()
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP TABLE owned_tasks")
            com.lifeops.briefing.data.routinesBeforeSeven(it)
            it.execSQL(
                "CREATE TABLE `owned_tasks` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                    "`estimatedDurationMillis` INTEGER NOT NULL, `completedDurationMillis` INTEGER NOT NULL, " +
                    "`earliestStartEpochMillis` INTEGER NOT NULL, `deadlineEpochMillis` INTEGER, " +
                    "`priority` INTEGER NOT NULL, `completed` INTEGER NOT NULL, `splittable` INTEGER NOT NULL, " +
                    "`minimumBlockMillis` INTEGER NOT NULL, `dependenciesJson` TEXT NOT NULL, " +
                    "`pinnedBlocksJson` TEXT NOT NULL, `recurrenceJson` TEXT, `sourceProvider` TEXT, " +
                    "`sourceId` TEXT, `sourceJson` TEXT, PRIMARY KEY(`id`))",
            )
            it.execSQL("INSERT INTO owned_tasks VALUES ('a','A',60000,20000,0,NULL,0,0,0,900000,'[]','[]',NULL,NULL,NULL,NULL)")
            it.version = 4
        }
        val after = Room.databaseBuilder(context, LifeOpsDatabase::class.java, name)
            .allowMainThreadQueries().addMigrations(LifeOpsDatabase.MIGRATION_4_5, LifeOpsDatabase.MIGRATION_5_6, LifeOpsDatabase.MIGRATION_6_7,
                LifeOpsDatabase.MIGRATION_7_8, LifeOpsDatabase.MIGRATION_8_9,
                LifeOpsDatabase.MIGRATION_9_10).build()
        try {
            val task = after.ownedTaskDao().getById("a")!!
            assertEquals(20_000L, task.spentDurationMillis)
            assertEquals("{}", task.spentJson)
            assertEquals("{}", task.partsJson)
            assertNull(task.kind)
            assertEquals(false, task.estimateGuessed)
            assertEquals("{}", task.itemsJson)
            assertNull(task.shape)
            assertNull(task.deadlineEpochMillis)
            assertEquals("Keep", after.taskCacheDao().getById("keep")?.title)
        } finally {
            after.close()
            context.deleteDatabase(name)
        }
    }
}
