package com.lifeops.briefing.scheduling

import com.lifeops.briefing.calendar.pinned
import com.lifeops.briefing.calendar.ignoredIds
import com.lifeops.briefing.calendar.planDays
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Whether each open task with a deadline fits. Lateness is what [planDays] shows:
 * a task that priority order, the day's hours or a wait pushes past its due time
 * says so, and one the plan finishes in time is not called short. An auto-ignored
 * task (see [ignoredIds]) takes no time from anything else; Inbox tasks get none.
 * One held by a wait outside the list (see [PartsPlan.held]) has a verdict only
 * once it is overdue.
 */
fun syncFits(
    tasks: List<SyncTask>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): Map<String, Fit> {
    val ignored = ignoredIds(tasks, busy, hours, now, zone)
    val parts = PartsPlan(tasks)
    val verdicts = agreeing(
        fits(owedTasks(tasks, ignored, parts), now, hours, zone, busy), tasks, parts, ignored, hours, now, zone, busy,
    )
    val overdueHeld = tasks.filter {
        it.id in parts.held && it.id !in ignored && !isInbox(it.tags) &&
            parts.deadline(it)?.let { due -> due < now.toEpochMilli() } == true
    }.associate {
        val needed = Duration.ofMillis(it.plannedMillis)
        it.id to Fit(needed.negated(), needed, overdue = true)
    }
    return verdicts + overdueHeld + tasks.filter { it.id in ignored }.associate {
        val overdue = it.deadlineEpochMillis!! < now.toEpochMilli()
        // One not yet due needs nothing, so that nothing calls it short or tight.
        val needed = if (overdue) Duration.ofMillis(it.plannedMillis) else Duration.ZERO
        it.id to Fit(Duration.ZERO, needed, overdue = overdue, ignored = true)
    }
}

/** As far ahead as the plan is compared with; see [planDays]. */
private const val COMPARED_DAYS = 120L
private const val LOOK_PAST_DAYS = 14L

/** [verdicts] by capacity, corrected to what the plan does. */
private fun agreeing(
    verdicts: Map<String, Fit>, tasks: List<SyncTask>, parts: PartsPlan, ignored: Set<String>,
    hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan>,
): Map<String, Fit> {
    val open = tasks.filter { it.remainingDurationMillis > 0 && !isInbox(it.tags) }
    val byId = open.associateBy { it.id }
    val followers = mutableMapOf<String, MutableList<String>>()
    val waits = parts.waits(tasks)
    waits.forEach { (id, before) -> before.forEach { followers.getOrPut(it) { mutableListOf() } += id } }
    val due = mutableMapOf<String, Instant?>()
    // A task is also owed by whatever waits for it. Remembered first, so that a loop ends.
    fun owed(id: String): Instant? {
        if (id in due) return due[id]
        val own = byId[id]?.let(parts::deadline)?.let(Instant::ofEpochMilli)
        due[id] = own
        return (listOfNotNull(own) + followers[id].orEmpty().mapNotNull(::owed)).minOrNull().also { due[id] = it }
    }
    val today = now.atZone(zone).toLocalDate()
    val last = verdicts.keys.mapNotNull(::owed).maxOrNull()?.atZone(zone)?.toLocalDate() ?: return verdicts
    // Some days on, to say how late the late ones are.
    val through = minOf(maxOf(today, last).plusDays(LOOK_PAST_DAYS), today.plusDays(COMPARED_DAYS))
    val plan = planDays(tasks, busy, hours, now, through, zone, ignored = ignored)
    val horizon = through.plusDays(1).atStartOfDay(zone).toInstant()

    return verdicts.mapValues { (id, verdict) ->
        val task = byId[id] ?: return@mapValues verdict
        val deadline = owed(id) ?: return@mapValues verdict
        if (verdict.overdue || deadline >= horizon) return@mapValues verdict
        // A task with no work of its own is done when what it is planned after is.
        val counted = if (task.noOwnWork) listOf(id) + waits[id].orEmpty() else listOf(id)
        val unplaced = counted.fold(Duration.ZERO) { sum, other -> sum + (plan.left[other] ?: Duration.ZERO) }
        val pinned = counted.flatMap { byId[it]?.pinned.orEmpty() }
        val end = (counted.mapNotNull { plan.finished[it] } + pinned.map { it.end }).maxOrNull()
        @Suppress("NAME_SHADOWING")
        val verdict = verdict.copy(finish = end)
        // Behind a task that is late, as much as by itself.
        val behind = followers[id].orEmpty().mapNotNull { verdicts[it] }.any { it.short }
        val late = unplaced > Duration.ZERO || end != null && end > deadline
        if (!late) {
            if (!verdict.short || behind) verdict
            else verdict.copy(spare = Duration.ZERO, lateDays = null, move = null)
        } else {
            val over = plan.blocks.filter { it.first in counted }.map { it.second }.plus(pinned)
                .fold(unplaced) { sum, span ->
                    sum + maxOf(Duration.ZERO, Duration.between(maxOf(span.start, deadline), span.end))
                }
            val days = if (unplaced > Duration.ZERO) null else maxOf(
                1L, ChronoUnit.DAYS.between(deadline.minusMillis(1).atZone(zone).toLocalDate(), end!!.atZone(zone).toLocalDate()),
            )
            if (verdict.short) verdict.copy(lateDays = days ?: verdict.lateDays)
            else verdict.copy(spare = over.negated(), lateDays = days, move = null)
        }
    }
}

