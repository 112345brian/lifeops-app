package com.lifeops.briefing

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.tasks.partOrderJson
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Issue31PartsRemindersTest {
    private val context = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.systemDefault()
    private lateinit var db: LifeOpsDatabase

    private fun at(local: String) = LocalDateTime.parse(local).atZone(zone).toInstant()
    private fun millis(local: String) = at(local).toEpochMilli()
    private val posted
        get() = context.getSystemService(NotificationManager::class.java).activeNotifications
    private val shown get() = posted.map { it.tag }.toSet()
    private val text
        get() = posted.single().notification.extras.getCharSequence("android.text").toString()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        for (name in listOf("reminder_outputs", "lifeops_reminders", "parts_reminders", "deadline_reminders", "parts_automations")) {
            context.getSharedPreferences(name, 0).edit().clear().commit()
        }
    }

    @After fun close() = db.close()

    private fun task(id: String) = OwnedTaskEntity(
        id = id, title = id, estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0,
        createdAtEpochMillis = millis("2026-12-01T10:00:00"),
    )

    private fun whole(due: String = "2027-01-15T17:00:00") = task("w").copy(
        deadlineEpochMillis = millis(due), partOrderJson = partOrderJson(mapOf("a" to 0L, "b" to 1L)),
    )

    private fun save(vararg tasks: OwnedTaskEntity) = runBlocking {
        val dao = db.ownedTaskDao()
        tasks.forEach { if (dao.getById(it.id) == null) dao.insert(it) else dao.update(it) }
    }

    private fun run(local: String) = runBlocking {
        PartsReminders.run(context, db, at(local), zone, WorkHours(Duration.ofHours(8)))
    }

    private fun clearShade() = context.getSystemService(NotificationManager::class.java).cancelAll()

    @Test fun `three days before and the morning of share one notification and neither repeats`() {
        save(whole(), task("a"), task("b"))
        run("2027-01-12T07:59:00")
        assertEquals(emptySet<String>(), shown)
        run("2027-01-12T08:00:00")
        assertEquals(setOf("partsdue:w"), shown)
        clearShade()
        run("2027-01-13T09:00:00")
        assertEquals(emptySet<String>(), shown)
        run("2027-01-15T08:00:00")
        assertEquals(setOf("partsdue:w"), shown)
        assertEquals("Due today 17:00 · 2 of 2 parts left", text)
        clearShade()
        run("2027-01-15T09:00:00")
        assertEquals(emptySet<String>(), shown)
    }

    @Test fun `none when all parts are done, and one shown goes`() {
        save(whole(), task("a"), task("b"))
        run("2027-01-12T09:00:00")
        save(task("a").copy(completed = true), task("b").copy(completed = true))
        run("2027-01-12T10:00:00")
        assertEquals(emptySet<String>(), shown)
        run("2027-01-15T09:00:00")
        assertEquals(emptySet<String>(), shown)
    }

    @Test fun `short of time is said ahead of the three days`() {
        save(whole(), task("a").copy(estimatedDurationMillis = Duration.ofHours(500).toMillis()), task("b"))
        run("2027-01-04T09:00:00")
        assertEquals(setOf("partsdue:w"), shown)
        assertEquals("Due Fri 15 Jan, 17:00 · 2 of 2 parts left · Short of time", text)
    }

    @Test fun `quiet hours hold it for a later run`() {
        ReminderSettings.setQuiet(context, true)
        ReminderSettings.setQuietHours(context, 22 * 60, 9 * 60)
        save(whole(), task("a"), task("b"))
        run("2027-01-12T08:30:00")
        assertEquals(emptySet<String>(), shown)
        run("2027-01-12T09:00:00")
        assertEquals(setOf("partsdue:w"), shown)
    }

    @Test fun `a moved due date takes the old one down and is announced anew`() {
        save(whole(), task("a"), task("b"))
        run("2027-01-12T09:00:00")
        save(whole("2027-02-15T17:00:00"))
        run("2027-01-12T10:00:00")
        assertEquals(emptySet<String>(), shown)
        run("2027-02-12T09:00:00")
        assertEquals(setOf("partsdue:w"), shown)
    }

    @Test fun `only a task with parts and a due date is covered`() {
        val tasks = listOf(whole(), task("a"), task("b"), task("plain").copy(deadlineEpochMillis = 1))
        assertEquals(setOf("w"), coveredByPartsReminders(tasks.map { it.toSync() }))
    }

    @Test fun `one only waited for is covered until the wait is over, and longer with no work of its own`() {
        val waits = task("w").copy(deadlineEpochMillis = millis("2027-01-15T17:00:00"), dependenciesJson = "[\"a\"]")
        fun covered(vararg tasks: OwnedTaskEntity) = coveredByPartsReminders(tasks.map { it.toSync() })
        assertEquals(setOf("w"), covered(waits, task("a")))
        assertEquals(emptySet<String>(), covered(waits, task("a").copy(completed = true)))
        assertEquals(setOf("w"), covered(waits.copy(noOwnWork = true), task("a").copy(completed = true)))
        assertEquals(emptySet<String>(), covered(waits))
    }

    private fun deadlines(local: String, hoursPerDay: Long = 8) = runBlocking {
        DeadlineReminders.check(
            context, db.ownedTaskDao().getAll(), at(local), WorkHours(Duration.ofHours(hoursPerDay)), zone,
        )
    }

    private fun short() = save(
        whole(), task("a").copy(estimatedDurationMillis = Duration.ofHours(500).toMillis()), task("b"),
    )

    @Test fun `the compute tick's run says it, with every automation switched off`() {
        PartsAutomations.Automation.values().forEach { PartsAutomations.setEnabled(context, it, false) }
        save(whole(), task("a"), task("b"))
        runBlocking { PartsAutomations.run(context, db, at("2027-01-12T09:00:00"), zone) }
        assertEquals(setOf("partsdue:w"), shown)
    }

    @Test fun `a short task with parts gets one notification, not two`() {
        short()
        deadlines("2027-01-04T09:00:00")
        assertEquals(emptySet<String>(), shown)
        run("2027-01-04T09:00:00")
        deadlines("2027-01-04T09:00:00")
        assertEquals(setOf("partsdue:w"), shown)
    }

    @Test fun `only tight before the three days, the deadline warning still speaks, then gives way`() {
        // 14 hours of work against the two 8 hour days that remain: tight, not short.
        save(
            whole("2027-01-15T23:00:00"), task("a").copy(estimatedDurationMillis = Duration.ofHours(14).toMillis()),
            task("b"),
        )
        deadlines("2027-01-08T00:00:00", hoursPerDay = 2)
        val before = shown
        assertEquals(setOf("deadline:w"), before)
        run("2027-01-12T09:00:00")
        deadlines("2027-01-12T09:00:00")
        assertEquals(setOf("partsdue:w"), shown)
    }

    @Test fun `all parts done, neither says anything`() {
        save(
            whole().copy(estimatedDurationMillis = Duration.ofHours(500).toMillis()),
            task("a").copy(completed = true), task("b").copy(completed = true),
        )
        deadlines("2027-01-12T09:00:00")
        run("2027-01-12T09:00:00")
        assertEquals(emptySet<String>(), shown)
    }

    @Test fun `bringing reminders in step takes down one no longer true and keeps one that is`() {
        save(whole(), task("a"), task("b"))
        run("2027-01-12T09:00:00")
        fun sync() = runBlocking { ReminderOutputs.sync(context, db, at("2027-01-12T10:00:00"), zone) }
        sync()
        assertEquals(setOf("partsdue:w"), shown)
        save(task("a").copy(completed = true), task("b").copy(completed = true))
        sync()
        assertEquals(emptySet<String>(), shown)
    }

    @Test fun `a change to tasks redraws the parts widget`() {
        val root = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
        assertTrue("PartsWidget().updateAll" in File(root, "com/lifeops/briefing/LocalTasksRefresh.kt").readText())
    }

    @Test fun `past the due date nothing is said`() {
        save(whole(), task("a"), task("b"))
        run("2027-01-15T18:00:00")
        assertEquals(emptySet<String>(), shown)
    }
}
