package com.lifeops.briefing.calendar

import com.lifeops.briefing.scheduling.MISSED_FOR
import com.lifeops.briefing.scheduling.dayShare
import com.lifeops.briefing.scheduling.dueDay
import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.tasks.TaskTree
import com.lifeops.briefing.scheduling.isPaced
import com.lifeops.briefing.scheduling.paceRoot
import com.lifeops.briefing.scheduling.paceStart
import com.lifeops.briefing.scheduling.paceTarget
import com.lifeops.briefing.scheduling.workedOn
import com.lifeops.briefing.tasks.taskTree
import com.lifeops.briefing.scheduling.PartsPlan
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.busySpans
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.dayPlan
import com.lifeops.briefing.scheduling.planningDay
import com.lifeops.briefing.scheduling.toDue
import com.lifeops.briefing.scheduling.isInbox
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
    val tags: List<String> = emptyList(),
)

data class CalCalendar(val id: Long, val name: String, val writable: Boolean, val colour: Int? = null)

/** Green, orange and red, as FlowSavvy marks how close a task is to its due time. */
enum class Urgency { ON_TIME, SOON, LATE }

/** Late once past the due time; soon within [bufferDays] days before it. */
fun urgencyOf(finish: Instant, deadline: Instant, bufferDays: Int): Urgency = when {
    finish > deadline -> Urgency.LATE
    finish > deadline - Duration.ofDays(bufferDays.toLong()) -> Urgency.SOON
    else -> Urgency.ON_TIME
}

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
    /** What the planner placed, under each later occurrence's own id. */
    val blocks: List<Pair<String, TimeSpan>> = emptyList(),
    /** Left out by auto-ignore; see [ignoredIds]. */
    val ignored: List<SyncTask> = emptyList(),
)

/** How far ahead the planner is ever run. */
private const val MAX_DAYS = 120L
private const val MAX_PREVIEWS = 60
/** The part of the day a task without hours of its own is planned in, unless the device says otherwise. */
val DAY_FROM: LocalTime = LocalTime.of(8, 0)
val DAY_UNTIL: LocalTime = LocalTime.of(22, 0)

/** Later occurrences of repeating [task] that become available before [until].
 * Ones already missed at [now] are passed over, and a repeat counted from when
 * it is done has none. */