/** What makes each short task short; see [shortLimits]. */
fun syncLimits(
    tasks: List<SyncTask>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan>, verdicts: Map<String, Fit>,
): Map<String, Limit> {
    val owed = owedTasks(tasks, ignoredIds(tasks, busy, hours, now, zone))
    // A limit is only named where the time itself is short, not where the order is the cause.
    val capacity = fits(owed, now, hours, zone, busy).filter { verdicts[it.key]?.short == true }
    return shortLimits(owed, now, hours, zone, busy, capacity)
}

/** The coming days' load over the open tasks; see [dayLoads]. */
fun syncDayLoads(
    tasks: List<SyncTask>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): List<DayLoad> = dayLoads(owedTasks(tasks, ignoredIds(tasks, busy, hours, now, zone)), now, hours, zone, busy)

/** Every open task that takes time; one without a deadline is owed at no time. */
internal fun owedTasks(tasks: List<SyncTask>, ignored: Set<String>, parts: PartsPlan = PartsPlan(tasks)): List<Due> {
    val waiting = parts.waits(tasks)
    val unplanned = tasks.filter { it.id in ignored || it.id in parts.held || isInbox(it.tags) }
        .mapTo(mutableSetOf()) { it.id }
    return tasks.filter { it.remainingDurationMillis > 0 && it.id !in unplanned }.map { task ->
        task.toDue(
            parts.deadline(task)?.let(Instant::ofEpochMilli) ?: Instant.MAX, waiting[task.id].orEmpty() - unplanned,
        )
    }
}

private fun syncTaskOrder(prefer: Prefer): Comparator<SyncTask> =
    taskOrder<SyncTask>(prefer, { it.remainingDurationMillis == 0L }, { it.priority }, { it.deadlineEpochMillis }).thenBy { it.id }

/** [tasks] in the order every list and planner uses: automatic, then what was moved
 * by hand. Give every task, and filter afterwards, so that places hold. */
fun inTaskOrder(tasks: List<SyncTask>, prefer: Prefer): List<SyncTask> = arranged(
    tasks.sortedWith(syncTaskOrder(prefer)),
    { it.id }, { it.remainingDurationMillis == 0L }, { listGroup(it.priority) }, { it.placedAfter },
)

/** The first open tasks in the order listed, once the user has moved any; else none. */
fun handOrder(tasks: List<SyncTask>, prefer: Prefer): List<SyncTask> {
    val open = inTaskOrder(tasks, prefer).filter { it.remainingDurationMillis > 0 }
        .sortedByDescending { listGroup(it.priority) }
    return if (open.none { it.placedAfter != null }) emptyList() else open.take(10)
}

/** The heading a task is listed under. */
fun listGroup(priority: Int): Int = priority.coerceIn(PRIORITY_LOW, PRIORITY_ASAP)

/** The changes that move [moved] between [above] and [below] in [listed], the open tasks
 * as listed, top to bottom; [priority] is the heading it was dropped under. */
fun moveChanges(
    listed: List<SyncTask>, moved: String, above: String?, below: String?, priority: Int,
): Map<String, (SyncTask) -> SyncTask> {
    val task = listed.find { it.id == moved } ?: return emptyMap()
    val kept = listed.mapNotNull { row -> row.placedAfter?.let { row.id to it } }.toMap()
    val places = movedPlaces(listed.map { it.id }, moved, above, below, kept)
    val changes = places.mapValuesTo(mutableMapOf<String, (SyncTask) -> SyncTask>()) { (_, place) ->
        { it: SyncTask -> it.copy(placedAfter = place) }
    }
    if (listGroup(task.priority) != priority) {
        val place = places[moved] ?: task.placedAfter
        changes[moved] = { it.copy(priority = priority, placedAfter = place) }
    }
    return changes
}
