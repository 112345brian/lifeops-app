package com.lifeops.briefing.ui

import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.availability.isAvailable
import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.tasks.partIds
import com.lifeops.briefing.views.BuiltInViews
import com.lifeops.briefing.views.GroupBy
import com.lifeops.briefing.views.PartTaskViews
import com.lifeops.briefing.views.SavedView
import com.lifeops.briefing.views.SortBy
import com.lifeops.briefing.views.Status
import com.lifeops.briefing.views.TaskFilter
import com.lifeops.briefing.views.TaskGroup
import java.time.Instant
import java.time.ZoneId

/* What the phone view of a task's parts shows, and what a swipe there may do. All of it comes
 * from the shared rules and views; nothing is fetched. */

private val OPEN = setOf(Status.BLOCKED, Status.READY, Status.DOING)

private fun views(prefer: Prefer) = PartTaskViews(DefaultPartRules, prefer)

/** The projects still open, by name: tasks that wait for others. */
internal fun wholesWithParts(tasks: List<SyncTask>): List<SyncTask> = tasks
    // The stored links first: asking the rules costs a look at every task.
    .filter {
        !it.completed && (it.partIds.isNotEmpty() || dependencyIds(it.dependenciesJson).isNotEmpty()) &&
            DefaultPartRules.parts(it.id, tasks).isNotEmpty()
    }
    .sortedWith(compareBy<SyncTask, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.id })

/** Every column of the board, empty ones too, holding the parts of [whole] at any depth. */
internal fun partsBoard(
    whole: String, tasks: List<SyncTask>, prefer: Prefer, now: Instant, zone: ZoneId,
): Map<Status, List<SyncTask>> {
    val view = BuiltInViews.BOARD.copy(filter = TaskFilter(partOf = whole))
    val groups = views(prefer).apply(view, tasks, now, zone).associate { it.title to it.tasks }
    return Status.entries.associateWith { groups[it.label].orEmpty() }
}

/** The parts of [whole] that can be worked on now, in the order tasks are listed. */
internal fun nextActions(
    whole: String, tasks: List<SyncTask>, prefer: Prefer, now: Instant, zone: ZoneId,
): List<SyncTask> {
    val view = SavedView("parts:next", "Next", TaskFilter(partOf = whole, statuses = setOf(Status.READY, Status.DOING)))
    return views(prefer).apply(view, tasks, now, zone).flatMap { it.tasks }
        .filter { isAvailable(it.earliestStartEpochMillis, now.toEpochMilli()) }
}

/** The open parts of [whole] that have a due date, by day. */
internal fun partsAgenda(
    whole: String, tasks: List<SyncTask>, prefer: Prefer, now: Instant, zone: ZoneId,
): List<TaskGroup> {
    val view = SavedView(
        "parts:agenda", "Agenda", TaskFilter(partOf = whole, hasDue = true, statuses = OPEN),
        group = GroupBy.DUE_DAY, sort = SortBy.DUE,
    )
    return views(prefer).apply(view, tasks, now, zone)
}

/** Whether a swipe may move [id] into Done: it is open, its start time has come and nothing
 * blocks it, be that a task, a part, its turn or something outside the list. */
internal fun canSwipeDone(id: String, tasks: List<SyncTask>, now: Long): Boolean {
    val task = tasks.find { it.id == id } ?: return false
    return !task.completed && isAvailable(task.earliestStartEpochMillis, now) &&
        DefaultPartRules.blockers(id, tasks).isEmpty()
}
