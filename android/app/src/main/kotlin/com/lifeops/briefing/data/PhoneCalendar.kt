package com.lifeops.briefing.data

import com.lifeops.briefing.tags.allTags
import com.lifeops.briefing.tags.tagPriority
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.CopyMarker
import com.lifeops.briefing.calendar.FoundEntry
import com.lifeops.briefing.calendar.calendarHash
import com.lifeops.briefing.calendar.calendarRef
import com.lifeops.briefing.calendar.ownedEntries
import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.calendar.NewEvent
import android.provider.CalendarContract.Events
import android.provider.CalendarContract
import android.database.Cursor
import android.content.ContentValues
import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Instances
import android.util.Log
import androidx.core.content.ContextCompat
import com.lifeops.briefing.LifeOpsCalendar
import com.lifeops.briefing.data.NotableEvent
import com.lifeops.briefing.scheduling.mergeCalendar
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.busyEvenings
import com.lifeops.briefing.scheduling.busySpans
import com.lifeops.briefing.scheduling.calendarEvent
import com.lifeops.briefing.scheduling.mergeTodayEvents
import com.lifeops.briefing.scheduling.ruleCalendarEvents
import com.lifeops.briefing.scheduling.todayEvents
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

data class DeviceCalendar(val id: Long, val name: String, val account: String)

/** A calendar as task copies see it; [hash] names it on any phone. */
data class CopyCalendar(val id: Long, val name: String, val account: String, val hash: String, val writable: Boolean) {
    val ref: String get() = calendarRef(hash, name)
}

/**
 * The one reader of the phone's calendars. Events are empty unless the user
 * turned the calendar on and the permission is still granted. [move], [add] and [delete]
 * change the user's real calendar: they are only called after the user
 * confirms in the UI.
 */
object PhoneCalendar {
    private const val TAG = "PhoneCalendar"

    /** Bumped when the calendar changes, so an open widget reads it again. */
    val revision = MutableStateFlow(0)

    private fun prefs(context: Context) = context.getSharedPreferences("phone_calendar", Context.MODE_PRIVATE)

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun isOn(context: Context): Boolean = prefs(context).getBoolean("on", false)

    fun setOn(context: Context, on: Boolean) = prefs(context).edit().putBoolean("on", on).apply()

    /** How many days after today "Coming up" covers. */
    fun comingUpDays(context: Context): Int =
        prefs(context).getInt("comingUpDays", com.lifeops.briefing.scheduling.COMING_UP_DAYS)

    fun setComingUpDays(context: Context, days: Int) = prefs(context).edit().putInt("comingUpDays", days).apply()

