package com.lifeops.briefing

import com.lifeops.briefing.routines.allHistory
import com.lifeops.briefing.routines.liveRoutines
import com.lifeops.briefing.routines.offRoutineIds
import com.lifeops.briefing.scheduling.COMING_UP_CHOICES
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.data.hourSets
import android.content.Context
import android.util.Log
import kotlin.coroutines.cancellation.CancellationException
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.mergeCalendar
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.data.SnapshotEvent
import com.lifeops.briefing.data.SnapshotRoutine
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.sync.Firestore
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Sends the desktop app its [PhoneSnapshot] through Firestore. Off until a sync
 * key is pasted in Settings.
 */
object SnapshotExport {
    private fun prefs(context: Context) = context.getSharedPreferences("snapshot_sync", Context.MODE_PRIVATE)

    /** Today and the 14 after it, the longest "Coming up" can show on the computer. */
    private val EVENT_DAYS = COMING_UP_CHOICES.max() + 1L

    /** Today and the days after it; empty while the phone calendar is off. */
    internal fun events(context: Context, today: LocalDate = LocalDate.now()): List<CalendarEvent> {
        val zone = ZoneId.systemDefault()
        return PhoneCalendar.events(
            context, today.atStartOfDay(zone).toInstant(), today.plusDays(EVENT_DAYS).atStartOfDay(zone).toInstant(), zone,
        )
    }

    /** Busy time after [events], as far ahead as deadlines are usually set. */
    internal fun later(context: Context, today: LocalDate = LocalDate.now()): List<TimeSpan> {
        val zone = ZoneId.systemDefault()
        return PhoneCalendar.busy(
            context, today.plusDays(EVENT_DAYS).atStartOfDay(zone).toInstant(), today.plusDays(180).atStartOfDay(zone).toInstant(),
        )
    }

    private fun upcoming(next: NextTasksState, day: LocalDate = LocalDate.now()): List<CalendarEvent> {
        val zone = ZoneId.systemDefault()
        val from = day.atStartOfDay(zone).toInstant()
        val until = day.plusDays(EVENT_DAYS).atStartOfDay(zone).toInstant()
        return next.upcoming.filter { it.span.start >= from && it.span.start < until }
    }

    /** Never throws: a failed export must not fail or retry the compute tick. */
    suspend fun exportIfConfigured(context: Context) {
        val remote = PhoneCloud.remote(context) ?: return
        try {
            val today = TodayRepository.load(context)
            val on = PhoneCalendar.isOn(context) && PhoneCalendar.hasPermission(context)
            // FlowSavvy's events travel with the phone's, so the computer and Claude see both.
            val events = mergeCalendar(events(context), upcoming(today.nextTasks))
            // Before the first computation an empty summary would read as
            // "nothing is due" on the computer.
            if (!today.computed) {
                if (events.isEmpty()) clearEvents(context, remote)
                return
            }
            val db = LifeOpsDatabase.getInstance(context)
            val ruled = RoutineRules.current(context, db, LocalDateTime.now())
            val off = db.offRoutineIds()
            val sets = db.hourSets()
            val snapshot = PhoneSnapshot(
                exportedAtEpochMillis = System.currentTimeMillis(),
                briefing = today.briefing,
                nextTasks = today.nextTasks,
                routines = db.liveRoutines().map {
                    // A script's window or start date wins over the stored one.
                    val gate = ruled.states[it.id]?.gate(sets) ?: RoutineGate.of(it.constraintsJson, sets)
                    SnapshotRoutine(it.id, it.title, it.timesPerWindow, it.perDays, it.anchor, gate.window, gate.notBefore?.toString(), it.onDue)
                },
                history = db.allHistory().filterNot { it.domain.removeSuffix("_skip") in off }.map { SnapshotEvent(it.domain, it.timestampEpochMillis) },
                rules = ruled.forSnapshot(),
                calendar = events,
                calendarOn = on,
                calendars = if (PhoneCalendar.canWrite(context)) PhoneCalendar.counted(context).filter { it.writable } else emptyList(),
                later = later(context),
            )
            send(context, remote, snapshot)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SnapshotExport", "could not send the desktop snapshot", e)
            PhoneCloud.failed(context, e)
        }
    }

    private fun send(context: Context, remote: Firestore, snapshot: PhoneSnapshot) {
        remote.putSnapshot(snapshot.toJson())
        prefs(context).edit().putBoolean("sent_events", snapshot.calendar.isNotEmpty()).apply()
    }

    /** Events sent earlier are taken back even when nothing else can be sent. */
    private fun clearEvents(context: Context, remote: Firestore) {
        if (!prefs(context).getBoolean("sent_events", false)) return
        val there = remote.getSnapshot() ?: return
        send(context, remote, PhoneSnapshot.fromJson(there).copy(calendar = emptyList(), later = emptyList()))
    }
}
