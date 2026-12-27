package com.lifeops.briefing

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders as EventReminders
import androidx.core.content.ContextCompat
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.rules.RoutineRules
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The one calendar this app writes: its own, on this phone only. Every write
 * goes to a calendar or event found by that account, never to anything else.
 * A finished or past entry stays, without its alert, unless the user has asked
 * for those to be removed.
 */
internal object LifeOpsCalendar {
    private const val NAME = "LifeOps"
    private const val TYPE = CalendarContract.ACCOUNT_TYPE_LOCAL
    private val LENGTH = Duration.ofMinutes(30)
    /** Recomputing a moment moves it by a minute or so; that is not a change. */
    private val SAME = Duration.ofMinutes(5)
    private const val DEADLINE_ALERT_MINUTES = 60

    private fun prefs(context: Context) = context.getSharedPreferences("lifeops_calendar", Context.MODE_PRIVATE)

    val PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

    fun hasPermission(context: Context): Boolean = PERMISSIONS.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    /** When the next entry is over and needs tidying; null with none, or with no
     * permission to tidy it. */
    fun nextExpiry(context: Context): Instant? =
        prefs(context).getLong("expiry", 0).takeIf { it > 0 && hasPermission(context) }?.let(Instant::ofEpochMilli)

    /** What this app's own entries are filed under. Anything else in the calendar
     * was put there by the user and is never changed or removed. */
    private val KEYS = listOf("due:", "tight:", "short:", "routine:")

