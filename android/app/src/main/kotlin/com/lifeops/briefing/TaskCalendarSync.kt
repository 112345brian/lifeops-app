package com.lifeops.briefing

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract.Events
import android.util.Log
import com.lifeops.briefing.calendar.CALENDAR_OWNER_KEY
import com.lifeops.briefing.calendar.COPIES_AHEAD
import com.lifeops.briefing.calendar.CopyMarker
import com.lifeops.briefing.calendar.CopyWrite
import com.lifeops.briefing.calendar.ONE_BLOCK_KEY
import com.lifeops.briefing.calendar.booked
import com.lifeops.briefing.calendar.FoundEntry
import com.lifeops.briefing.calendar.StandingPlan
import com.lifeops.briefing.calendar.WantedCopy
import com.lifeops.briefing.calendar.chosenCalendar
import com.lifeops.briefing.calendar.copiesConfigured
import com.lifeops.briefing.calendar.copyChanges
import com.lifeops.briefing.calendar.ownedEntries
import com.lifeops.briefing.calendar.refHash
import com.lifeops.briefing.calendar.wantedCopies
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.setHourSettings
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** As far ahead as the Calendar tab reads events, so that both plan alike. */
private val BUSY_AHEAD = Duration.ofDays(120)

/**
 * Keeps the copies of tasks in the calendars the user picked, one way: what is
 * done to a copy is overwritten. Which entries are ours and what changes is in
 * [com.lifeops.briefing.calendar]; only entries [ownedEntries] returns are ever
 * changed or removed. Runs from [ReminderOutputs], after each change and tick.
 */
internal object TaskCalendarSync {
    private const val TAG = "TaskCalendarSync"

    private fun prefs(context: Context) = context.getSharedPreferences("task_calendar", Context.MODE_PRIVATE)

    /** When the one booked block is over and the next is to be booked; [WakeAlarms]
     * wakes then. Null when everything is booked. */
    fun nextRoll(context: Context): Instant? =
        prefs(context).getLong("roll", 0).takeIf { it > 0 && LifeOpsCalendar.hasPermission(context) }
            ?.let(Instant::ofEpochMilli)

    /** Stores a calendar choice under [key], and names our entries if nothing has yet. */
    suspend fun choose(db: LifeOpsDatabase, key: String, value: String) {
        owner(db)
        db.setHourSettings(mapOf(key to value))
    }

    /** Stamped as old as can be, so that the one another device already has wins. */
    private suspend fun owner(db: LifeOpsDatabase): String {
        db.hourSettingDao().getAll().firstOrNull { it.key == CALENDAR_OWNER_KEY }?.value
            ?.takeIf { it.isNotBlank() }?.let { return it }
        return UUID.randomUUID().toString().also { db.setHourSettings(mapOf(CALENDAR_OWNER_KEY to it), 1) }
    }

    suspend fun sync(context: Context, db: LifeOpsDatabase, tasks: List<OwnedTaskEntity>, now: Instant, zone: ZoneId) {
        if (!LifeOpsCalendar.hasPermission(context)) return
        val stored = db.hourSettingDao().getAll().associate { it.key to it.value }
        val synced = tasks.map { it.toSync() }
        if (!copiesConfigured(synced, stored)) return
        val calendars = PhoneCalendar.copyCalendars(context) ?: return
        val owner = owner(db)
        PhoneCalendar.setCopyOwner(context, owner)
        val writable = calendars.filter { it.writable }.sortedBy { it.id }.reversed().associate { it.hash to it.id }
        val targets = synced.associate { task ->
            task.id to chosenCalendar(task, stored)?.let(::refHash)?.let(writable::get)
        }
        // Planned only when some open task is to be copied.
        val oneBlock = stored[ONE_BLOCK_KEY] == "true"
        val wanted = if (synced.none { !it.completed && targets[it.id] != null }) emptyList()
        else booked(wanted(context, synced, now, zone).filter { targets[it.task] != null }, oneBlock)
        val roll = wanted.firstOrNull { oneBlock && !it.fixed }?.end ?: 0
        prefs(context).edit().putLong("roll", roll).apply()
        val found = marked(context) ?: return
        val hashes = calendars.associate { it.id to it.hash }
        val changes = copyChanges(
            wanted, ownedEntries(found, hashes, owner, targets.keys), targets, hashes, owner, now,
        )
        val resolver = context.contentResolver
        fun entry(id: Long) = ContentUris.withAppendedId(Events.CONTENT_URI, id)
        changes.delete.forEach { id -> attempt("remove") { resolver.delete(entry(id), null, null) } }
        changes.update.forEach { (id, next) -> attempt("change") { resolver.update(entry(id), values(next, zone), null, null) } }
        changes.insert.forEach { next ->
            attempt("add") {
                resolver.insert(Events.CONTENT_URI, values(next, zone).apply { put(Events.CALENDAR_ID, next.calendarId) })
            }
        }
    }

    /** The plan the Calendar tab shows. */
    private fun wanted(context: Context, tasks: List<SyncTask>, now: Instant, zone: ZoneId): List<WantedCopy> {
        val today = now.atZone(zone).toLocalDate()
        val from = today.atStartOfDay(zone).toInstant()
        val events = PhoneCalendar.occurrences(context, from, from.plus(BUSY_AHEAD), zone)
        val through = today.plusDays(COPIES_AHEAD.toDays())
        return wantedCopies(
            StandingPlan.shared.calendar(tasks, events, planningHours(context), now, through, zone), now,
        )
    }

    /** One calendar refusing must not stop the rest. */
    private fun attempt(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "could not $what an entry", e)
        }
    }

    /** Every entry that carries our marker, in any calendar; null when the phone cannot say. */
    private fun marked(context: Context): List<FoundEntry>? = context.contentResolver.query(
        Events.CONTENT_URI,
        arrayOf(Events._ID, Events.CALENDAR_ID, Events.TITLE, Events.DTSTART, Events.DTEND, Events.EVENT_LOCATION,
            Events.DESCRIPTION, Events.RRULE, Events.ORIGINAL_ID),
        "${Events.DESCRIPTION} LIKE ? AND ${Events.DELETED} = 0", arrayOf("%${CopyMarker.TAG}%"), null,
    )?.use { c ->
        buildList {
            while (c.moveToNext()) {
                add(FoundEntry(
                    c.getLong(0), c.getLong(1), c.getString(2).orEmpty(), c.getLong(3), c.getLong(4),
                    c.getString(5).orEmpty(), c.getString(6),
                    !c.getString(7).isNullOrBlank() || !c.getString(8).isNullOrBlank(),
                ))
            }
        }
    }

    private fun values(next: CopyWrite, zone: ZoneId) = ContentValues().apply {
        put(Events.TITLE, next.title)
        put(Events.DTSTART, next.start)
        put(Events.DTEND, next.end)
        put(Events.EVENT_TIMEZONE, zone.id)
        put(Events.EVENT_LOCATION, next.location)
        put(Events.DESCRIPTION, next.description)
        put(Events.AVAILABILITY, Events.AVAILABILITY_BUSY)
        // LifeOps does the reminding.
        put(Events.HAS_ALARM, 0)
    }
}
