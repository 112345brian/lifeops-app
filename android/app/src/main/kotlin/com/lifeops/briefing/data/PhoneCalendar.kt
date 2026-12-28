package com.lifeops.briefing.data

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
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

data class DeviceCalendar(val id: Long, val name: String, val account: String)

/**
 * The phone's calendars, read and never written. Everything here is empty
 * unless the user turned it on and the permission is still granted.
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

    /** Calendars the user unticked; a calendar added later counts. */
    fun excluded(context: Context): Set<Long> =
        prefs(context).getStringSet("excluded", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()

    fun setCounted(context: Context, id: Long, counted: Boolean) {
        val next = if (counted) excluded(context) - id else excluded(context) + id
        prefs(context).edit().putStringSet("excluded", next.map { it.toString() }.toSet()).apply()
    }

    fun calendars(context: Context): List<DeviceCalendar> {
        if (!hasPermission(context)) return emptyList()
        return try {
            context.contentResolver.query(
                Calendars.CONTENT_URI,
                arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME),
                "${Calendars.VISIBLE} = 1", null, Calendars.CALENDAR_DISPLAY_NAME,
            )?.use { c ->
                val own = LifeOpsCalendar.ids(context)
                buildList {
                    while (c.moveToNext()) add(DeviceCalendar(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty()))
                }.filterNot { it.id in own }
            }.orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "could not list calendars", e)
            emptyList()
        }
    }

    /** Every occurrence, recurring ones expanded by the system, touching [from]..[to]. */
    fun events(context: Context, from: Instant, to: Instant, zone: ZoneId = ZoneId.systemDefault()): List<CalendarEvent> {
        if (!isOn(context) || !hasPermission(context)) return emptyList()
        // Our own reminders are not busy time.
        val skip = excluded(context) + runCatching { LifeOpsCalendar.ids(context) }.getOrDefault(emptySet())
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
                    Instances.SELF_ATTENDEE_STATUS, Instances.STATUS, Instances.CALENDAR_ID,
                ),
                "${Instances.VISIBLE} = 1", null, Instances.BEGIN,
            )?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        if (c.getLong(7) in skip || c.isNull(1) || c.isNull(2)) continue
                        calendarEvent(
                            c.getString(0)?.takeIf { it.isNotBlank() } ?: "Busy",
                            c.getLong(1), c.getLong(2), c.getInt(3) == 1, c.getInt(4), c.getInt(5),
                            if (c.isNull(6)) -1 else c.getInt(6), zone,
                        )?.let(::add)
                    }
                }.filter { it.span.end > from && it.span.start < to }
            }.orEmpty()
        } catch (e: Exception) {
            // Revoked mid-read, or no calendar provider: behave as if off.
            Log.w(TAG, "could not read events", e)
            emptyList()
        }
    }

    private fun days(context: Context, from: LocalDate, days: Long, zone: ZoneId) =
        events(context, from.atStartOfDay(zone).toInstant(), from.plusDays(days).atStartOfDay(zone).toInstant(), zone)

    /** Busy time from now until [until], merged; for "is there enough time". */
    fun busy(context: Context, now: Instant, until: Instant) =
        if (until <= now) emptyList() else busySpans(events(context, now,
            // Past the last deadline too, so "late by" counts the events there.
            maxOf(until, now.plusSeconds(LATE_SECONDS)).coerceAtMost(now.plusSeconds(HORIZON_SECONDS))))

    /** [next] with today's phone events added to whatever it already shows. */
    fun addToday(context: Context, next: NextTasksState, now: Instant = Instant.now()): NextTasksState {
        val zone = ZoneId.systemDefault()
        val phone = todayEvents(days(context, now.atZone(zone).toLocalDate(), 1, zone), now, zone)
        return next.copy(events = mergeTodayEvents(next.events, phone))
    }

    /** What comes after today: this phone's calendar and FlowSavvy's events in [next]. */
    fun comingUp(context: Context, next: NextTasksState, now: Instant = Instant.now()): List<NotableEvent> {
        val zone = ZoneId.systemDefault()
        val phone = days(context, now.atZone(zone).toLocalDate(), 14, zone)
        return com.lifeops.briefing.scheduling.comingUp(mergeCalendar(phone, next.upcoming), now, zone)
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