    /** Our own calendar ids: they are never busy time, uploaded or listed. */
    fun ids(context: Context): Set<Long> = context.contentResolver.query(
        Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE), null, null, null,
    )?.use { c ->
        buildSet { while (c.moveToNext()) if (c.getString(1) == NAME && c.getString(2) == TYPE) add(c.getLong(0)) }
    }.orEmpty()

    private fun own(uri: Uri): Uri = uri.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, NAME)
        .appendQueryParameter(Calendars.ACCOUNT_TYPE, TYPE)
        .build()

    /** Takes our entries out, and the calendar itself unless the user has events in it. */
    private fun drop(context: Context, calendar: Long) {
        val (ours, theirs) = entries(context, calendar).partition(::isOurs)
        if (theirs.isEmpty()) {
            context.contentResolver.delete(own(ContentUris.withAppendedId(Calendars.CONTENT_URI, calendar)), null, null)
            return
        }
        ours.forEach {
            context.contentResolver.delete(own(ContentUris.withAppendedId(Events.CONTENT_URI, it.id)), null, null)
        }
    }

    private fun isOurs(entry: Entry) = KEYS.any(entry.key::startsWith)

    private fun create(context: Context): Long? {
        val values = ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, NAME)
            put(Calendars.ACCOUNT_TYPE, TYPE)
            put(Calendars.OWNER_ACCOUNT, NAME)
            put(Calendars.NAME, NAME)
            put(Calendars.CALENDAR_DISPLAY_NAME, NAME)
            put(Calendars.CALENDAR_COLOR, 0xFFF2B200.toInt())
            put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER)
            put(Calendars.VISIBLE, 1)
            put(Calendars.SYNC_EVENTS, 1)
        }
        return context.contentResolver.insert(own(Calendars.CONTENT_URI), values)?.let(ContentUris::parseId)
    }

    private data class Entry(val id: Long, val key: String, val title: String, val start: Instant, val data: String)

    private fun entries(context: Context, calendar: Long): List<Entry> = context.contentResolver.query(
        Events.CONTENT_URI,
        arrayOf(Events._ID, Events.CALENDAR_ID, Events._SYNC_ID, Events.TITLE, Events.DTSTART, Events.SYNC_DATA1),
        "${Events.CALENDAR_ID} = ? AND ${Events.DELETED} = 0", arrayOf(calendar.toString()), null,
    )?.use { c ->
        buildList {
            while (c.moveToNext()) {
                if (c.getLong(1) != calendar) continue
                add(Entry(c.getLong(0), c.getString(2).orEmpty(), c.getString(3).orEmpty(),
                    Instant.ofEpochMilli(c.getLong(4)), c.getString(5).orEmpty()))
            }
        }
    }.orEmpty()

    /** Takes out our entries still ahead whose key [matches], whatever the settings keep. */
    fun removeUpcoming(context: Context, now: Instant, matches: (String) -> Boolean) {
        if (!hasPermission(context)) return
        for (calendar in ids(context)) {
            entries(context, calendar).filter { isOurs(it) && it.start > now && matches(it.key) }.forEach {
                context.contentResolver.delete(own(ContentUris.withAppendedId(Events.CONTENT_URI, it.id)), null, null)
            }
        }
    }

    /** Makes the calendar match what is ahead, or removes it when switched off. */
    suspend fun sync(context: Context, db: LifeOpsDatabase, tasks: List<OwnedTaskEntity>, now: Instant, zone: ZoneId) {
        if (!hasPermission(context)) return
        val found = ids(context)
        if (!ReminderSettings.calendar(context)) {
            found.forEach { drop(context, it) }
            prefs(context).edit().remove("expiry").apply()
            return
        }
        found.drop(1).forEach { drop(context, it) }
        val calendar = found.firstOrNull() ?: create(context) ?: return
        val last = tasks.filter { !it.completed }.mapNotNull { it.deadlineEpochMillis }.maxOrNull()
            ?.let(Instant::ofEpochMilli)
        val busy = if (last != null && last > now) PhoneCalendar.busy(context, now, last) else emptyList()
        // What the rule script would say on the morning itself, as the notifier asks it.
        val routines = routineMoments(db, now, zone) { at ->
            RoutineRules.current(context, db, LocalDateTime.ofInstant(maxOf(at, now), zone)).silenced
        }
        val wanted = (taskMoments(tasks, planningHours(context), now, zone, busy) + routines).associateBy { it.key }
        val open = tasks.filter { !it.completed && it.deadlineEpochMillis != null }.map { it.id }.toSet()
        apply(context, calendar, wanted, open, now, zone)
    }

    private fun apply(
        context: Context, calendar: Long, wanted: Map<String, Moment>, open: Set<String>, now: Instant, zone: ZoneId,
    ) {
        val notify = ReminderSettings.notify(context)
        val remove = ReminderSettings.removeFinished(context)
        fun alert(m: Moment): Int? = if (m.isDeadline) DEADLINE_ALERT_MINUTES else if (notify) null else 0
        val resolver = context.contentResolver
        val present = mutableSetOf<String>()
        var expiry: Instant? = null
        fun tidyAt(start: Instant, alert: Int?) {
            if (!remove && alert == null) return
            val end = start.plus(LENGTH)
            expiry = expiry?.let { minOf(it, end) } ?: end
        }

        for (entry in entries(context, calendar).filter(::isOurs)) {
            val uri = own(ContentUris.withAppendedId(Events.CONTENT_URI, entry.id))
            val moment = wanted[entry.key]?.takeIf { entry.key !in present }
            // A deadline is exact; a computed moment has some play.
            val start = moment?.start?.takeIf {
                Duration.between(entry.start, it).abs() > if (moment.isDeadline) Duration.ZERO else SAME
            } ?: entry.start
            val current = moment != null && start.plus(LENGTH) > now &&
                (moment.start != null || entry.data.substringBefore('|') == moment.stamp)
            // A routine that moved on was only a forecast; a task done or deleted is history.
            val finished = !entry.key.startsWith("routine:") && entry.key.substringAfter(':') !in open
            if (!current && (remove || (start > now && entry.start > now && !finished))) {
                resolver.delete(uri, null, null)
                continue
            }
            present += entry.key
            val alert = if (current) alert(moment!!) else null
            val title = moment?.title ?: entry.title
            val stamp = if (current) moment!!.stamp else entry.data.substringBefore('|')
            val data = "$stamp|${alert ?: ""}"
            if (current) tidyAt(start, alert)
            if (start != entry.start || title != entry.title || data != entry.data) {
                resolver.update(uri, values(title, start, data, alert, zone), null, null)
                setAlert(context, entry.id, alert)
            }
        }
        for (moment in wanted.values) {
            val start = moment.start ?: continue
            if (moment.key in present || start <= now) continue
            val values = values(moment.title, start, "${moment.stamp}|${alert(moment) ?: ""}", alert(moment), zone)
                .apply {
                    put(Events.CALENDAR_ID, calendar)
                    put(Events._SYNC_ID, moment.key)
                }
            val id = resolver.insert(own(Events.CONTENT_URI), values)?.let(ContentUris::parseId) ?: continue
            setAlert(context, id, alert(moment))
            tidyAt(start, alert(moment))
        }
        prefs(context).edit().putLong("expiry", expiry?.toEpochMilli() ?: 0).apply()
    }

    private fun values(title: String, start: Instant, data: String, alert: Int?, zone: ZoneId) = ContentValues().apply {
        put(Events.TITLE, title)
        put(Events.DTSTART, start.toEpochMilli())
        put(Events.DTEND, start.plus(LENGTH).toEpochMilli())
        put(Events.EVENT_TIMEZONE, zone.id)
        put(Events.AVAILABILITY, Events.AVAILABILITY_FREE)
        put(Events.HAS_ALARM, if (alert == null) 0 else 1)
        put(Events.SYNC_DATA1, data)
    }

    private fun setAlert(context: Context, event: Long, minutes: Int?) {
        val resolver = context.contentResolver
        resolver.delete(own(EventReminders.CONTENT_URI), "${EventReminders.EVENT_ID} = ?", arrayOf(event.toString()))
        if (minutes == null) return
        resolver.insert(own(EventReminders.CONTENT_URI), ContentValues().apply {
            put(EventReminders.EVENT_ID, event)
            put(EventReminders.MINUTES, minutes)
            put(EventReminders.METHOD, EventReminders.METHOD_ALERT)
        })
    }
}
