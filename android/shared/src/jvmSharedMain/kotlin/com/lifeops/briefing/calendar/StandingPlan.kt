package com.lifeops.briefing.calendar

import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.busySpans
import com.lifeops.briefing.scheduling.mergedSpans
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** How far ahead a changed event moves the plan. */
private val WATCHED: Duration = Duration.ofDays(13)

/**
 * A plan that stands until something changes: it is laid out as of the last
 * change to the tasks, events or settings, the last [recalculate], the start of a
 * new day, or a task with auto-ignore passing its due time; never only because
 * time passed. With "Lock started time blocks" on, a change also leaves the
 * blocks already started where they were.
 *
 * The calendar, today's schedule and the editor all read it. Kept in memory, so a
 * restarted app plans afresh.
 */
class StandingPlan {
    private data class Basis(
        val tasks: Map<String, SyncTask>, val hours: WorkHours, val date: LocalDate, val overdue: Set<String>,
    )

    private var basis: Basis? = null
    private var asOf: Instant = Instant.MIN
    /** The planner's blocks as last laid out, and those held from before. */
    private var blocks: List<Pair<String, TimeSpan>> = emptyList()
    private var kept: List<Pair<String, TimeSpan>> = emptyList()
    /** Busy time as each screen last gave it; they read different spans. */
    private val busy = HashMap<String, List<TimeSpan>>()
    /** All the busy time given since [asOf]: a screen that reads from now on still
     * plans around what has ended since. */
    private var seen: List<TimeSpan> = emptyList()

    /** The Recalculate button: plan from now, holding nothing. */
    @Synchronized
    fun recalculate() {
        basis = null
        blocks = emptyList()
        kept = emptyList()
        busy.clear()
        seen = emptyList()
    }

    /** [calendarPlan], standing. */
    @Synchronized
    fun calendar(
        tasks: List<SyncTask>, events: List<CalEvent>, hours: WorkHours, now: Instant, through: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
    ): CalendarPlan {
        val taken = busySpans(events.map { com.lifeops.briefing.scheduling.CalendarEvent(it.title, it.span, it.allDay, it.busy, it.travelBefore, it.travelAfter) })
        val at = settle("calendar", tasks, taken, hours, now, zone)
            ?: return calendarPlan(tasks, events, hours, now, through, zone)
        return calendarPlan(tasks, events, hours, at, through, zone, kept).also { blocks = it.blocks }
    }

    /** [todayPlan], standing. */
    @Synchronized
    fun today(
        tasks: List<SyncTask>, busy: List<TimeSpan>, hours: WorkHours, now: Instant, zone: ZoneId,
    ): List<Pair<String, TimeSpan>> {
        val at = settle("today", tasks, busy, hours, now, zone) ?: return todayPlan(tasks, busy, hours, now, zone)
        val ended = seen.filter { it.end <= now }
        val today = now.atZone(zone).toLocalDate()
        return todayPlan(tasks, mergedSpans(ended + busy), hours, now, zone, at, kept) { laid ->
            // The calendar's later days are not this reader's to replace.
            blocks = blocks.filter { it.second.start.atZone(zone).toLocalDate() > today } + laid
        }
    }

    /** The moment to plan from; null while a screen has not read everything yet. */
    private fun settle(
        reader: String, tasks: List<SyncTask>, taken: List<TimeSpan>, hours: WorkHours, now: Instant, zone: ZoneId,
    ): Instant? {
        val unread = tasks.isEmpty() || hours.sets == HourSets() && basis?.let { it.hours.sets != HourSets() } == true
        if (unread) return null
        // With default hours set, the device's own day does not count; see planDays.
        val ownDay = hours.sets.byId(hours.sets.defaultId) == null
        val next = Basis(
            tasks.associateBy { it.id },
            if (ownDay) hours else hours.copy(dayFrom = DAY_FROM, dayUntil = DAY_UNTIL),
            now.atZone(zone).toLocalDate(),
            tasks.filter { it.canBeAutoIgnored() && it.deadlineEpochMillis!! < now.toEpochMilli() }.mapTo(mutableSetOf()) { it.id },
        )
        val before = this.busy[reader]
        // No events at all is also what a screen has before it has read them.
        val moved = before != null && taken.isNotEmpty() && ahead(before, now) != ahead(taken, now)
        if (next != basis || moved || now < asOf) {
            kept = if (basis != null && hours.sets.lockStarted) blocks.filter { it.second.start <= now } else emptyList()
            basis = next
            asOf = now
            seen = emptyList()
        }
        if (taken.isNotEmpty()) {
            this.busy[reader] = taken
            seen = mergedSpans(seen + taken)
        }
        return asOf
    }

    private fun ahead(spans: List<TimeSpan>, now: Instant): List<TimeSpan> {
        val limit = now.plus(WATCHED).let { minOf(it, asOf.plus(WATCHED)) }
        return mergedSpans(spans.filter { it.end > now && it.start < limit })
            .map { TimeSpan(maxOf(it.start, now), minOf(it.end, limit)) }
    }

    companion object {
        /** The one the screens share, so that they show the same plan. */
        val shared = StandingPlan()
    }
}
