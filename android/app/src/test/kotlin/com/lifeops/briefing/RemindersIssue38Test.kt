package com.lifeops.briefing

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.scheduling.WorkHours
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RemindersIssue38Test {
    private val context = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.systemDefault()
    private val hours = WorkHours(Duration.ofHours(3))
    private lateinit var db: LifeOpsDatabase

    private fun at(local: String) = LocalDateTime.parse(local).atZone(zone).toInstant()
    private fun millis(local: String) = at(local).toEpochMilli()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val shown get() = manager.activeNotifications.map { it.tag }.toSet()
    private val alarm
        get() = shadowOf(context.getSystemService(AlarmManager::class.java)).nextScheduledAlarm?.triggerAtTime

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        for (name in listOf("reminder_outputs", "lifeops_reminders", "deadline_reminders", "reminder_alarm",
            "task_timers", "pomodoro", "lifeops_sticky_nudges")) {
            context.getSharedPreferences(name, 0).edit().clear().commit()
        }
    }

    @After fun close() = db.close()

    /** A small task far enough off that it is never tight. */
    private fun task(reminders: String, deadline: String? = "2027-01-20T18:00:00", id: String = "a") = OwnedTaskEntity(
        id = id, title = "Essay", estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0,
        deadlineEpochMillis = deadline?.let(::millis), remindersJson = reminders,
    )

    private fun check(task: OwnedTaskEntity, now: String) =
        DeadlineReminders.check(context, listOf(task), at(now), hours, zone)

    private fun press(label: String, now: String) {
        val action = manager.activeNotifications.single().notification.actions.single { it.title == label }
        DeadlineReminders.snoozePressed(context, shadowOf(action.actionIntent).savedIntent, at(now), zone)
    }

    /** Quiet hours around the real clock, for callers that do not pass a time. */
    private fun quietNow() {
        val now = LocalDateTime.now()
        val minute = now.hour * 60 + now.minute
        ReminderSettings.setQuietHours(context, (minute + 1440 - 60) % 1440, (minute + 60) % 1440)
        ReminderSettings.setQuiet(context, true)
    }

    private fun loud() = ReminderSettings.setQuiet(context, false)

    @Test fun remindersAreReadAndRubbishIsLeftOut() {
        for (json in listOf("", "null", "{}", "[", "[null,1,\"x\",{}]", "[{\"at\":null}]", "[{\"before\":-5}]",
            "[{\"before\":9223372036854775807}]", "[{\"at\":0}]")) {
            assertEquals(json, emptyList<TaskReminder>(), taskReminders(json, 1_000_000))
        }
        assertEquals(
            listOf(TaskReminder("at5", 5, false), TaskReminder("before1", 940_000, true)),
            taskReminders("[{\"at\":5},{\"before\":1},{\"before\":1},{}]", 1_000_000),
        )
        assertEquals(listOf("at5"), taskReminders("[{\"at\":5},{\"before\":1}]", null).map { it.spec })
    }

    @Test fun aDayBeforeMovesWithTheDueDate() {
        val task = task("[{\"before\":1440}]")
        check(task, "2027-01-19T17:59:00")
        assertTrue(shown.isEmpty())
        check(task, "2027-01-19T18:00:00")
        assertEquals(setOf("remind:a:before1440"), shown)

        val moved = task.copy(deadlineEpochMillis = millis("2027-01-25T18:00:00"))
        DeadlineReminders.dismissStale(context, listOf(moved), at("2027-01-19T19:00:00"))
        assertTrue(shown.isEmpty())
        check(moved, "2027-01-19T19:00:00")
        assertTrue(shown.isEmpty())
        check(moved, "2027-01-24T18:00:00")
        assertEquals(setOf("remind:a:before1440"), shown)
    }

    @Test fun aReminderIsSaidOnceAndAnOldOneNotAtAll() {
        val task = task("[{\"at\":${millis("2027-01-04T09:00:00")}}]")
        check(task, "2027-01-04T09:00:00")
        manager.cancelAll()
        check(task, "2027-01-04T09:15:00")
        assertTrue(shown.isEmpty())
        check(task.copy(id = "b"), "2027-01-06T09:00:00")
        assertTrue(shown.isEmpty())
        // Set late, but the deadline it counts back from is still ahead.
        check(task("[{\"before\":10080}]", "2027-01-08T18:00:00", "c"), "2027-01-06T09:00:00")
        assertEquals(setOf("remind:c:before10080"), shown)
    }

    @Test fun doneAndDeletedTasksLoseTheirReminder() {
        val task = task("[{\"at\":${millis("2027-01-04T09:00:00")}}]")
        check(task, "2027-01-04T09:00:00")
        DeadlineReminders.dismissStale(context, listOf(task), at("2027-01-04T09:05:00"))
        assertEquals(1, shown.size)
        DeadlineReminders.dismissStale(context, listOf(task.copy(completed = true)), at("2027-01-04T09:05:00"))
        assertTrue(shown.isEmpty())
        check(task.copy(id = "b"), "2027-01-04T09:00:00")
        DeadlineReminders.dismissStale(context, emptyList(), at("2027-01-04T09:05:00"))
        assertTrue(shown.isEmpty())
    }

    @Test fun snoozingChangesNoTaskAndComesBack() = runBlocking {
        val task = task("[{\"at\":${millis("2027-01-04T09:00:00")}}]")
        db.ownedTaskDao().insert(task)
        check(task, "2027-01-04T09:00:00")
        assertEquals(listOf("1 hour", "Tonight", "Tomorrow"),
            manager.activeNotifications.single().notification.actions.map { it.title.toString() })

        press("1 hour", "2027-01-04T09:05:00")
        assertTrue(shown.isEmpty())
        assertEquals(millis("2027-01-04T10:05:00"), alarm)
        check(task, "2027-01-04T10:04:00")
        assertTrue(shown.isEmpty())
        check(task, "2027-01-04T10:05:00")
        assertEquals(1, shown.size)

        press("Tonight", "2027-01-04T10:06:00")
        check(task, "2027-01-04T19:00:00")
        press("Tomorrow", "2027-01-04T19:01:00")
        check(task, "2027-01-05T07:59:00")
        assertTrue(shown.isEmpty())
        // Taken late, more than a day after the reminder itself.
        check(task, "2027-01-05T09:30:00")
        assertEquals(1, shown.size)
        assertEquals(task, db.ownedTaskDao().getById("a"))
    }

    @Test fun tonightIsNotOfferedInTheEvening() {
        assertFalse(Snooze.TONIGHT in snoozeChoices(at("2027-01-04T19:00:00"), zone))
        assertEquals(at("2027-01-04T21:00:00"), snoozedUntil(Snooze.TONIGHT, at("2027-01-04T20:00:00"), zone))
    }

    @Test fun quietHoursMayRunPastMidnight() {
        val end = at("2027-01-05T07:00:00")
        assertEquals(end, quietEndsAt(at("2027-01-04T22:00:00"), zone, 1320, 420))
        assertEquals(end, quietEndsAt(at("2027-01-05T06:59:00"), zone, 1320, 420))
        assertNull(quietEndsAt(end, zone, 1320, 420))
        assertNull(quietEndsAt(at("2027-01-04T21:59:00"), zone, 1320, 420))
        assertEquals(at("2027-01-04T14:00:00"), quietEndsAt(at("2027-01-04T13:00:00"), zone, 780, 840))
        assertNull(quietEndsAt(end, zone, 420, 420))
    }

    @Test fun nothingPostsInQuietHoursAndItComesAfter() {
        ReminderSettings.setQuiet(context, true)
        val reminder = task("[{\"at\":${millis("2027-01-04T23:00:00")}}]")
        // Short of time as well, so the deadline warning is held too.
        val late = OwnedTaskEntity("s", "Report", 40 * 3_600_000L, earliestStartEpochMillis = 0,
            deadlineEpochMillis = millis("2027-01-05T18:00:00"))
        val both = listOf(reminder, late)
        DeadlineReminders.check(context, both, at("2027-01-04T23:00:00"), hours, zone)
        assertTrue(shown.isEmpty())
        DeadlineReminders.check(context, both, at("2027-01-05T07:00:00"), hours, zone)
        assertEquals(setOf("deadline:s", "remind:a:at${millis("2027-01-04T23:00:00")}"), shown)
    }

    @Test fun theNextWakeAllowsForQuietHoursAndSnoozes() {
        val quiet = { at: Instant -> quietEndsAt(at, zone, 1320, 420) }
        val task = task("[{\"at\":${millis("2027-01-04T23:00:00")}}]")
        assertEquals(at("2027-01-05T07:00:00"),
            nextReminderWake(listOf(task), emptyList(), at("2027-01-04T12:00:00"), quiet))
        assertEquals(at("2027-01-04T13:00:00"),
            nextReminderWake(listOf(task), listOf(millis("2027-01-04T13:00:00")), at("2027-01-04T12:00:00"), quiet))
        assertNull(nextReminderWake(emptyList(), emptyList(), at("2027-01-04T23:00:00"), quiet))
    }

    @Test fun syncSetsTheAlarmAndPostsNothing() = runBlocking {
        db.ownedTaskDao().insert(task("[{\"before\":1440}]"))
        ReminderOutputs.sync(context, db, at("2027-01-04T09:00:00"), zone)
        assertEquals(millis("2027-01-19T18:00:00"), alarm)
        assertTrue(shown.isEmpty())
        ReminderSettings.setNotify(context, false)
        ReminderOutputs.sync(context, db, at("2027-01-04T09:00:00"), zone)
        assertNull(alarm)
    }

    // The other callers of postOnce: what each does with a refusal for quiet hours.

    @Test fun theGymAlertIsTriedAgain() = runBlocking {
        val alert = GymAlert(AlertLevel.HIGH, "Go today.")
        quietNow()
        publishGymPlanAlert(context, alert, LocalDate.now())
        assertTrue(shown.isEmpty())
        loud()
        publishGymPlanAlert(context, alert, LocalDate.now())
        assertEquals(setOf(StickyNudges.GYM), shown)
    }

    /** It is posted once only, so in quiet hours it is left to the widgets. */
    @Test fun theDigestStaysOnTheWidgetsInQuietHours() = runBlocking {
        quietNow()
        publishDigest(context, "A good week.", LocalDateTime.now())
        assertTrue(shown.isEmpty())
        assertEquals(listOf("A good week."), StickyNudges.active(context, LocalDate.now()))
    }

    @Test fun aRefusalIsNotRecorded() {
        quietNow()
        assertFalse(Reminders.postOnce(context, "routine:gym", "1", "Gym", "Gym is due."))
        loud()
        assertTrue(Reminders.postOnce(context, "routine:gym", "1", "Gym", "Gym is due."))
        quietNow()
        // Said already, which a caller may go on treating as said.
        assertTrue(Reminders.postOnce(context, "routine:gym", "1", "Gym", "Gym is due."))
    }

    @Test fun thePomodoroIsNotHeld() {
        quietNow()
        val action = NotificationCompat.Action(0, "Start", null)
        assertTrue(Reminders.postOnce(context, Pomodoro.KEY, "1", "Break over", "Pomodoro", action))
        val posted: Notification = manager.activeNotifications.single().notification
        assertEquals("Start", posted.actions.single().title)
    }
}
