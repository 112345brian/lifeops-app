package com.lifeops.briefing

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.rules.postRuleNotification
import com.lifeops.briefing.scheduling.workHours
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Enough of the calendar provider to hold calendars, events and reminders, and note every write. */
class FakeCalendars : ContentProvider() {
    val tables = mapOf<String, MutableList<MutableMap<String, Any?>>>(
        "calendars" to mutableListOf(), "events" to mutableListOf(), "reminders" to mutableListOf(),
    )
    val writes = mutableListOf<Pair<String, Map<String, Any?>>>()
    private var nextId = 100L

    val calendars get() = tables.getValue("calendars")
    val events get() = tables.getValue("events")
    val reminders get() = tables.getValue("reminders")

    fun add(table: String, vararg values: Pair<String, Any?>): Long {
        val id = nextId++
        tables.getValue(table).add(mutableMapOf("_id" to id, *values))
        return id
    }

    private fun table(uri: Uri) = uri.pathSegments.first()

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val cursor = MatrixCursor(projection!!)
        val rows = if (table(uri) == "instances") {
            events.map {
                mapOf(
                    "title" to it["title"], "begin" to it["dtstart"], "end" to it["dtend"], "allDay" to 0,
                    "availability" to 0, "selfAttendeeStatus" to 0, "eventStatus" to null,
                    "calendar_id" to it["calendar_id"],
                )
            }
        } else {
            tables.getValue(table(uri))
        }
        rows.forEach { row -> cursor.addRow(projection.map { if (it == "deleted") 0 else row[it] }.toTypedArray()) }
        return cursor
    }

    private fun map(values: ContentValues) = values.keySet().associateWith { values.get(it) }

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        assertOwnAdapter(uri)
        val row = map(values!!)
        writes += "insert ${table(uri)}" to row
        val id = add(table(uri), *row.toList().toTypedArray())
        return ContentUris.withAppendedId(uri, id)
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
        assertOwnAdapter(uri)
        val row = tables.getValue(table(uri)).single { it["_id"] == ContentUris.parseId(uri) }
        writes += "update ${table(uri)}" to row.toMap()
        row.putAll(map(values!!))
        return 1
    }

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
        assertOwnAdapter(uri)
        val rows = tables.getValue(table(uri))
        val gone = if (selection == null) {
            rows.filter { it["_id"] == ContentUris.parseId(uri) }
        } else {
            rows.filter { it["event_id"].toString() == args!!.single() }
        }.toList()
        gone.forEach { writes += "delete ${table(uri)}" to it.toMap() }
        rows.removeAll(gone)
        if (table(uri) == "calendars") {
            gone.forEach { calendar -> events.removeAll { it["calendar_id"] == calendar["_id"] } }
        }
        return gone.size
    }

    private fun assertOwnAdapter(uri: Uri) {
        assertEquals("true", uri.getQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER))
        assertEquals("LifeOps", uri.getQueryParameter("account_name"))
        assertEquals("LOCAL", uri.getQueryParameter("account_type"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReminderOutputsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.systemDefault()
    private val now = at("2027-01-04T08:00:00")
    private lateinit var db: LifeOpsDatabase
    private lateinit var fake: FakeCalendars
    private var personal = 0L
    private var lookalike = 0L

    private fun at(local: String) = LocalDateTime.parse(local).atZone(zone).toInstant()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val shown get() = manager.activeNotifications.map { it.tag }.toSet()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        fake = Robolectric.setupContentProvider(FakeCalendars::class.java, CalendarContract.AUTHORITY)
        shadowOf(context).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
        )
        for (name in listOf("reminder_outputs", "phone_calendar", "lifeops_reminders", "deadline_reminders",
            "lifeops_calendar", "calendar_watch", "task_timers", "pomodoro")) {
            context.getSharedPreferences(name, 0).edit().clear().commit()
        }
        personal = fake.add("calendars", "account_name" to "me@example.com", "account_type" to "com.google")
        lookalike = fake.add("calendars", "account_name" to "LifeOps", "account_type" to "com.google")
        for (calendar in listOf(personal, lookalike)) {
            fake.add("events", "calendar_id" to calendar, "title" to "Theirs", "_sync_id" to "due:a",
                "dtstart" to at("2027-01-04T12:00:00").toEpochMilli(),
                "dtend" to at("2027-01-04T13:00:00").toEpochMilli())
        }
    }

    @After fun close() = db.close()

    private fun task(id: String, deadline: String?, hours: Long = 6) = OwnedTaskEntity(
        id = id, title = id.uppercase(), estimatedDurationMillis = hours * 3_600_000, earliestStartEpochMillis = 0,
        deadlineEpochMillis = deadline?.let { at(it).toEpochMilli() },
    )

    private fun put(vararg tasks: OwnedTaskEntity) = runBlocking {
        tasks.forEach { if (db.ownedTaskDao().update(it) == 0) db.ownedTaskDao().insert(it) }
    }

    private fun sync(at: Instant = now) = runBlocking { ReminderOutputs.sync(context, db, at, zone) }

    private val own get() = fake.calendars.filter { it["account_name"] == "LifeOps" && it["account_type"] == "LOCAL" }
    private val entries get() = fake.events.filter { e -> own.any { it["_id"] == e["calendar_id"] } }
    private fun entry(key: String) = entries.singleOrNull { it["_sync_id"] == key }
    private fun alerts(key: String) =
        fake.reminders.filter { it["event_id"] == entry(key)!!["_id"] }.map { it["minutes"] }

    private fun calendarOn() = ReminderSettings.setCalendar(context, true)

    private fun untouched() {
        assertEquals(2, fake.calendars.count { it["_id"] in listOf(personal, lookalike) })
        assertEquals(2, fake.events.count { it["title"] == "Theirs" })
        val mine = own.map { it["_id"] }.toSet()
        fake.writes.filter { it.first.endsWith("events") }.forEach { (what, row) ->
            val calendar = row["calendar_id"]
            assertFalse("$what $row", calendar == personal || calendar == lookalike)
            if (mine.isNotEmpty()) assertTrue("$what $row", calendar in mine)
        }
        fake.writes.filter { it.first == "delete calendars" }.forEach { (_, row) ->
            assertEquals("LOCAL", row["account_type"])
        }
    }

    @Test fun nothingIsWrittenUntilSwitchedOn() {
        put(task("a", "2027-01-08T18:00:00"))
        assertTrue(ReminderSettings.notify(context))
        assertFalse(ReminderSettings.calendar(context))
        sync()
        assertTrue(fake.writes.isEmpty())
    }

    @Test fun momentsAreWrittenOnceAndFollowTheTask() {
        calendarOn()
        put(task("a", "2027-01-08T18:00:00"))
        sync()
        assertEquals(setOf("due:a", "tight:a", "short:a"), entries.map { it["_sync_id"] }.toSet())
        assertEquals(at("2027-01-08T18:00:00").toEpochMilli(), entry("due:a")!!["dtstart"])
        assertTrue((entry("tight:a")!!["dtstart"] as Long) < entry("short:a")!!["dtstart"] as Long)
        assertEquals("A · Tight", entry("tight:a")!!["title"])

        val writes = fake.writes.size
        sync()
        sync(now.plusSeconds(90))
        assertEquals("a second look changes nothing", writes, fake.writes.size)

        val id = entry("due:a")!!["_id"]
        put(task("a", "2027-01-08T18:02:00"))
        sync()
        assertEquals(id, entry("due:a")!!["_id"])
        assertEquals(at("2027-01-08T18:02:00").toEpochMilli(), entry("due:a")!!["dtstart"])
        assertEquals(3, entries.size)
        assertEquals(1, own.size)
        untouched()
    }

    @Test fun doneDeletedAndPassedEntriesGoWhenAskedTo() {
        calendarOn()
        ReminderSettings.setRemoveFinished(context, true)
        put(task("a", "2027-01-08T18:00:00"), task("b", "2027-01-09T18:00:00"), task("c", "2027-01-05T10:00:00", 1))
        sync()
        assertNotNull(entry("due:a"))
        // Done, as a change from the computer leaves it.
        put(task("a", "2027-01-08T18:00:00").copy(completed = true))
        runBlocking { db.ownedTaskDao().deleteById("b") }
        sync()
        assertTrue(entries.all { it["_sync_id"].toString().endsWith(":c") })

        // Kept while its alert is current, gone once over.
        sync(at("2027-01-05T10:10:00"))
        assertNotNull(entry("due:c"))
        assertEquals(at("2027-01-05T10:30:00"), LifeOpsCalendar.nextExpiry(context))
        sync(at("2027-01-05T10:31:00"))
        assertTrue(entries.isEmpty())
        assertNull(LifeOpsCalendar.nextExpiry(context))
        untouched()
    }

    @Test fun aMomentJustReachedStaysUntilItIsOver() {
        calendarOn()
        put(task("a", "2027-01-08T18:00:00"))
        sync()
        val start = Instant.ofEpochMilli(entry("tight:a")!!["dtstart"] as Long)
        sync(start.plusSeconds(60))
        assertEquals(start.toEpochMilli(), entry("tight:a")!!["dtstart"])
        sync(start.plus(Duration.ofMinutes(31)))
        assertNotNull(entry("tight:a"))
        ReminderSettings.setRemoveFinished(context, true)
        sync(start.plus(Duration.ofMinutes(31)))
        assertNull(entry("tight:a"))
        assertNotNull(entry("short:a"))
    }

    @Test fun finishedAndPastEntriesStayButNeverAlert() {
        calendarOn()
        ReminderSettings.setNotify(context, false)
        assertFalse(ReminderSettings.removeFinished(context))
        put(task("a", "2027-01-08T18:00:00"), task("b", "2027-01-09T18:00:00"), task("c", "2027-01-05T10:00:00", 1))
        sync()
        val ids = entries.map { it["_id"] }.toSet()
        fun silent(id: String) = entries.filter { it["_sync_id"].toString().endsWith(":$id") }.also { list ->
            assertTrue(list.isNotEmpty())
            list.forEach { assertEquals(0, it["hasAlarm"]) }
            assertTrue(fake.reminders.none { r -> list.any { it["_id"] == r["event_id"] } })
        }

        put(task("a", "2027-01-08T18:00:00").copy(completed = true))
        runBlocking { db.ownedTaskDao().deleteById("b") }
        sync()
        silent("a")
        silent("b")
        assertEquals(ids, entries.map { it["_id"] }.toSet())
        sync(at("2027-01-05T10:31:00"))
        silent("c")
        assertEquals(ids, entries.map { it["_id"] }.toSet())
        assertNull(LifeOpsCalendar.nextExpiry(context))
        val writes = fake.writes.size
        sync(at("2027-01-05T11:00:00"))
        assertEquals("nothing is rewritten afterwards", writes, fake.writes.size)

        // A new deadline moves the same entry, and it alerts again.
        val due = entry("due:c")!!["_id"]
        put(task("c", "2027-01-07T10:00:00", 1))
        sync(at("2027-01-05T11:00:00"))
        assertEquals(due, entry("due:c")!!["_id"])
        assertEquals(at("2027-01-07T10:00:00").toEpochMilli(), entry("due:c")!!["dtstart"])
        assertEquals(listOf(60), alerts("due:c"))
        assertEquals(entries.size, entries.map { it["_sync_id"] }.toSet().size)
        untouched()
    }

    @Test fun aDeadlineMovedIntoThePastMovesTheEntry() {
        calendarOn()
        put(task("a", "2027-01-08T18:00:00"))
        sync()
        val due = entry("due:a")!!["_id"]
        put(task("a", "2027-01-03T18:00:00"))
        sync()
        assertEquals(due, entry("due:a")!!["_id"])
        assertEquals(at("2027-01-03T18:00:00").toEpochMilli(), entry("due:a")!!["dtstart"])
        assertEquals(emptyList<Any>(), alerts("due:a"))
        // Forecasts that can no longer happen are not history.
        assertNull(entry("tight:a"))
        assertNull(entry("short:a"))
    }

    @Test fun switchingOffRemovesOnlyOurCalendar() {
        calendarOn()
        put(task("a", "2027-01-08T18:00:00"))
        sync()
        ReminderSettings.setCalendar(context, false)
        sync()
        assertTrue(own.isEmpty())
        assertEquals(2, fake.events.size)
        assertEquals(2, fake.calendars.size)
        untouched()
    }

    private fun mine(title: String): Long = fake.add("events", "calendar_id" to own.single()["_id"], "title" to title,
        "dtstart" to at("2027-01-05T12:00:00").toEpochMilli(), "dtend" to at("2027-01-05T14:00:00").toEpochMilli())

    @Test fun eventsTheUserAddsToOurCalendarAreLeftAlone() {
        calendarOn()
        ReminderSettings.setRemoveFinished(context, true)
        put(task("a", "2027-01-08T18:00:00"))
        sync()
        mine("Dentist")
        val added = fake.events.single { it["title"] == "Dentist" }.toMap()
        val before = fake.writes.size
        sync(at("2027-01-06T09:00:00"))
        assertEquals(added, fake.events.single { it["title"] == "Dentist" })
        assertTrue(fake.writes.drop(before).none { it.second["_id"] == added["_id"] })

        // Switched off: our entries go, theirs and the calendar it sits in stay.
        ReminderSettings.setCalendar(context, false)
        sync()
        assertEquals(listOf("Dentist"), entries.map { it["title"] })
        ReminderSettings.setCalendar(context, true)
        sync()
        assertEquals(1, own.size)
        assertNotNull(entry("due:a"))
    }

    @Test fun withThePermissionTakenBackNothingAsksToBeTidied() {
        calendarOn()
        put(task("a", "2027-01-08T18:00:00"))
        sync()
        assertNotNull(LifeOpsCalendar.nextExpiry(context))
        shadowOf(context).denyPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        sync(at("2027-01-09T00:00:00"))
        assertNull(LifeOpsCalendar.nextExpiry(context))
    }

    @Test fun aRoutineTheScriptWillSilenceGetsNoEntry() = runBlocking {
        db.routineDao().upsert(com.lifeops.briefing.data.RoutineEntity(
            id = "plants", title = "Plants", timesPerWindow = 1, perDays = 3, anchor = "since_last",
            onDue = com.lifeops.briefing.data.RoutineEntity.ON_DUE_NOTIFY,
        ))
        db.historyEventDao().insert(com.lifeops.briefing.data.HistoryEventEntity(
            domain = "plants", timestampEpochMillis = at("2027-01-03T09:00:00").toEpochMilli(), eventType = "completed",
        ))
        val asked = mutableListOf<Instant>()
        suspend fun keys(quiet: Set<String>) =
            routineMoments(db, now, zone) { asked += it; quiet }.map { it.key }.filter { it.startsWith("routine:plants") }
        assertEquals(listOf("routine:plants:2027-01-06"), keys(emptySet()))
        assertEquals(emptyList<String>(), keys(setOf("plants")))
        assertTrue("asked about the morning it comes due", at("2027-01-06T08:00:00") in asked)
    }

    @Test fun onlyTheDeadlineAlertsTwiceOverWhenBothAreOn() {
        calendarOn()
        put(task("a", "2027-01-08T18:00:00"))
        sync()
        assertEquals(listOf(60), alerts("due:a"))
        assertEquals(emptyList<Any>(), alerts("tight:a"))
        assertEquals(0, entry("short:a")!!["hasAlarm"])

        ReminderSettings.setNotify(context, false)
        sync()
        assertEquals(listOf(0), alerts("tight:a"))
        assertEquals(1, entry("short:a")!!["hasAlarm"])
        ReminderSettings.setNotify(context, true)
        sync()
        assertEquals(emptyList<Any>(), alerts("tight:a"))
    }

    @Test fun routinesThatNotifyGetTheirNextMorning() {
        calendarOn()
        runBlocking {
            db.routineDao().upsert(com.lifeops.briefing.data.RoutineEntity(
                id = "plants", title = "Plants", timesPerWindow = 1, perDays = 3, anchor = "since_last", onDue = com.lifeops.briefing.data.RoutineEntity.ON_DUE_NOTIFY,
            ))
            db.historyEventDao().insert(com.lifeops.briefing.data.HistoryEventEntity(
                domain = "plants", timestampEpochMillis = at("2027-01-03T09:00:00").toEpochMilli(),
                eventType = "completed",
            ))
        }
        sync()
        assertEquals(at("2027-01-06T08:00:00").toEpochMilli(), entry("routine:plants:2027-01-06")!!["dtstart"])
    }

    @Test fun ourEntriesNeverCountAsBusy() {
        calendarOn()
        put(task("a", "2027-01-04T20:00:00", 1))
        sync()
        PhoneCalendar.setOn(context, true)
        val to = now.plus(Duration.ofDays(3))
        fun titles() = PhoneCalendar.events(context, now, to, zone).map { it.title }
        assertTrue(entries.isNotEmpty())
        assertEquals(listOf("Theirs", "Theirs"), titles())
        assertEquals(1, PhoneCalendar.busy(context, now, to).size)
        val today = PhoneCalendar.addToday(context, NextTasksState(emptyList()), now).events.map { it.title }
        assertFalse(today.any { it.startsWith("A") })
        assertTrue(PhoneCalendar.addToRules(context, emptyList(), now.atZone(zone).toLocalDate())
            .none { it.getString("title").startsWith("A") })
        assertTrue(SnapshotExport.events(context, now.atZone(zone).toLocalDate()).none { it.title.startsWith("A") })
        // Ours is at 20:00 today, which would take the evening if it counted.
        assertTrue(PhoneCalendar.gymEvenings(context, now.atZone(zone).toLocalDate()).isEmpty())
        assertEquals(listOf(personal, lookalike), PhoneCalendar.calendars(context).map { it.id })
    }

    @Test fun theWatchIgnoresOurOwnWrites() {
        PhoneCalendar.setOn(context, true)
        val soon = Instant.now().plus(Duration.ofDays(2)).toEpochMilli()
        fun other(title: String) = fake.add("events", "calendar_id" to personal, "title" to title,
            "dtstart" to soon, "dtend" to soon + 3_600_000)
        other("Lunch")
        assertTrue(CalendarWatch.changed(context))
        assertFalse(CalendarWatch.changed(context))
        val ours = fake.add("calendars", "account_name" to "LifeOps", "account_type" to "LOCAL")
        fake.add("events", "calendar_id" to ours, "title" to "A", "dtstart" to soon, "dtend" to soon + 1_800_000)
        assertFalse(CalendarWatch.changed(context))
        other("Dentist")
        assertTrue(CalendarWatch.changed(context))
    }

    private fun check(at: Instant = now) = runBlocking {
        DeadlineReminders.check(context, db.ownedTaskDao().getAll(), at, workHours(Duration.ofHours(3), null), zone)
    }

    @Test fun staleNotificationsAreTakenDown() {
        put(task("done", "2027-01-04T22:00:00"), task("gone", "2027-01-04T22:00:00"),
            task("moved", "2027-01-04T22:00:00"), task("late", "2027-01-04T22:00:00"))
        check()
        val all = setOf("deadline:done", "deadline:gone", "deadline:moved", "deadline:late")
        assertEquals(all, shown)
        sync()
        assertEquals("still true, still there", all, shown)

        put(task("done", "2027-01-04T22:00:00").copy(completed = true), task("moved", "2027-01-20T22:00:00"))
        runBlocking { db.ownedTaskDao().deleteById("gone") }
        sync()
        assertEquals(setOf("deadline:late"), shown)
        sync(at("2027-01-04T22:00:00"))
        assertEquals(emptySet<String>(), shown)
    }

    @Test fun oneNotificationPerTaskAndAnEasedOneGoes() {
        put(task("a", "2027-01-05T18:00:00", 7))
        check()
        assertEquals(1, manager.activeNotifications.size)
        put(task("a", "2027-01-05T18:00:00", 4))
        check()
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test fun routineNotificationsGoOnceSettled() {
        Reminders.postOnce(context, "routine:gym", "1", "Gym", "Gym is due.")
        Reminders.postOnce(context, "routine:deleted", "1", "Old", "Old is due.")
        Reminders.postOnce(context, "routine:laundry", "1", "Laundry", "Laundry is due.")
        runBlocking {
            db.historyEventDao().insert(com.lifeops.briefing.data.HistoryEventEntity(
                domain = "gym", timestampEpochMillis = now.toEpochMilli(), eventType = "completed",
            ))
        }
        sync()
        assertFalse("routine:gym" in shown)
        assertFalse("routine:deleted" in shown)
    }

    @Test fun switchingNotificationsOffLeavesTimerAndPomodoro() = runBlocking {
        val repository = OwnedTaskRepository(db)
        val task = repository.create("Essay", 3_600_000, 0)
        TaskTimers.start(context, task.id, 1_000)
        TimerNotice.sync(context, db.ownedTaskDao())
        Reminders.postOnce(context, "deadline:x", "1", "X", "x")
        postRuleNotification(context, "rule", "Rule", "r")
        ReminderSettings.setNotify(context, false)
        assertEquals(setOf(task.id), shown)

        assertFalse(Reminders.postOnce(context, "deadline:y", "1", "Y", "y"))
        assertFalse(postRuleNotification(context, "rule", "Rule", "r"))
        Pomodoro.save(context, PomodoroSettings(on = true))
        Pomodoro.started(context, repository, task.id, 1_000)
        Pomodoro.end(context, repository, 1_000 + 25 * 60_000L)
        sync()
        assertTrue(Pomodoro.KEY in shown)

        // Deleted elsewhere: its break goes too.
        db.ownedTaskDao().deleteById(task.id)
        sync()
        assertNull(Pomodoro.current(context))
        assertFalse(Pomodoro.KEY in shown)
    }

    @Test fun aRunningTimerStaysWhateverElseIsCleared() = runBlocking {
        val task = OwnedTaskRepository(db).create("Essay", 3_600_000, 0)
        TaskTimers.start(context, task.id, 1_000)
        TimerNotice.sync(context, db.ownedTaskDao())
        ReminderSettings.setNotify(context, false)
        sync()
        assertEquals(setOf(task.id), shown)
    }

    /** Done on the computer, or imported as done: nothing keeps running for it. */
    @Test fun aTaskThatArrivesDoneStopsItsTimer() = runBlocking {
        val task = OwnedTaskRepository(db).create("Essay", 3_600_000, 0)
        Pomodoro.save(context, PomodoroSettings(on = true))
        TaskTimers.start(context, task.id, System.currentTimeMillis() - 120_000)
        Pomodoro.started(context, OwnedTaskRepository(db), task.id, System.currentTimeMillis() - 120_000)
        TimerNotice.sync(context, db.ownedTaskDao())
        db.ownedTaskDao().update(task.copy(completed = true))
        sync()
        assertTrue(TaskTimers.all(context).isEmpty())
        assertNull(Pomodoro.current(context))
        assertFalse(task.id in shown)
        assertTrue(db.ownedTaskDao().getById(task.id)!!.spentDurationMillis in 120_000L..180_000L)
    }

    /** Taps on the phone and changes from the computer both end in one of these two. */
    @Test fun everyChangePathBringsRemindersInStep() {
        val root = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
        fun source(name: String) = File(root, "com/lifeops/briefing/$name.kt").readText()
        assertTrue("ReminderOutputs.sync" in source("LocalTasksRefresh"))
        assertTrue("ReminderOutputs.sync" in source("DeadlineReminders"))
        assertTrue("localTasksChanged" in source("TaskSync"))
        assertTrue("DeadlineReminders.checkFromConfig" in source("SyncPush"))
        assertTrue("LifeOpsCalendar.nextExpiry" in source("WakeAlarms"))
    }
}
