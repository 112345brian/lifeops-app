package com.lifeops.briefing.scheduling

import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.ZoneId

/** Whether each open task with a deadline fits. */
fun syncFits(
    tasks: List<SyncTask>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): Map<String, Fit> = fits(owedTasks(tasks), now, hours, zone, busy)

/** What makes each short task short; see [shortLimits]. */
fun syncLimits(
    tasks: List<SyncTask>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan>, verdicts: Map<String, Fit>,
): Map<String, Limit> = shortLimits(owedTasks(tasks), now, hours, zone, busy, verdicts)

/** The coming days' load over the open tasks; see [dayLoads]. */
fun syncDayLoads(
    tasks: List<SyncTask>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): List<DayLoad> = dayLoads(owedTasks(tasks), now, hours, zone, busy)

/** Every open task as work to place; one without a deadline is owed at no time. */
internal fun owedTasks(tasks: List<SyncTask>): List<Due> {
    val waiting = waitingOn(tasks)
    return tasks.filter { it.remainingDurationMillis > 0 }.map { task ->
        task.toDue(task.deadlineEpochMillis?.let(Instant::ofEpochMilli) ?: Instant.MAX, waiting[task.id].orEmpty())
    }
}

private fun syncTaskOrder(fits: Map<String, Fit>): Comparator<SyncTask> =
    taskOrder<SyncTask>(fits, { it.id }, { it.remainingDurationMillis == 0L }, { it.priority }, { it.deadlineEpochMillis }).thenBy { it.id }

/** [tasks] in the order every list and planner uses: automatic, then what was moved
 * by hand. Give every task, and filter afterwards, so that places hold. */
fun inTaskOrder(tasks: List<SyncTask>, fits: Map<String, Fit>): List<SyncTask> = arranged(
    tasks.sortedWith(syncTaskOrder(fits)),
    { it.id }, { it.remainingDurationMillis == 0L }, { listGroup(it.priority) }, { it.placedAfter },
)

/** The first open tasks in the order listed, once the user has moved any; else none. */
fun handOrder(tasks: List<SyncTask>, fits: Map<String, Fit>): List<SyncTask> {
    val open = inTaskOrder(tasks, fits).filter { it.remainingDurationMillis > 0 }
        .sortedByDescending { listGroup(it.priority) }
    return if (open.none { it.placedAfter != null }) emptyList() else open.take(10)
}

/** The heading a task is listed under. */
fun listGroup(priority: Int): Int = priority.coerceIn(0, PRIORITY_ASAP)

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
