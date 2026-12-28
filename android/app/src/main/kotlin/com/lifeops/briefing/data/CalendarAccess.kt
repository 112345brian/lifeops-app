package com.lifeops.briefing.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.util.Log
import com.lifeops.briefing.LifeOpsCalendar
import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.calendarEvent
import java.time.Instant
import java.time.ZoneId

/**
 * The phone's calendars for the Calendar tab. Reading follows [PhoneCalendar]'s
 * choices. [move] and [add] change the user's real calendar: they are only
 * called after the user confirms in the UI.
 */
object CalendarAccess {
    private const val TAG = "CalendarAccess"
    private const val DAY_MILLIS = 86_400_000L

    fun calendars(context: Context): List<CalCalendar> {
        if (!PhoneCalendar.hasPermission(context)) return emptyList()
        val skip = PhoneCalendar.excluded(context) + runCatching { LifeOpsCalendar.ids(context) }.getOrDefault(emptySet())
        return try {
            context.contentResolver.query(
                Calendars.CONTENT_URI,
                arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CALENDAR_COLOR),
                "${Calendars.VISIBLE} = 1", null, Calendars.CALENDAR_DISPLAY_NAME,
            )?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        if (c.getLong(0) in skip) continue
                        add(CalCalendar(c.getLong(0), c.getString(1).orEmpty(),
                            c.getInt(2) >= Calendars.CAL_ACCESS_CONTRIBUTOR, c.getInt(3) or 0xFF000000.toInt()))
                    }
                }
            }.orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "could not list calendars", e)
            emptyList()
        }
    }

    /** Every occurrence touching [from]..[to]. An event's id is its row in Events, then when it begins. */
    fun events(context: Context, from: Instant, to: Instant, zone: ZoneId = ZoneId.systemDefault()): List<CalEvent> {
        if (!PhoneCalendar.isOn(context) || !PhoneCalendar.hasPermission(context)) return emptyList()
        val skip = PhoneCalendar.excluded(context) + runCatching { LifeOpsCalendar.ids(context) }.getOrDefault(emptySet())
        val uri = Instances.CONTENT_URI.buildUpon().let {
            ContentUris.appendId(it, from.toEpochMilli() - DAY_MILLIS)
            ContentUris.appendId(it, to.toEpochMilli() + DAY_MILLIS)
            it.build()
        }
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(
                    Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.AVAILABILITY,
                    Instances.SELF_ATTENDEE_STATUS, Instances.STATUS, Instances.CALENDAR_ID, Instances.EVENT_ID,
                    Instances.DISPLAY_COLOR, Instances.CALENDAR_ACCESS_LEVEL, Instances.RRULE, Events.IS_ORGANIZER,
                ),
                "${Instances.VISIBLE} = 1", null, Instances.BEGIN,
            )?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val calendarId = c.getLong(7)
                        if (calendarId in skip || c.isNull(1) || c.isNull(2)) continue
                        val allDay = c.getInt(3) == 1
                        val read = calendarEvent(
                            c.getString(0)?.takeIf { it.isNotBlank() } ?: "Busy",
                            c.getLong(1), c.getLong(2), allDay, c.getInt(4), c.getInt(5),
                            if (c.isNull(6)) -1 else c.getInt(6), zone,
                        ) ?: continue
                        // Someone else's invitation is not ours to move; nor is an all-day event.
                        val mine = c.isNull(12) || c.getInt(12) != 0
                        add(CalEvent(
                            id = "${c.getLong(8)}@${c.getLong(1)}", calendarId = calendarId, title = read.title,
                            span = read.span, allDay = read.allDay, busy = read.busy,
                            colour = if (c.isNull(9)) null else c.getInt(9) or 0xFF000000.toInt(),
                            editable = !allDay && mine && c.getInt(10) >= Calendars.CAL_ACCESS_CONTRIBUTOR,
                            repeats = !c.getString(11).isNullOrBlank(),
                        ))
                    }
                }.filter { it.span.end > from && it.span.start < to }
            }.orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "could not read events", e)
            emptyList()
        }
    }

    /** The Events row and the time the occurrence begins. */
    private fun parts(event: CalEvent): Pair<Long, Long> =
        event.id.substringBefore('@').toLong() to event.id.substringAfter('@').toLong()

    /**
     * Gives [event] the time [to]. A repeating event gets an exception for this
     * occurrence; the series is not touched. False if the calendar refused.
     */
    fun move(context: Context, event: CalEvent, to: TimeSpan): Boolean = write("move an event") {
        val (row, begin) = parts(event)
        val values = ContentValues().apply {
            put(Events.DTSTART, to.start.toEpochMilli())
            put(Events.DTEND, to.end.toEpochMilli())
        }
        if (event.repeats) {
            values.put(Events.ORIGINAL_INSTANCE_TIME, begin)
            context.contentResolver.insert(ContentUris.withAppendedId(Events.CONTENT_EXCEPTION_URI, row), values) != null
        } else {
            context.contentResolver.update(ContentUris.withAppendedId(Events.CONTENT_URI, row), values, null, null) > 0
        }
    }

    fun add(context: Context, calendarId: Long, title: String, span: TimeSpan): Boolean = write("add an event") {
        val values = ContentValues().apply {
            put(Events.CALENDAR_ID, calendarId)
            put(Events.TITLE, title)
            put(Events.DTSTART, span.start.toEpochMilli())
            put(Events.DTEND, span.end.toEpochMilli())
            put(Events.EVENT_TIMEZONE, ZoneId.systemDefault().id)
        }
        context.contentResolver.insert(Events.CONTENT_URI, values) != null
    }

    fun viewUri(event: CalEvent) = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, parts(event).first)

    private fun write(what: String, block: () -> Boolean): Boolean = try {
        block()
    } catch (e: Exception) {
        // Permission taken back, or the provider refused the change.
        Log.w(TAG, "could not $what", e)
        false
    }
}
