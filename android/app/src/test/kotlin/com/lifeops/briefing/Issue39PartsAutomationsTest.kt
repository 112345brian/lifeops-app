package com.lifeops.briefing

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import androidx.room.Room
import com.lifeops.briefing.PartsAutomations.Automation
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Issue39PartsAutomationsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.systemDefault()
    private lateinit var db: LifeOpsDatabase

    private fun at(local: String) = LocalDateTime.parse(local).atZone(zone).toInstant()
    private fun millis(local: String) = at(local).toEpochMilli()
    private val shown
        get() = context.getSystemService(NotificationManager::class.java).activeNotifications.map { it.tag }.toSet()
    private val alarm
        get() = shadowOf(context.getSystemService(AlarmManager::class.java)).nextScheduledAlarm?.triggerAtTime

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        for (name in listOf("reminder_outputs", "lifeops_reminders", "parts_automations")) {
            context.getSharedPreferences(name, 0).edit().clear().commit()
        }
    }

    @After fun close() = db.close()

    private fun task(id: String) = OwnedTaskEntity(
        id = id, title = id, estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0,
        createdAtEpochMillis = millis("2026-12-01T10:00:00"),
    )

    private fun save(vararg tasks: OwnedTaskEntity) = runBlocking {
        val dao = db.ownedTaskDao()
        tasks.forEach { if (dao.getById(it.id) == null) dao.insert(it) else dao.update(it) }
    }

    private fun run(local: String) = runBlocking { PartsAutomations.run(context, db, at(local), zone) }

    private fun waiting(check: String?) =
        task("a").copy(waitingOn = "Sam", checkAgainEpochMillis = check?.let(::millis))

    @Test fun `unblocked is said once, after quiet hours`() {
        ReminderSettings.setQuiet(context, true)
        save(waiting(null))
        run("2027-01-05T21:00:00")
        assertEquals(emptySet<String>(), shown)
        save(task("a"))
        run("2027-01-05T23:00:00")
        assertEquals(emptySet<String>(), shown)
        assertEquals(millis("2027-01-06T07:00:00"), alarm)
        run("2027-01-06T07:00:00")
        assertEquals(setOf("unblocked:a"), shown)
    }

    @Test fun `check again comes at its time and goes when the wait is over`() {
        save(waiting("2027-01-05T15:00:00"))
        run("2027-01-05T10:00:00")
        assertEquals(emptySet<String>(), shown)
        assertEquals(millis("2027-01-05T15:00:00"), alarm)
        run("2027-01-05T15:00:00")
        assertEquals(setOf("checkagain:a"), shown)
        PartsAutomations.setEnabled(context, Automation.UNBLOCKED_TASKS, false)
        save(task("a"))
        run("2027-01-05T16:00:00")
        assertEquals(emptySet<String>(), shown)
        assertNull(alarm)
    }

    @Test fun `the weekly review names stalled tasks once a week`() {
        save(task("whole").copy(partOrderJson = """{"a":0}"""), task("a"))
        run("2027-01-04T10:00:00")
        assertEquals(setOf("partsreview"), shown)
        Reminders.cancel(context, "partsreview")
        run("2027-01-06T10:00:00")
        assertEquals(emptySet<String>(), shown)
        run("2027-01-11T10:00:00")
        assertEquals(setOf("partsreview"), shown)
    }

    @Test fun `each automation has its own off switch`() {
        Automation.values().forEach { PartsAutomations.setEnabled(context, it, false) }
        save(waiting("2027-01-04T09:00:00"), task("whole").copy(partOrderJson = """{"b":0}"""), task("b"))
        run("2027-01-04T10:00:00")
        save(task("a"))
        run("2027-01-04T11:00:00")
        assertEquals(emptySet<String>(), shown)
        assertNull(alarm)
    }
}
