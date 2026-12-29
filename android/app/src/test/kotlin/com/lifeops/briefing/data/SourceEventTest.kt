package com.lifeops.briefing.data

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import com.lifeops.briefing.EventInbox
import com.lifeops.briefing.calendar.NewEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.sync.EventRequest
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** An outside source's events, against a stand-in for the calendar; no real calendar is touched. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SourceEventTest {
    private val context = RuntimeEnvironment.getApplication()
    private val from = Instant.parse("2027-01-04T15:00:00Z")
    private var sent = 0L

    class Fake : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
            val found: List<Map<String, Any?>> = if (uri.path.orEmpty().startsWith("/calendars")) listOf(
                mapOf(Calendars._ID to 1L, Calendars.CALENDAR_DISPLAY_NAME to "Home", Calendars.ACCOUNT_NAME to "me",
                    Calendars.CALENDAR_ACCESS_LEVEL to Calendars.CAL_ACCESS_OWNER, Calendars.CALENDAR_COLOR to 0),
            ) else listOfNotNull(uri.lastPathSegment?.toLongOrNull()?.let(rows::get))
            return MatrixCursor(projection!!).also { cursor ->
                found.forEach { row -> cursor.addRow(projection.map { row[it] }) }
            }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = ++last
            rows[id] = values!!.valueSet().associate { it.key to it.value }.toMutableMap()
            return Uri.withAppendedPath(uri, "$id")
        }
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int =
            if (rows.remove(uri.lastPathSegment!!.toLong()) != null) 1 else 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            val row = rows[uri.lastPathSegment!!.toLong()] ?: return 0
            values!!.valueSet().forEach { row[it.key] = it.value }
            return 1
        }

        companion object {
            val rows = mutableMapOf<Long, MutableMap<String, Any?>>()
            var last = 0L
        }
    }

    @Before
    fun setUp() {
        Robolectric.setupContentProvider(Fake::class.java, CalendarContract.AUTHORITY)
        Fake.rows.clear()
        Fake.last = 0
        listOf("phone_calendar", "event_notes", "event_requests", "source_events").forEach {
            context.getSharedPreferences(it, 0).edit().clear().commit()
        }
        shadowOf(context).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        PhoneCalendar.setOn(context, true)
    }

    private fun send(title: String, location: String = "", remove: Boolean = false) {
        sent++
        val event = NewEvent(title, TimeSpan(from, from.plusSeconds(3600)), location = location)
        EventInbox(context).take(listOf(EventRequest.add(1, event, sent).copy(key = "canvas/a", remove = remove)))
    }

    private fun only() = Fake.rows.values.single()

    @Test
    fun oneKeyIsOneEventAndTheUsersChangesStay() {
        send("Lecture", "Room 1")
        send("Lecture", "Room 1")
        assertEquals("Room 1", only()[Events.EVENT_LOCATION])
        only()[Events.TITLE] = "My title"
        send("Lecture moved", "Room 2")
        assertEquals("My title", only()[Events.TITLE])
        assertEquals("Room 2", only()[Events.EVENT_LOCATION])
    }

    @Test
    fun whatTheUserDeletedIsNotMadeAgain() {
        send("Lecture")
        Fake.rows.clear()
        send("Lecture", "Room 2")
        send("Lecture", remove = true)
        send("Lecture")
        assertTrue(Fake.rows.isEmpty())
    }

    @Test
    fun aRemovedEventGoesAndMayBeOfferedAgain() {
        send("Lecture")
        send("Lecture", remove = true)
        assertTrue(Fake.rows.isEmpty())
        send("Lecture")
        assertEquals("Lecture", only()[Events.TITLE])
    }
}
