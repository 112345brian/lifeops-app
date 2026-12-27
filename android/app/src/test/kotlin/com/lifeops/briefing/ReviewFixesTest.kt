package com.lifeops.briefing

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.nextInstanceId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReviewFixesTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: LifeOpsDatabase
    private val shown get() = context.getSystemService(NotificationManager::class.java)
        .activeNotifications.map { it.tag }.toSet()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        for (name in listOf("task_timers", "pomodoro", "lifeops_reminders")) {
            context.getSharedPreferences(name, 0).edit().clear().commit()
        }
    }

    @After fun close() = db.close()

    @Test fun finishingLogsTheTimerClearsWhatIsShownAndRepeats() = runBlocking {
        val repository = OwnedTaskRepository(db)
        val task = repository.create("Essay", 3_600_000, 0, System.currentTimeMillis() + 86_400_000,
            recurrence = Recurrence(1, Recurrence.Unit.DAY))
        val began = System.currentTimeMillis() - 120_000
        Pomodoro.save(context, PomodoroSettings(on = true))
        TaskTimers.start(context, task.id, began)
        Pomodoro.started(context, repository, task.id, began)
        TimerNotice.sync(context, db.ownedTaskDao())
        Reminders.postOnce(context, "deadline:${task.id}", "1", "Essay", "Short")

        TaskCompletion.set(context, db, task.id, true)

        assertTrue(TaskTimers.all(context).isEmpty())
        assertNull(Pomodoro.current(context))
        assertEquals(emptySet<String>(), shown)
        val done = db.ownedTaskDao().getById(task.id)!!
        assertTrue(done.completed)
        assertTrue(done.spentDurationMillis in 120_000L..180_000L)
        assertNotNull(db.ownedTaskDao().getById(nextInstanceId(task.id)))
        // Reopening starts nothing and stops nothing.
        TaskCompletion.set(context, db, task.id, false)
        assertTrue(TaskTimers.all(context).isEmpty())
    }

    @Test fun anOldExpiryDoesNotKeepTheAlarmFiring() {
        val now = Instant.parse("2027-01-04T09:00:00Z")
        val next = now.plus(Duration.ofHours(23))
        assertEquals(next, wakeAt(next, null, now))
        assertEquals(next, wakeAt(next, now.minus(Duration.ofHours(1)), now))
        assertEquals(now.plusSeconds(60), wakeAt(next, now.minusSeconds(10), now))
        assertEquals(now.plusSeconds(600), wakeAt(next, now.plusSeconds(600), now))
    }

    private val alarms get() = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms

    @Test fun aWakeDuringATickIsKeptForAfterwards() = runBlocking {
        var queued = 0
        LifeOpsComputeWorker.tickMutex.lock()
        try {
            handleWake(context) { queued++ }
        } finally {
            LifeOpsComputeWorker.tickMutex.unlock()
        }
        assertEquals(1, queued)
        assertTrue(alarms.isNotEmpty())
    }

    @Test fun aWakeNeverGoesToTheNetworkItself() = runBlocking {
        var queued = 0
        handleWake(context, online = true) { queued++ }
        assertEquals(1, queued)
    }

    private fun source(name: String): String {
        val root = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
        return File(root, "com/lifeops/briefing/$name.kt").readText()
    }

    /** What only a device or the whole worker would show. */
    @Test fun wiringThatMustStay() {
        assertFalse("a retry holds up every later one-time tick", "Result.retry()" in source("LifeOpsComputeWorker"))
        assertTrue("RoutineRules.current" in source("LifeOpsCalendar"))
        val tasks = source("ui/LocalTasksScreen")
        val chip = tasks.substringAfter("putInt(\"hoursPerDay\"").substringBefore("PomodoroRow()")
        assertTrue("localTasksChanged" in chip)
        val busy = tasks.substringAfter("val busyTime").substringBefore("val hours =")
        assertTrue("Dispatchers.IO" in busy && "PhoneCalendar.busy" in busy)
    }
}