internal fun previews(task: SyncTask, until: Instant, zone: ZoneId, now: Instant): List<SyncTask> {
    val found = mutableListOf<SyncTask>()
    var current = task
    while (found.size < MAX_PREVIEWS) {
        val asOf = maxOf(current.deadlineEpochMillis ?: current.earliestStartEpochMillis, now.toEpochMilli())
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
    /** Left out by auto-ignore; see [ignoredIds]. */
    val ignored: List<SyncTask> = emptyList(),
    /** Missed over [MISSED_FOR] ago with nothing waiting for them: overdue, but given no time. */
    val released: List<SyncTask> = emptyList(),
    /** For each part owed sooner through a whole, the due time it was planned for. */
    val deadlines: Map<String, Long> = emptyMap(),
)

/**
 * The one planner behind the calendar, today's schedule, the verdicts and the
 * watcher: the rest of each open task of [tasks] where [dayPlan] puts it, one
 * day after another from today to [through], around [busy] and the locked times,
 * in the order the app lists tasks. Inbox tasks get no time, and neither does one
 * that is auto-ignored (see [ignoredIds]). A task without hours of its own keeps to
 * the day [hours] gives. Later occurrences of repeats that start before [previewUntil]
 * are planned too. The [kept] blocks stay as they are and count as done work.
 * Nothing else is planned into the past. Parts and waiting-on are as [PartsPlan] says.
 */
fun planDays(
    tasks: List<SyncTask>, busy: List<TimeSpan>, hours: WorkHours, now: Instant, through: LocalDate, zone: ZoneId,
    previewUntil: Instant = through.plusDays(1).atStartOfDay(zone).toInstant(),
    kept: List<Pair<String, TimeSpan>> = emptyList(),
    /** [ignoredIds] of these same arguments, where already worked out. */
    ignored: Set<String> = ignoredIds(tasks, busy, hours, now, zone, kept),
): PlannedDays {
    val parts = PartsPlan(tasks)
    val paced = pacedTargets(tasks, parts, ignored, busy, hours, now, zone, kept)
    return layOut(tasks, parts, ignored, busy, hours, now, through, zone, previewUntil, kept, paced)
}

/**
 * For each long task to be spread out (see [isPaced]), the day to be done by; on
 * each day up to it the planner books that day's [dayShare] and no more. One that
 * this would make late, or that is late anyway, is not held back, and where it
 * would make another task late none is. The same whatever span is planned.
 */
private fun pacedTargets(
    tasks: List<SyncTask>, parts: PartsPlan, ignored: Set<String>, busy: List<TimeSpan>, hours: WorkHours,
    now: Instant, zone: ZoneId, kept: List<Pair<String, TimeSpan>>,
): Map<String, LocalDate> {
    val today = now.atZone(zone).toLocalDate()
    val last = today.plusDays(MAX_DAYS)
    val targets = mutableMapOf<String, LocalDate>()
    var through = today
    for (task in tasks) {
        if (!isPaced(task, hours.perDay, tasks, ignored)) continue
        val due = dueDay(parts.deadline(task) ?: continue, zone)
        if (due > last) continue
        val target = paceTarget(paceStart(task, zone) ?: continue, due, hours.sets.bufferDays)
        if (target <= today) continue
        targets[task.id] = target
        through = maxOf(through, due)
    }
    if (targets.isEmpty()) return targets
    val horizon = through.plusDays(1).atStartOfDay(zone).toInstant()
    fun late(paced: Map<String, LocalDate>): Set<String> {
        val plan = layOut(tasks, parts, ignored, busy, hours, now, through, zone, horizon, kept, paced)
        return plan.planned.filter { task ->
            val due = parts.deadline(task)?.let(Instant::ofEpochMilli) ?: return@filter false
            due <= horizon && ((plan.left[task.id] ?: Duration.ZERO) > Duration.ZERO || plan.finished[task.id]?.let { it > due } == true)
        }.mapTo(mutableSetOf()) { paceRoot(it.id, taskTree(tasks)) }
    }
    val anyway = late(emptyMap())
    targets.keys.removeAll(anyway)
    while (targets.isNotEmpty()) {
        val made = late(targets) - anyway
        if (made.isEmpty()) break
        if (!targets.keys.removeAll(made)) targets.clear()
    }
    return targets
}

/** Stands for the rest of a paced task, so that what waits for it does not start today. */
private const val REST_OF_PACED = "\u0000paced"

/**
 * The auto-ignored tasks: those with it on that are past due, or that the plan
 * cannot finish on time. A habit, a locked task and one without a due date stay
 * (see [canBeAutoIgnored]). The overdue go at once; of the rest one at a time, the
 * last in planning order first, so that no more go than have to. The answer is
 * the same whatever span of days a reader is about to plan.
 */
fun ignoredIds(
    tasks: List<SyncTask>, busy: List<TimeSpan>, hours: WorkHours, now: Instant, zone: ZoneId,
    kept: List<Pair<String, TimeSpan>> = emptyList(),
): Set<String> {
    val can = tasks.filter { it.canBeAutoIgnored() && !isInbox(it.tags) }
    val out = can.filter { it.deadlineEpochMillis!! < now.toEpochMilli() }.mapTo(mutableSetOf()) { it.id }
    val rest = can.filter { it.id !in out }
    if (rest.isEmpty()) return out
    val today = now.atZone(zone).toLocalDate()
    val latest = Instant.ofEpochMilli(rest.maxOf { it.deadlineEpochMillis!! }).atZone(zone).toLocalDate()
    val through = maxOf(today, minOf(latest, today.plusDays(MAX_DAYS)))
    val horizon = through.plusDays(1).atStartOfDay(zone).toInstant()
    val parts = PartsPlan(tasks)
    val order = inTaskOrder(parts.dated(tasks), hours.sets.prefer).map { it.id }
    while (true) {
        val plan = layOut(tasks, parts, out, busy, hours, now, through, zone, horizon, kept)
        val late = rest.filter { task ->
            val due = Instant.ofEpochMilli(task.deadlineEpochMillis!!)
            task.id !in out && due < horizon &&
                ((plan.left[task.id] ?: Duration.ZERO) > Duration.ZERO || plan.finished[task.id]?.let { it > due } == true)
        }.mapTo(mutableSetOf()) { it.id }
        if (late.isEmpty()) return out
        out += order.last { it in late }
    }
}

private fun layOut(
    tasks: List<SyncTask>, parts: PartsPlan, ignored: Set<String>, busy: List<TimeSpan>, hours: WorkHours, now: Instant,
    through: LocalDate, zone: ZoneId, previewUntil: Instant, kept: List<Pair<String, TimeSpan>>,
    /** See [pacedTargets]. */
    paced: Map<String, LocalDate> = emptyMap(),
): PlannedDays {
    val today = now.atZone(zone).toLocalDate()
    val open = tasks.filterNot { it.completed }
    val source = mutableMapOf<String, SyncTask>()
    val later = open.filter { it.recurrenceJson != null && !isInbox(it.tags) }.flatMap { task ->
        previews(task, previewUntil, zone, now).onEach { source[it.id] = task }
    }
    val since = now.minus(MISSED_FOR).toEpochMilli()
    val waitedFor = parts.waitedFor(since)
    val released = open.filter {
        !isInbox(it.tags) && it.id !in ignored && it.id !in waitedFor && it.pinned.isEmpty() &&
            parts.deadline(it)?.let { due -> due < since } == true
    }
    val releasedIds = released.mapTo(mutableSetOf()) { it.id }
    val planned = open.filter {
        !isInbox(it.tags) && it.id !in ignored && it.id !in releasedIds && it.id !in parts.held
    } + later
    // A kept block is planned around like a locked time.
    val held = kept.filter { (id, _) -> planned.any { it.id == id } }
    val heldBy = held.groupBy({ it.first }, { it.second })
    fun holding(task: SyncTask) = heldBy[task.id]
        ?.let { task.copy(pinnedBlocksJson = encodePins(task.pinned + it)) } ?: task
    val working = planned.map(::holding)
    // Every locked time is busy, whether or not its task is planned.
    val locking = open.map(::holding) + later.map(::holding)
    val waiting = parts.waits(working)
    fun due(task: SyncTask, deadline: Instant) = task.toDue(deadline, waiting[task.id].orEmpty() - ignored)
    val byId = working.associateBy { it.id }
    val order = inTaskOrder(parts.dated(working), hours.sets.prefer).map { byId.getValue(it.id) }
    // Set hours say when; the device's own day is for when there are none.
    val ownDay = hours.sets.byId(hours.sets.defaultId) == null

    val left = order.associate { it.id to if (it.noOwnWork) Duration.ZERO else it.unpinned() }.toMutableMap()
    val finished = held.groupBy({ it.first }, { it.second.end }).mapValuesTo(mutableMapOf()) { it.value.max() }
    val blocks = held.toMutableList()
    val tree = TaskTree(tasks)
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
        val around = aroundPins(wanted, locking, busy, hours.on(date), date, zone)
        val wanting = around.due.map { it.copy(remaining = minOf(it.remaining, left.getValue(it.id))) }
        val capped = mutableSetOf<String>()
        // A paced task and its subtasks share one day's part, what waits for nothing first.
        val groups = wanting.groupBy { paceRoot(it.id, tree) }
        val allowed = mutableMapOf<String, Duration>()
        for ((root, members) in groups) {
            val target = paced[root]?.takeIf { date <= it } ?: continue
            val task = byId[root] ?: tasks.first { it.id == root }
            // A day with no hours for it takes no share.
            fun works(day: LocalDate, of: SyncTask?) = hours.on(day) > Duration.ZERO &&
                (of == null || hours.sets.windowsFor(of.hoursSpec, of.tags)?.spans(
                    zone, day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant(),
                )?.isEmpty() != true)
            val days = generateSequence(date) { it.plusDays(1) }.takeWhile { it <= target }.count { works(it, task) }
            if (days <= 1) continue
            val mine = order.filter { paceRoot(it.id, tree) == root }
            // Time locked or kept today, and work already logged today, are part of today's share.
            val locked = locking.filter { paceRoot(it.id, tree) == root }.flatMap { it.pinned }
                .filter { it.start.atZone(zone).toLocalDate() == date }
                .fold(Duration.ZERO) { sum, span -> sum + span.duration }
            val done = if (date == today) workedOn(root, tasks, today, zone) else Duration.ZERO
            val remaining = mine.fold(Duration.ZERO) { sum, it -> sum + left.getValue(it.id) }
            val least = members.minOf { it.minBlock }
            var budget = dayShare(remaining + locked + done, days, least) - locked - done
            val ids = members.mapTo(mutableSetOf()) { it.id }
            // One that cannot be placed today takes only what the others leave.
            val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
            val blocked = members.filter { due ->
                due.earliest >= dayEnd || !works(date, byId[due.id]) ||
                    due.after.any { it !in ids && (left[it] ?: Duration.ZERO) > Duration.ZERO }
            }.mapTo(mutableSetOf()) { it.id }
            do {
                val more = members.filter { due -> due.id !in blocked && due.after.any(blocked::contains) }
                blocked += more.map { it.id }
            } while (more.isNotEmpty())
            val turns = members.sortedWith(
                compareBy<Due> { it.id in blocked }.thenBy { member -> member.after.count { it in ids } },
            )
            for (due in turns) {
                val take = if (budget <= Duration.ZERO) Duration.ZERO
                else minOf(due.remaining, maxOf(budget, due.minBlock))
                allowed[due.id] = take
                budget -= take
            }
        }
        val shared = wanting.map { due ->
            val take = allowed[due.id] ?: return@map due
            if (take >= due.remaining) return@map due
            capped += due.id
            due.copy(remaining = take)
        }
        val rest = if (capped.isEmpty()) shared else shared.map {
            if (it.after.any(capped::contains)) it.copy(after = it.after + REST_OF_PACED) else it
        }
        val (due, window) = planningDay(
            rest, hours.sets, date, zone,
            if (ownDay) hours.dayFrom else DAY_FROM, if (ownDay) hours.dayUntil else DAY_UNTIL,
        )
        for ((id, span) in dayPlan(due, window, now, around.busy, zone, hours.sets, limit = around.limit)) {
            blocks += id to span
            left[id] = maxOf(Duration.ZERO, left.getValue(id) - span.duration)
            finished[id] = span.end
        }
        date = date.plusDays(1)
    }
    return PlannedDays(
        blocks, left, finished, planned, source, open.filter { it.id in ignored }, released, parts.deadlines,
    )
}

