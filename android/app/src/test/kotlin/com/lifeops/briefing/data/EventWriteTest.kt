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
import android.provider.CalendarContract.Instances
import com.lifeops.briefing.EventInbox
import com.lifeops.briefing.calendar.NewEvent
import com.lifeops.briefing.calendar.Repeat
import com.lifeops.briefing.calendar.allDaySpan
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.sync.EventRequest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** Adding events, against a stand-in for the calendar provider; no real calendar is touched. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EventWriteTest {
    private val context = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.systemDefault()
    private val from = Instant.parse("2026-12-28T15:00:00Z")
    private val span = TimeSpan(from, from.plusSeconds(3600))

    class Fake : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
            val rows = if (uri.path.orEmpty().startsWith("/calendars")) listOf(
                mapOf(Calendars._ID to 1L, Calendars.CALENDAR_DISPLAY_NAME to "Home", Calendars.ACCOUNT_NAME to "me",
                    Calendars.CALENDAR_ACCESS_LEVEL to Calendars.CAL_ACCESS_OWNER, Calendars.CALENDAR_COLOR to 0),
            ) else events
            return MatrixCursor(projection!!).also { cursor ->
                rows.forEach { row -> cursor.addRow(projection.map { row[it] }) }
            }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            added += ContentValues(values!!)
            return Uri.withAppendedPath(uri, "${40 + added.size}")
        }
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = error("nothing is deleted")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int =
            error("nothing is updated")

        companion object {
            val added = mutableListOf<ContentValues>()
            var events: List<Map<String, Any?>> = emptyList()
        }
    }

    @Before
    fun setUp() {
        Robolectric.setupContentProvider(Fake::class.java, CalendarContract.AUTHORITY)
        Fake.added.clear()
        Fake.events = emptyList()
        listOf("phone_calendar", "event_notes", "event_requests").forEach {
            context.getSharedPreferences(it, 0).edit().clear().commit()
        }
        shadowOf(context).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        PhoneCalendar.setOn(context, true)
    }

    private fun row(event: Long, syncId: String? = null) = mapOf(
        Instances.TITLE to "Dentist", Instances.BEGIN to span.start.toEpochMilli(), Instances.END to span.end.toEpochMilli(),
        Instances.ALL_DAY to 0, Instances.AVAILABILITY to 0, Instances.SELF_ATTENDEE_STATUS to 0,
        Instances.CALENDAR_ID to 1L, Instances.EVENT_ID to event, Events._SYNC_ID to syncId,
        Events.EVENT_LOCATION to "Main St",
    )

    private fun read() = PhoneCalendar.events(context, from.minusSeconds(86_400), from.plusSeconds(86_400)).single()

    @Test
    fun `a single event is written with its place, and its travel is kept beside it`() {
        assertTrue(PhoneCalendar.add(context, 1, NewEvent("Dentist", span, location = "Main St", travelBefore = 30, travelAfter = 10)))
        val values = Fake.added.single()
        assertEquals("Main St", values.getAsString(Events.EVENT_LOCATION))
        assertEquals(span.end.toEpochMilli(), values.getAsLong(Events.DTEND).toLong())
        assertNull(values.get(Events.RRULE))
        Fake.events = listOf(row(41))
        assertEquals(30 to 10, read().travelBefore to read().travelAfter)
        assertEquals("Main St", read().location)
        assertEquals(1, PhoneCalendar.busy(context, from.minusSeconds(3600), from.plusSeconds(7200)).size)
        assertEquals(from.minusSeconds(1800), read().taken.start)
    }

    @Test
    fun `travel noted before the first sync follows the event to its sync id`() {
        PhoneCalendar.add(context, 1, NewEvent("Dentist", span, travelBefore = 30))
        Fake.events = listOf(row(41, "abc"))
        assertEquals(30, read().travelBefore)
        // The row may change after a resync; the sync id does not.
        Fake.events = listOf(row(99, "abc"))
        assertEquals(30, read().travelBefore)
    }

    @Test
    fun `a repeating event has a rule and a length, not an end`() {
        PhoneCalendar.add(context, 1, NewEvent("Class", span, repeat = Repeat.WEEKLY))
        val values = Fake.added.single()
        assertEquals("FREQ=WEEKLY", values.getAsString(Events.RRULE))
        assertEquals("PT3600S", values.getAsString(Events.DURATION))
        assertNull(values.get(Events.DTEND))
    }

    @Test
    fun `an all-day event is written on UTC midnights and can be free`() {
        val days = allDaySpan(LocalDate.parse("2026-12-28"), 2, zone)
        PhoneCalendar.add(context, 1, NewEvent("Trip", days, allDay = true, busy = false, travelBefore = 30))
        val values = Fake.added.single()
        assertEquals("UTC", values.getAsString(Events.EVENT_TIMEZONE))
        assertEquals(Instant.parse("2026-12-28T00:00:00Z").toEpochMilli(), values.getAsLong(Events.DTSTART).toLong())
        assertEquals(Instant.parse("2026-12-30T00:00:00Z").toEpochMilli(), values.getAsLong(Events.DTEND).toLong())
        assertEquals(Events.AVAILABILITY_FREE, values.getAsInteger(Events.AVAILABILITY).toInt())
        PhoneCalendar.add(context, 1, NewEvent("Holiday", days, allDay = true, repeat = Repeat.YEARLY))
        assertEquals("P2D", Fake.added.last().getAsString(Events.DURATION))
    }

    private fun request(calendar: Long = 1) = EventRequest.add(calendar, NewEvent("Dentist", span), at = 1)

    @Test
    fun `the computer's request is done once, however often it arrives`() {
        val asked = request()
        assertTrue(EventInbox(context).take(listOf(asked)))
        assertFalse(EventInbox(context).take(listOf(asked)))
        assertEquals(1, Fake.added.size)
    }

    @Test
    fun `a request waits for the permission`() {
        shadowOf(context).denyPermissions(Manifest.permission.WRITE_CALENDAR)
        assertFalse(EventInbox(context).take(listOf(request())))
        assertTrue(Fake.added.isEmpty())
        shadowOf(context).grantPermissions(Manifest.permission.WRITE_CALENDAR)
        assertTrue(EventInbox(context).take(emptyList()))
        assertEquals(1, Fake.added.size)
    }

    @Test
    fun `a calendar that cannot be written is never tried again`() {
        assertFalse(EventInbox(context).take(listOf(request(calendar = 8))))
        assertFalse(EventInbox(context).take(emptyList()))
        assertTrue(Fake.added.isEmpty())
    }

    @Test
    fun `the computer can set the travel of an event, without writing the calendar`() {
        Fake.events = listOf(row(5, "abc"))
        assertTrue(EventInbox(context).take(listOf(EventRequest.travel("Dentist", span, 20, 0, at = 1))))
        assertEquals(20, read().travelBefore)
        assertTrue(Fake.added.isEmpty())
    }
}
