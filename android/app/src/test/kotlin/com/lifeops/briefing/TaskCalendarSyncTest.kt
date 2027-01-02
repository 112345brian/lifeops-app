package com.lifeops.briefing

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.room.Room
import com.lifeops.briefing.calendar.DEFAULT_CALENDAR_KEY
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.calendar.NO_CALENDAR
import com.lifeops.briefing.calendar.ONE_BLOCK_KEY
import com.lifeops.briefing.calendar.StandingPlan
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.scheduling.TimeSpan
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TaskCalendarSyncTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: LifeOpsDatabase
    private val zone = ZoneOffset.UTC
    private val now = Instant.now().truncatedTo(ChronoUnit.HOURS)
    private val start = now.plusSeconds(3600)

    /** Two calendars, and events kept as they are written. */
    class Fake : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null

        private fun cursor(columns: Array<out String>, rows: List<Map<String, Any?>>) =
            MatrixCursor(columns).apply { rows.forEach { row -> addRow(columns.map { row[it] }) } }

        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor {
            val columns = p!!
            return when {
                uri.path!!.startsWith("/calendars") -> cursor(columns, listOf(1L to "Work", 2L to "Home").map { (id, name) ->
                    mapOf(Calendars._ID to id, Calendars.CALENDAR_DISPLAY_NAME to name, Calendars.ACCOUNT_NAME to "me@x.com",
                        Calendars.ACCOUNT_TYPE to "com.google", Calendars.OWNER_ACCOUNT to "$name@group",
                        Calendars.CALENDAR_ACCESS_LEVEL to Calendars.CAL_ACCESS_OWNER, Calendars.CALENDAR_COLOR to 0)
                })
                uri.path!!.startsWith("/instances") -> cursor(columns, events.map { (id, v) ->
                    mapOf(Instances.TITLE to v[Events.TITLE], Instances.BEGIN to v[Events.DTSTART], Instances.END to v[Events.DTEND],
                        Instances.ALL_DAY to 0, Instances.AVAILABILITY to 0, Instances.SELF_ATTENDEE_STATUS to 0,
                        Instances.CALENDAR_ID to v[Events.CALENDAR_ID], Instances.EVENT_ID to id,
                        Instances.CALENDAR_ACCESS_LEVEL to 700, Events.DESCRIPTION to v[Events.DESCRIPTION])
                })
                else -> cursor(columns, events.filter { (_, v) ->
                    s?.contains(Events.DESCRIPTION) != true || "[lifeops-sync " in (v[Events.DESCRIPTION] as String?).orEmpty()
                }.map { (id, v) -> v + (Events._ID to id) })
            }
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = next++
            events[id] = values!!.valueSet().associate { it.key to it.value }
            writes++
            return ContentUris.withAppendedId(uri, id)
        }

        override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int {
            val id = ContentUris.parseId(uri)
            events[id] = events.getValue(id) + values!!.valueSet().associate { it.key to it.value }
            writes++
            return 1
        }

        override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int {
            writes++
            return if (events.remove(ContentUris.parseId(uri)) != null) 1 else 0
        }

        companion object {
            val events = linkedMapOf<Long, Map<String, Any?>>()
            var next = 1L
            var writes = 0
        }
    }

    private val mine get() = Fake.events.filterKeys { it != 500L }.values.toList()
    private val theirs = mapOf<String, Any?>(
        Events.CALENDAR_ID to 1L, Events.TITLE to "Dentist", Events.DTSTART to now.plusSeconds(86_400).toEpochMilli(),
        Events.DTEND to now.plusSeconds(90_000).toEpochMilli(), Events.DESCRIPTION to "bring card",
    )

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        Robolectric.setupContentProvider(Fake::class.java, CalendarContract.AUTHORITY)
        Fake.events.clear()
        Fake.events[500L] = theirs
        Fake.next = 1
        Fake.writes = 0
        PhoneCalendar.setOn(context, true)
        StandingPlan.shared.recalculate()
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private val task = OwnedTaskEntity(
        id = "local:1", title = "Write report", estimatedDurationMillis = 3_600_000, earliestStartEpochMillis = 0,
        pinnedBlocksJson = encodePins(listOf(TimeSpan(start, start.plusSeconds(3600)))),
    )

    private fun ref(id: Long) = PhoneCalendar.copyCalendars(context)!!.single { it.id == id }.ref

    private fun sync(vararg tasks: OwnedTaskEntity) = runBlocking { TaskCalendarSync.sync(context, db, tasks.toList(), now, zone) }

    private fun choose(ref: String) = runBlocking { TaskCalendarSync.choose(db, DEFAULT_CALENDAR_KEY, ref) }

    @Test
    fun `nothing is written until a calendar is chosen`() {
        sync(task)
        assertEquals(0, Fake.writes)
    }

    @Test
    fun `a task is written once, follows its calendar and leaves with completion`() {
        choose(ref(1))
        sync(task)
        assertEquals(listOf<Any?>("Write report"), mine.map { it[Events.TITLE] })
        assertEquals(start.toEpochMilli(), mine.single()[Events.DTSTART])
        val written = Fake.writes
        sync(task)
        assertEquals(written, Fake.writes)

        choose(ref(2))
        sync(task)
        assertEquals(listOf<Any?>(2L), mine.map { it[Events.CALENDAR_ID] })

        sync(task.copy(syncCalendar = ref(1)))
        assertEquals(listOf<Any?>(1L), mine.map { it[Events.CALENDAR_ID] })
        sync(task.copy(syncCalendar = NO_CALENDAR))
        assertEquals(emptyList<Any>(), mine)

        sync(task)
        sync(task.copy(completed = true))
        assertEquals(emptyList<Any>(), mine)
        sync(task)
        sync()
        assertEquals(emptyList<Any>(), mine)
        assertEquals(theirs, Fake.events[500L])
    }

    @Test
    fun `one block at a time books one planned block, every fixed time, and rolls on`() {
        choose(ref(1))
        runBlocking { TaskCalendarSync.choose(db, ONE_BLOCK_KEY, "true") }
        val planned = listOf("b", "c").map {
            task.copy(id = "local:$it", title = it, pinnedBlocksJson = "[]")
        }
        val all = arrayOf(task, *planned.toTypedArray())
        sync(*all)
        assertEquals(2, mine.size)
        val booked = mine.single { it[Events.TITLE] != task.title }
        val end = booked[Events.DTEND] as Long
        assertEquals(Instant.ofEpochMilli(end), TaskCalendarSync.nextRoll(context))
        assertEquals(Instant.ofEpochMilli(end), wakeAt(now.plusSeconds(90L * 86_400), TaskCalendarSync.nextRoll(context), now))

        runBlocking { TaskCalendarSync.sync(context, db, all.toList(), Instant.ofEpochMilli(end), zone) }
        val ahead = mine.filter { it[Events.TITLE] != task.title && it[Events.DTEND] as Long > end }
        assertEquals(1, ahead.size)
        assertEquals(true, booked in mine)

        runBlocking { TaskCalendarSync.choose(db, ONE_BLOCK_KEY, "") }
        sync(*all)
        assertEquals(setOf(task.title, "b", "c"), mine.mapTo(mutableSetOf()) { it[Events.TITLE] })
        assertEquals(null, TaskCalendarSync.nextRoll(context))
    }

    @Test
    fun `our copies are not busy time or events, the user's are`() {
        choose(ref(1))
        sync(task)
        assertEquals(1, mine.size)
        val seen = PhoneCalendar.occurrences(context, now.minusSeconds(3600), now.plusSeconds(200_000), zone)
        assertEquals(listOf("Dentist"), seen.map { it.title })
    }
}
