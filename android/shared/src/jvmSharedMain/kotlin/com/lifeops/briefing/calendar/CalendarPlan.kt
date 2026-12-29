package com.lifeops.briefing.calendar

import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.busySpans
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.dayPlan
import com.lifeops.briefing.scheduling.planningDay
import com.lifeops.briefing.scheduling.toDue
import com.lifeops.briefing.scheduling.isLingering
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.scheduling.inTaskOrder
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** One occurrence of an event. [editable] is false for calendars this app may not write to. */
data class CalEvent(
    val id: String,
    val calendarId: Long,
    val title: String,
    val span: TimeSpan,
    val allDay: Boolean = false,
    val busy: Boolean = true,
    /** ARGB, or null for the app's default. */
    val colour: Int? = null,
    val editable: Boolean = false,
    val repeats: Boolean = false,
    /** Minutes, kept by the app beside the event. */
    val travelBefore: Int = 0,
    val travelAfter: Int = 0,
    val location: String? = null,
    /** What the app's own notes on the event are filed under; the same for every occurrence. */
    val noteKey: String = "",
)

data class CalCalendar(val id: Long, val name: String, val writable: Boolean, val colour: Int? = null)

/** Green, orange and red, as FlowSavvy marks how close a task is to its due time. */
enum class Urgency { ON_TIME, SOON, LATE }

/** Inside this long before its due time a task is [Urgency.SOON]. */
val SOON: Duration = Duration.ofHours(24)

/** Something drawn on the calendar: an [event], or a block of a [task]. */
data class CalItem(
    val key: String,
    val title: String,
    val span: TimeSpan,
    val allDay: Boolean = false,
    val task: SyncTask? = null,
    val event: CalEvent? = null,
    /** A locked time of the task, not one the planner chose. */
    val pinned: Boolean = false,
    val done: Boolean = false,
    /** A later occurrence of a repeating task, not made yet. */
    val preview: Boolean = false,
    val urgency: Urgency = Urgency.ON_TIME,
)

data class CalendarPlan(
    val items: List<CalItem>,
    /** Open tasks with work that found no time before the horizon. */
    val unplaced: List<SyncTask>,
)

/** How far ahead the planner is ever run. */
private const val MAX_DAYS = 120L
private const val MAX_PREVIEWS = 60
/** The part of the day a task without hours of its own is planned in, unless the device says otherwise. */
val DAY_FROM: LocalTime = LocalTime.of(8, 0)
val DAY_UNTIL: LocalTime = LocalTime.of(22, 0)

/** Later occurrences of repeating [task] that become available before [until]. */
internal fun previews(task: SyncTask, until: Instant, zone: ZoneId): List<SyncTask> {
    val found = mutableListOf<SyncTask>()
    var current = task
    while (found.size < MAX_PREVIEWS) {
        val asOf = current.deadlineEpochMillis ?: current.earliestStartEpochMillis
        val next = nextInstance(current, asOf, zone) ?: break
        val at = next.earliestStartEpochMillis
        if (at >= until.toEpochMilli() || (at <= current.earliestStartEpochMillis && next.deadlineEpochMillis == current.deadlineEpochMillis)) break
        found += next
        current = next
    }
    return found
}

/** What the planner chose, day after day. */
data class PlannedDays(
    /** Work placed around the locked times, in date order. */
    val blocks: List<Pair<String, TimeSpan>>,
    /** For each planned task, the work that found no time. */
    val left: Map<String, Duration>,
    /** When each placed task's last block ends. */
    val finished: Map<String, Instant>,
    /** The open tasks, and later occurrences of repeating ones. */
    val planned: List<SyncTask>,
    /** For each later occurrence, the task that exists now. */
    val source: Map<String, SyncTask>,
)

/**
 * The one planner behind the calendar, today's schedule and the watcher: the
 * rest of each open task of [tasks] where [dayPlan] puts it, one day after
 * another from today to [through], around [busy] and the locked times, in the
 * order the app lists tasks. Lingering work gets no time unless dated work
 * waits for it. A task without hours of its own keeps to [from]..[until].
 * Later occurrences of repeats that start before [previewUntil] are planned too.
 * Nothing is planned into the past.
 */