/** Today's part of [planDays], with the locked times still ahead put back in.
 * Laid out from [asOf]; what has ended by [now] is left off. A later occurrence
 * of a repeat is named by the task that exists. */
fun todayPlan(
    tasks: List<SyncTask>, busy: List<TimeSpan>, hours: WorkHours, now: Instant, zone: ZoneId,
    asOf: Instant = now, kept: List<Pair<String, TimeSpan>> = emptyList(),
    onPlanned: (List<Pair<String, TimeSpan>>) -> Unit = {},
): List<Pair<String, TimeSpan>> {
    val today = now.atZone(zone).toLocalDate()
    val plan = planDays(tasks, busy, hours, asOf, today, zone, kept = kept)
    onPlanned(plan.blocks)
    val mine = plan.blocks
        .filter { it.second.start.atZone(zone).toLocalDate() == today && it.second.end > now }
        .map { (id, span) -> (plan.source[id]?.id ?: id) to span }
        .sortedBy { it.second.start }
    val later = plan.planned.mapNotNull { task -> plan.source[task.id]?.let { task.copy(id = it.id) } }
    return withPins(mine, tasks + later, today, now, zone)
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
    kept: List<Pair<String, TimeSpan>> = emptyList(),
): CalendarPlan {
    val today = now.atZone(zone).toLocalDate()
    val open = tasks.filterNot { it.completed }
    val lastDue = open.mapNotNull { it.deadlineEpochMillis }.maxOrNull()
        ?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: today
    val end = maxOf(through, minOf(lastDue, today.plusDays(MAX_DAYS)), today.plusDays(13))
        .coerceAtMost(today.plusDays(MAX_DAYS))
    val eventBusy = busySpans(events.map { CalendarEvent(it.title, it.span, it.allDay, it.busy, it.travelBefore, it.travelAfter) })
    val days = planDays(
        tasks, eventBusy, hours, now, end, zone, maxOf(through, today).plusDays(1).atStartOfDay(zone).toInstant(),
        kept,
    )
    val left = days.left
    val finished = days.finished
    val source = days.source
    val blocks = days.blocks
    val byId = days.planned.associateBy { it.id }

    val horizon = end.plusDays(1).atStartOfDay(zone).toInstant()
    fun urgency(task: SyncTask, end: Instant): Urgency {
        val deadline = (days.deadlines[task.id] ?: task.deadlineEpochMillis)?.let(Instant::ofEpochMilli)
            ?: return Urgency.ON_TIME
        val last = maxOf(end, finished[task.id] ?: end)
        return when {
            // Or some of it found no time before it was due.
            (left[task.id] ?: Duration.ZERO) > Duration.ZERO && deadline < horizon -> Urgency.LATE
            else -> urgencyOf(last, deadline, hours.sets.bufferDays)
        }
    }

    val items = mutableListOf<CalItem>()
    events.forEach { items += CalItem("e:${it.id}:${it.span.start.toEpochMilli()}", it.title, it.span, it.allDay, event = it) }
    (tasks + days.planned.filter { it.id in source }).forEach { task ->
        task.pinned.forEachIndexed { i, span ->
            items += CalItem(
                "p:${task.id}:$i", task.title, span, task = source[task.id] ?: task, pinned = true,
                done = task.completed, preview = task.id in source,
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
    val unplaced = open.filter { (left[it.id] ?: Duration.ZERO) > Duration.ZERO } + days.released
    return CalendarPlan(items.sortedWith(compareBy<CalItem> { it.span.start }.thenBy { it.key }), unplaced, blocks, days.ignored)
}