    /** Calendars the user unticked; a calendar added later counts. */
    fun excluded(context: Context): Set<Long> =
        prefs(context).getStringSet("excluded", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()

    fun setCounted(context: Context, id: Long, counted: Boolean) {
        val next = if (counted) excluded(context) - id else excluded(context) + id
        prefs(context).edit().putStringSet("excluded", next.map { it.toString() }.toSet()).apply()
    }

    /** Every visible calendar but the app's own, the ticked and the unticked. */
    fun calendars(context: Context): List<DeviceCalendar> = query(context) { id, c ->
        DeviceCalendar(id, c.getString(1).orEmpty(), c.getString(2).orEmpty())
    }

    /** The calendars the Calendar tab draws and may add to. */
    fun counted(context: Context): List<CalCalendar> {
        val excluded = excluded(context)
        return query(context) { id, c ->
            CalCalendar(id, c.getString(1).orEmpty(), c.getInt(3) >= Calendars.CAL_ACCESS_CONTRIBUTOR,
                c.getInt(4) or 0xFF000000.toInt())
        }.filterNot { it.id in excluded }
    }

    /** Every calendar but the app's own, hidden ones too, for copying tasks
     * into. Null when the phone cannot say, which is not the same as none. */
    fun copyCalendars(context: Context): List<CopyCalendar>? {
        if (!hasPermission(context)) return null
        return try {
            context.contentResolver.query(
                Calendars.CONTENT_URI,
                arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME,
                    Calendars.ACCOUNT_TYPE, Calendars.OWNER_ACCOUNT, Calendars.CALENDAR_ACCESS_LEVEL),
                null, null, Calendars.CALENDAR_DISPLAY_NAME,
            )?.use { c ->
                val own = own(context)
                buildList {
                    while (c.moveToNext()) {
                        if (c.getLong(0) in own) continue
                        val name = c.getString(1).orEmpty()
                        val hash = calendarHash(c.getString(3).orEmpty(), c.getString(2).orEmpty(),
                            c.getString(4)?.takeIf { it.isNotBlank() } ?: name)
                        add(CopyCalendar(c.getLong(0), name, c.getString(2).orEmpty(), hash,
                            c.getInt(5) >= Calendars.CAL_ACCESS_CONTRIBUTOR))
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not list calendars", e)
            null
        }
    }

    /** Whose copies are ours, as [com.lifeops.briefing.TaskCalendarSync] last saw it. */
    fun setCopyOwner(context: Context, owner: String) = prefs(context).edit().putString("copy_owner", owner).apply()

    /** Which of the events [read] from Instances are our own copies of tasks. */
    private fun copies(context: Context, read: List<FoundEntry>): Set<Long> {
        val owner = prefs(context).getString("copy_owner", null) ?: return emptySet()
        val marked = read.filter { CopyMarker.TAG in it.description.orEmpty() }.distinctBy { it.id }
        if (marked.isEmpty()) return emptySet()
        val calendars = copyCalendars(context).orEmpty().associate { it.id to it.hash }
        return ownedEntries(marked, calendars, owner, emptySet()).mapTo(mutableSetOf()) { it.entry.id }
    }

    private fun <T> query(context: Context, row: (Long, Cursor) -> T): List<T> {
        if (!hasPermission(context)) return emptyList()
        return try {
            context.contentResolver.query(
                Calendars.CONTENT_URI,
                arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME,
                    Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CALENDAR_COLOR),
                "${Calendars.VISIBLE} = 1", null, Calendars.CALENDAR_DISPLAY_NAME,
            )?.use { c ->
                val own = own(context)
                buildList {
                    while (c.moveToNext()) if (c.getLong(0) !in own) add(row(c.getLong(0), c))
                }
            }.orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "could not list calendars", e)
            emptyList()
        }
    }

    private fun own(context: Context): Set<Long> = runCatching { LifeOpsCalendar.ids(context) }.getOrDefault(emptySet())

    /** Whether events may be added: the calendar is on and both permissions are granted. */
    fun canWrite(context: Context): Boolean = isOn(context) && hasPermission(context) &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Every occurrence, recurring ones expanded by the system, touching [from]..[to].
     * An event's id is its row in Events, then when it begins. */
    fun occurrences(context: Context, from: Instant, to: Instant, zone: ZoneId = ZoneId.systemDefault()): List<CalEvent> {
        if (!isOn(context) || !hasPermission(context)) return emptyList()
        // Our own reminders are not busy time.
        val skip = excluded(context) + own(context)
        // All-day rows sit on UTC midnights, so ask a day wide and trim below.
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
                    Events.EVENT_LOCATION, Events._SYNC_ID, Events.ORIGINAL_SYNC_ID, Events.ORIGINAL_ID,
                    Events.DESCRIPTION,
                ),
                "${Instances.VISIBLE} = 1", null, Instances.BEGIN,
            )?.use { c ->
                // Our copies of tasks are the tasks themselves, not more to do.
                val marked = mutableListOf<FoundEntry>()
                while (c.moveToNext()) {
                    val description = c.getString(17) ?: continue
                    if (CopyMarker.TAG !in description || c.isNull(1) || c.isNull(2)) continue
                    marked += FoundEntry(c.getLong(8), c.getLong(7), c.getString(0).orEmpty(), c.getLong(1), c.getLong(2),
                        c.getString(13).orEmpty(), description, !c.getString(11).isNullOrBlank())
                }
                val copies = copies(context, marked)
                c.moveToPosition(-1)
                buildList {
                    while (c.moveToNext()) {
                        if (c.getLong(8) in copies) continue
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
                        // A changed occurrence is a row of its own; its notes are the series'.
                        val row = c.getString(16)?.toLongOrNull() ?: c.getLong(8)
                        val syncId = c.getString(15)?.takeIf { it.isNotEmpty() } ?: c.getString(14)?.takeIf { it.isNotEmpty() }
                        val noteKey = syncId?.let(EventNotes::syncKey) ?: EventNotes.rowKey(row)
                        val travel = EventNotes.travel(context, noteKey, row)
                        add(CalEvent(
                            id = "${c.getLong(8)}@${c.getLong(1)}", calendarId = calendarId, title = read.title,
                            span = read.span, allDay = read.allDay, busy = read.busy,
                            colour = if (c.isNull(9)) null else c.getInt(9) or 0xFF000000.toInt(),
                            editable = !allDay && mine && c.getInt(10) >= Calendars.CAL_ACCESS_CONTRIBUTOR,
                            repeats = !c.getString(11).isNullOrBlank(),
                            travelBefore = travel.before, travelAfter = travel.after,
                            location = c.getString(13)?.takeIf { it.isNotBlank() },
                            noteKey = noteKey,
                            tags = EventNotes.tags(context, noteKey, row),
                        ))
                    }
                }.filter { it.span.end > from && it.span.start < to }
            }.orEmpty()
        } catch (e: Exception) {
            // Revoked mid-read, or no calendar provider: behave as if off.
            Log.w(TAG, "could not read events", e)
            emptyList()
        }
    }

    /** [occurrences] as the planner reads them. */
    fun events(context: Context, from: Instant, to: Instant, zone: ZoneId = ZoneId.systemDefault()): List<CalendarEvent> =
        occurrences(context, from, to, zone).map {
            CalendarEvent(it.title, it.span, it.allDay, it.busy, it.travelBefore, it.travelAfter, it.location, it.tags)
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

    /**
     * Removes [event]. A repeating event gets a cancelled exception for this
     * occurrence; the series stays. False if the calendar refused.
     */
    fun delete(context: Context, event: CalEvent): Boolean = write("delete an event") {
        val (row, begin) = parts(event)
        if (event.repeats) {
            val values = ContentValues().apply {
                put(Events.ORIGINAL_INSTANCE_TIME, begin)
                put(Events.STATUS, Events.STATUS_CANCELED)
            }
            context.contentResolver.insert(ContentUris.withAppendedId(Events.CONTENT_EXCEPTION_URI, row), values) != null
        } else {
            context.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, row), null, null) > 0
        }
    }

    /**
     * Adds [event], repeating ones as a series the system expands. Its travel time
     * is noted beside it. False if the calendar refused.
     */
    fun add(context: Context, calendarId: Long, event: NewEvent): Boolean = write("add an event") {
        val values = values(event).apply { put(Events.CALENDAR_ID, calendarId) }
        val added = context.contentResolver.insert(Events.CONTENT_URI, values) ?: return@write false
        val row = added.lastPathSegment?.toLongOrNull()
        if (row != null && !event.allDay) {
            EventNotes.setTravel(context, EventNotes.rowKey(row), event.travelBefore, event.travelAfter)
        }
        if (row != null) EventNotes.setTags(context, EventNotes.rowKey(row), event.tags)
        true
    }

    private fun values(event: NewEvent): ContentValues {
        val zone = ZoneId.systemDefault()
        // All-day events are kept as UTC midnights of their dates.
        fun millis(at: Instant) = if (!event.allDay) at.toEpochMilli() else
            at.atZone(zone).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val start = millis(event.span.start)
        val end = millis(event.span.end)
        return ContentValues().apply {
            put(Events.TITLE, event.title)
            put(Events.DTSTART, start)
            put(Events.EVENT_TIMEZONE, if (event.allDay) "UTC" else zone.id)
            put(Events.ALL_DAY, if (event.allDay) 1 else 0)
            put(Events.AVAILABILITY, if (event.busy) Events.AVAILABILITY_BUSY else Events.AVAILABILITY_FREE)
            if (event.location.isNotBlank()) put(Events.EVENT_LOCATION, event.location)
            val rule = event.repeat.rrule
            if (rule == null) {
                put(Events.DTEND, end)
            } else {
                // A series has a length instead of an end.
                put(Events.RRULE, rule)
                put(Events.DURATION, if (event.allDay) "P${(end - start) / DAY_MILLIS}D" else "PT${(end - start) / 1000}S")
            }
        }
    }

    /* What follows serves events an outside source keeps up to date; see [EventInbox]. */

    private val SOURCE_COLUMNS = listOf(
        Events.TITLE, Events.DTSTART, Events.DTEND, Events.DURATION, Events.EVENT_TIMEZONE, Events.ALL_DAY,
        Events.AVAILABILITY, Events.EVENT_LOCATION, Events.RRULE,
    )

    /** [event] as [read] would report it. */
    fun columns(event: NewEvent): Map<String, String> {
        val values = values(event)
        val travel = if (event.allDay) 0 to 0 else event.travelBefore to event.travelAfter
        return SOURCE_COLUMNS.mapNotNull { name -> values.getAsString(name)?.let { name to it } }.toMap() +
            ("before" to travel.first.toString()) + ("after" to travel.second.toString())
    }

    /** The new event's row, or null if the calendar refused. */
    fun insert(context: Context, calendarId: Long, event: NewEvent): Long? {
        val values = values(event).apply { put(Events.CALENDAR_ID, calendarId) }
        val row = context.contentResolver.insert(Events.CONTENT_URI, values)?.lastPathSegment?.toLongOrNull()
            ?: return null
        if (!event.allDay) {
            EventNotes.setTravel(context, EventNotes.rowKey(row), event.travelBefore, event.travelAfter)
        }
        EventNotes.setTags(context, EventNotes.rowKey(row), event.tags)
        return row
    }

    private fun noteKey(syncId: String?, row: Long) =
        syncId?.takeIf { it.isNotEmpty() }?.let(EventNotes::syncKey) ?: EventNotes.rowKey(row)

    /** The event in [row], or null if it is gone. Throws if the calendar cannot say. */
    fun read(context: Context, row: Long): Map<String, String>? {
        val asked = SOURCE_COLUMNS + Events.DELETED + Events._SYNC_ID
        val cursor = checkNotNull(
            context.contentResolver.query(
                ContentUris.withAppendedId(Events.CONTENT_URI, row), asked.toTypedArray(), null, null, null,
            ),
        ) { "no calendar" }
        return cursor.use { c ->
            if (!c.moveToFirst() || c.getString(asked.indexOf(Events.DELETED)) == "1") return@use null
            val travel = EventNotes.travel(context, noteKey(c.getString(asked.indexOf(Events._SYNC_ID)), row), row)
            SOURCE_COLUMNS.indices.mapNotNull { i -> c.getString(i)?.let { SOURCE_COLUMNS[i] to it } }.toMap() +
                ("before" to travel.before.toString()) + ("after" to travel.after.toString())
        }
    }

    /** Writes only [names] of [next], as [columns] gives it. */
    fun update(context: Context, row: Long, next: Map<String, String>, names: Set<String>) {
        val uri = ContentUris.withAppendedId(Events.CONTENT_URI, row)
        val values = ContentValues()
        SOURCE_COLUMNS.filter { it in names }.forEach { name ->
            next[name]?.let { values.put(name, it) } ?: values.putNull(name)
        }
        if (values.size() > 0) check(context.contentResolver.update(uri, values, null, null) > 0) { "not updated" }
        if ("before" in names) {
            val syncId = context.contentResolver.query(uri, arrayOf(Events._SYNC_ID), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            EventNotes.setTravel(context, noteKey(syncId, row), next.getValue("before").toInt(), next.getValue("after").toInt())
        }
        revision.value++
    }

    fun delete(context: Context, row: Long) {
        context.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, row), null, null)
        revision.value++
    }

    /** Notes the travel time of [event] and its series; the calendar is not written. */
    fun setTravel(context: Context, event: CalEvent, before: Int, after: Int) {
        EventNotes.setTravel(context, event.noteKey.ifEmpty { EventNotes.rowKey(parts(event).first) }, before, after)
        revision.value++
    }

    /** Notes the tags of [event] and its series; the calendar is not written. */
    fun setTags(context: Context, event: CalEvent, tags: List<String>) {
        EventNotes.setTags(context, event.noteKey.ifEmpty { EventNotes.rowKey(parts(event).first) }, tags)
        revision.value++
    }

    /** The occurrence called [title] that begins at [startMillis], or null. */
    fun find(context: Context, title: String, startMillis: Long): CalEvent? {
        val start = Instant.ofEpochMilli(startMillis)
        return occurrences(context, start, start.plusSeconds(60))
            .firstOrNull { it.title == title && it.span.start == start }
    }

    fun viewUri(event: CalEvent) = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, parts(event).first)

    private fun write(what: String, block: () -> Boolean): Boolean = try {
        block()
    } catch (e: Exception) {
        // Permission taken back, or the provider refused the change.
        Log.w(TAG, "could not $what", e)
        false
    }

    private fun days(context: Context, from: LocalDate, days: Long, zone: ZoneId) =
        events(context, from.atStartOfDay(zone).toInstant(), from.plusDays(days).atStartOfDay(zone).toInstant(), zone)

    /** Events from the start of [from] for [count] days, as the scheduled widget reads them. */
    fun ahead(context: Context, from: LocalDate, count: Long, zone: ZoneId = ZoneId.systemDefault()) =
        days(context, from, count, zone)

    /** Busy time from now until [until], merged; for "is there enough time". */
    fun busy(context: Context, now: Instant, until: Instant) =
        if (until <= now) emptyList() else busySpans(events(context, now,
            // Past the last deadline too, so "late by" counts the events there.
            maxOf(until, now.plusSeconds(LATE_SECONDS)).coerceAtMost(now.plusSeconds(HORIZON_SECONDS))))

    /** [next] with today's phone events added to whatever it already shows. */
    fun addToday(
        context: Context, next: NextTasksState, now: Instant = Instant.now(),
        tagSettings: Map<String, String> = emptyMap(),
    ): NextTasksState {
        val zone = ZoneId.systemDefault()
        val phone = todayEvents(days(context, now.atZone(zone).toLocalDate(), 1, zone), now, zone,
            priorityFrom(tagSettings))
        return next.copy(events = mergeTodayEvents(next.events, phone))
    }

    /** What comes after today: this phone's calendar and FlowSavvy's events in [next]. */
    fun comingUp(
        context: Context, next: NextTasksState, now: Instant = Instant.now(),
        tagSettings: Map<String, String> = emptyMap(),
    ): List<NotableEvent> {
        val zone = ZoneId.systemDefault()
        val ahead = comingUpDays(context)
        // Today plus the days after it.
        val phone = days(context, now.atZone(zone).toLocalDate(), ahead + 1L, zone)
        return com.lifeops.briefing.scheduling.comingUp(mergeCalendar(phone, next.upcoming), now, zone, ahead,
            priorityOf = priorityFrom(tagSettings))
    }

    /** An event's importance is the priority of its first tag that has one, as for a task. */
    private fun priorityFrom(tagSettings: Map<String, String>): (CalendarEvent) -> Int = { event ->
        if (event.tags.isEmpty()) 0 else tagPriority(event.tags, allTags(tagSettings, event.tags)) ?: 0
    }

    /**
     * Evenings that are taken, for gym planning. Events the gym plan itself
     * made are skipped so a synced copy does not block its own evening.
     */
    fun gymEvenings(context: Context, today: LocalDate): Set<LocalDate> {
        val zone = ZoneId.systemDefault()
        val events = days(context, today.minusDays(1), 16, zone)
            .filterNot { it.title.startsWith("Gym") || it.title.startsWith("Wind down") }
        return busyEvenings(events, zone)
    }

    /** [known] plus the next two weeks of phone events, in the shape rule scripts read. */
    fun addToRules(context: Context, known: List<JSONObject>, today: LocalDate): List<JSONObject> {
        val zone = ZoneId.systemDefault()
        fun key(o: JSONObject) =
            Triple(o.optString("date"), o.optString("title").trim().lowercase(), o.optString("start").take(16))
        val seen = known.map(::key).toMutableSet()
        val phone = ruleCalendarEvents(days(context, today, 15, zone), today, 15, zone).map {
            JSONObject().put("date", it.date).put("start", it.start).put("title", it.title)
                .put("allDay", it.allDay).put("busy", it.busy)
        }
        return known + phone.filter { seen.add(key(it)) }
    }

    private const val DAY_MILLIS = 86_400_000L
    private const val HORIZON_SECONDS = 366L * 86_400
    private const val LATE_SECONDS = 60L * 86_400
}