fun planDays(
    tasks: List<SyncTask>, busy: List<TimeSpan>, hours: WorkHours, now: Instant, through: LocalDate, zone: ZoneId,
    previewUntil: Instant = through.plusDays(1).atStartOfDay(zone).toInstant(),
    from: LocalTime = DAY_FROM, until: LocalTime = DAY_UNTIL,
): PlannedDays {
    val today = now.atZone(zone).toLocalDate()
    val open = tasks.filterNot { it.completed }
    val source = mutableMapOf<String, SyncTask>()
    val later = open.filter { it.recurrenceJson != null }.flatMap { task ->
        previews(task, previewUntil, zone).onEach { source[it.id] = task }
    }
    val planned = open + later
    val waiting = waitingOn(planned)
    fun due(task: SyncTask, deadline: Instant) = task.toDue(deadline, waiting[task.id].orEmpty())
    val verdicts = syncFits(open, hours, now, zone, busy)
    val order = inTaskOrder(planned, verdicts)
        .filter { !isLingering(it.deadlineEpochMillis, it.earliestStartEpochMillis, false, now.toEpochMilli()) || it.id in verdicts }

    val byId = planned.associateBy { it.id }
    val left = order.associate { it.id to it.unpinned() }.toMutableMap()
    val finished = mutableMapOf<String, Instant>()
    val blocks = mutableListOf<Pair<String, TimeSpan>>()
    var date = today
    while (date <= through && left.values.any { it > Duration.ZERO }) {
        val todo = order.filter { left.getValue(it.id) > Duration.ZERO }
        val pinnedDone = order.filter { it.pinned.isNotEmpty() && it.unpinned() == Duration.ZERO }.mapTo(mutableSetOf()) { it.id }
        val wanted = todo.map { task ->
            val base = due(task, Instant.MAX)
            // Waiting for something placed on an earlier day: free from when that ended.
            val met = base.after.filter { left[it] == Duration.ZERO && it !in pinnedDone }
            base.copy(
                remaining = left.getValue(task.id),
                earliest = met.fold(base.earliest) { at, id ->
                    // Whichever is later: where it was placed, or its own locked time.
                    listOfNotNull(at, finished[id], byId[id]?.pinned?.lastOrNull()?.end).max()
                },
                after = base.after - met.toSet(),
            )
        }
        // Locked time is taken out once, here; aroundPins would subtract it again from what is left.
        val around = aroundPins(wanted, open, busy, hours.on(date), date, zone)
        val kept = around.due.map { it.copy(remaining = minOf(it.remaining, left.getValue(it.id))) }
        val (due, window) = planningDay(kept, hours.sets, date, zone, from, until)
        for ((id, span) in dayPlan(due, window, now, around.busy, zone, hours.sets, limit = around.limit)) {
            blocks += id to span
            left[id] = maxOf(Duration.ZERO, left.getValue(id) - span.duration)
            finished[id] = span.end
        }
        date = date.plusDays(1)
    }
    return PlannedDays(blocks, left, finished, planned, source)
}

/** Today's part of [planDays], with the locked times still ahead put back in. */
fun todayPlan(
    tasks: List<SyncTask>, busy: List<TimeSpan>, hours: WorkHours, now: Instant, zone: ZoneId,
    from: LocalTime = DAY_FROM, until: LocalTime = DAY_UNTIL,
): List<Pair<String, TimeSpan>> {
    val today = now.atZone(zone).toLocalDate()
    val plan = planDays(tasks, busy, hours, now, today, zone, from = from, until = until)
    return withPins(plan.blocks, tasks, today, now, zone)
}

/**
 * Everything on the calendar up to [through]: events, locked and finished task
 * times as they are, and the rest of each open task where [planDays] puts it.
 */
fun calendarPlan(
    tasks: List<SyncTask>,
    events: List<CalEvent>,
    hours: WorkHours,
    now: Instant,
    through: LocalDate,
    zone: ZoneId = ZoneId.systemDefault(),
    from: LocalTime = DAY_FROM,
    until: LocalTime = DAY_UNTIL,
): CalendarPlan {
    val today = now.atZone(zone).toLocalDate()
    val open = tasks.filterNot { it.completed }
    val lastDue = open.mapNotNull { it.deadlineEpochMillis }.maxOrNull()
        ?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: today
    val end = maxOf(through, minOf(lastDue, today.plusDays(MAX_DAYS)), today.plusDays(13))
        .coerceAtMost(today.plusDays(MAX_DAYS))
    val eventBusy = busySpans(events.map { CalendarEvent(it.title, it.span, it.allDay, it.busy, it.travelBefore, it.travelAfter) })
    val days = planDays(
        tasks, eventBusy, hours, now, end, zone, through.plusDays(1).atStartOfDay(zone).toInstant(), from, until,
    )
    val left = days.left
    val finished = days.finished
    val source = days.source
    val blocks = days.blocks
    val byId = days.planned.associateBy { it.id }

    val horizon = end.plusDays(1).atStartOfDay(zone).toInstant()
    fun urgency(task: SyncTask, end: Instant): Urgency {
        val deadline = task.deadlineEpochMillis?.let(Instant::ofEpochMilli) ?: return Urgency.ON_TIME
        val last = maxOf(end, finished[task.id] ?: end)
        return when {
            // Or some of it found no time before it was due.
            last > deadline || (left[task.id] ?: Duration.ZERO) > Duration.ZERO && deadline < horizon -> Urgency.LATE
            last > deadline - SOON -> Urgency.SOON
            else -> Urgency.ON_TIME
        }
    }

    val items = mutableListOf<CalItem>()
    events.forEach { items += CalItem("e:${it.id}:${it.span.start.toEpochMilli()}", it.title, it.span, it.allDay, event = it) }
    tasks.forEach { task ->
        task.pinned.forEachIndexed { i, span ->
            items += CalItem(
                "p:${task.id}:$i", task.title, span, task = task, pinned = true, done = task.completed,
                urgency = if (task.completed) Urgency.ON_TIME else urgency(task, span.end),
            )
        }
    }
    val seen = mutableMapOf<String, Int>()
    blocks.sortedBy { it.second.start }.forEach { (id, span) ->
        val task = byId.getValue(id)
        val n = seen.merge(id, 1, Int::plus)!!
        items += CalItem(
            "a:$id:$n", task.title, span, task = source[id] ?: task, preview = id in source,
            urgency = urgency(task, span.end),
        )
    }
    val unplaced = open.filter { (left[it.id] ?: Duration.ZERO) > Duration.ZERO }
    return CalendarPlan(items.sortedWith(compareBy<CalItem> { it.span.start }.thenBy { it.key }), unplaced)
}
