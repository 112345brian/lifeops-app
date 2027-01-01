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
import java.time.LocalTime
import java.time.ZoneId

/** How far ahead a changed event moves the plan. */
private val WATCHED: Duration = Duration.ofDays(13)

/**
 * A plan that stands until something changes: it is laid out as of the last
 * change to the tasks, events or settings, or the last [recalculate], and never
 * only because time passed. With "Lock started time blocks" on, a change also
 * leaves the blocks already started where they were.
 *
 * Kept in memory, so a restarted app plans afresh.
 */
class StandingPlan {
    private data class Basis(val tasks: Map<String, SyncTask>, val hours: WorkHours, val from: LocalTime, val until: LocalTime)

    private var basis: Basis? = null
    private var asOf: Instant = Instant.MIN
    /** The planner's blocks as last laid out, and those held from before. */
    private var blocks: List<Pair<String, TimeSpan>> = emptyList()
    private var kept: List<Pair<String, TimeSpan>> = emptyList()
    /** Busy time as each screen last gave it; they read different spans. */
    private val busy = HashMap<String, List<TimeSpan>>()

    /** The Recalculate button: plan from now, holding nothing. */
    @Synchronized
    fun recalculate() {
        basis = null
        blocks = emptyList()
        kept = emptyList()
        busy.clear()
    }

    /** [calendarPlan], standing. */
    fun calendar(
        tasks: List<SyncTask>, events: List<CalEvent>, hours: WorkHours, now: Instant, through: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(), from: LocalTime = DAY_FROM, until: LocalTime = DAY_UNTIL,
    ): CalendarPlan = calendar(tasks, events, hours, now, through, zone, from, until, CalendarPlan::blocks) { it(tasks) }

    /** [calendarPlan], standing, where [choose] may lay out several subsets of
     * [tasks], all as of the same moment; [blocksOf] reads what it settled on. */
    @Synchronized
    fun <T> calendar(
        tasks: List<SyncTask>, events: List<CalEvent>, hours: WorkHours, now: Instant, through: LocalDate,
        zone: ZoneId, from: LocalTime, until: LocalTime,
        blocksOf: (T) -> List<Pair<String, TimeSpan>>, choose: ((List<SyncTask>) -> CalendarPlan) -> T,
    ): T {
        val taken = busySpans(events.map { com.lifeops.briefing.scheduling.CalendarEvent(it.title, it.span, it.allDay, it.busy) })
        val at = settle("calendar", tasks, taken, hours, now, from, until)
        val held = if (at == null) emptyList() else kept
        val result = choose { calendarPlan(it, events, hours, at ?: now, through, zone, from, until, held) }
        if (at != null) blocks = blocksOf(result)
        return result
    }

    /** [todayPlan], standing. */
    @Synchronized
    fun today(
        tasks: List<SyncTask>, busy: List<TimeSpan>, hours: WorkHours, now: Instant, zone: ZoneId,
        from: LocalTime = DAY_FROM, until: LocalTime = DAY_UNTIL,
    ): List<Pair<String, TimeSpan>> {
        val at = settle("today", tasks, busy, hours, now, from, until)
            ?: return todayPlan(tasks, busy, hours, now, zone, from, until)
        return todayPlan(tasks, busy, hours, now, zone, from, until, at, kept) { blocks = it }
    }

    /** The moment to plan from; null while a screen has not read everything yet. */
    private fun settle(
        reader: String, tasks: List<SyncTask>, taken: List<TimeSpan>, hours: WorkHours, now: Instant,
        from: LocalTime, until: LocalTime,
    ): Instant? {
        val unread = tasks.isEmpty() || hours.sets == HourSets() && basis?.let { it.hours.sets != HourSets() } == true
        if (unread) return null
        // With default hours set, the device's own day does not count; see planDays.
        val ownDay = hours.sets.byId(hours.sets.defaultId) == null
        val next = Basis(
            tasks.associateBy { it.id }, hours, if (ownDay) from else DAY_FROM, if (ownDay) until else DAY_UNTIL,
        )
        val before = this.busy[reader]
        // No events at all is also what a screen has before it has read them.
        val moved = before != null && taken.isNotEmpty() && ahead(before, now) != ahead(taken, now)
        if (next != basis || moved || now < asOf) {
            kept = if (basis != null && hours.sets.lockStarted) blocks.filter { it.second.start <= now } else emptyList()
            basis = next
            asOf = now
        }
        if (taken.isNotEmpty()) this.busy[reader] = taken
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
