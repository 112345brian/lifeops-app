package com.lifeops.briefing.ui

import com.lifeops.briefing.scheduling.listGroup
import com.lifeops.briefing.scheduling.moveChanges
import com.lifeops.briefing.scheduling.reordered
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.taste.Choice
import com.lifeops.briefing.taste.Decided
import com.lifeops.briefing.taste.choiceFrom
import java.time.ZoneId

/* The task list on the phone and the computer: its sections, and what a drag changes. */

private val HEADINGS: List<Pair<Int, String>> = PRIORITIES.map { (group, name) ->
    group to when (group) {
        2 -> "Do $name"
        0 -> name
        else -> "$name priority"
    }
}

data class TaskSections(
    /** Every open task by priority, whatever list is shown: moves are worked out over all. */
    val listed: List<SyncTask>,
    /** The headed, movable part of the list shown. */
    val rows: List<ListRow>,
    /** Not yet available, or waiting: soonest first. */
    val upcoming: List<SyncTask>,
    val finished: List<SyncTask>,
)

/** [ordered] in the order tasks are listed, split for [view]. */
fun taskSections(ordered: List<SyncTask>, view: TaskView, available: (SyncTask) -> Boolean): TaskSections {
    val (now, upcoming) = ordered.partition { it.completed || available(it) }
    val (open, done) = now.partition { !it.completed }
    val listed = HEADINGS.flatMap { (group, _) -> open.filter { listGroup(it.priority) == group } }
    val rows = HEADINGS.flatMap { (group, title) ->
        val under = listed.filter { listGroup(it.priority) == group && view.holds(it) }
        if (under.isEmpty()) emptyList()
        else listOf(ListRow.Heading(group, title)) + under.map { ListRow.Open(it.id) }
    }
    return TaskSections(
        listed, rows, upcoming.filter(view::holds).sortedBy { it.earliestStartEpochMillis }, done.filter(view::holds),
    )
}

/** What a drag changes, and the due date it would change if agreed. */
class Crossing(
    val moved: String,
    val changes: Map<String, (SyncTask) -> SyncTask>,
    val choice: Choice?,
    val due: DueChange?,
) {
    /** [changes] with the due date changed too. */
    fun withDue(zone: ZoneId): Map<String, (SyncTask) -> SyncTask> =
        due?.let { withDueChange(changes, moved, it, zone) } ?: changes
}

fun crossing(listed: List<SyncTask>, drop: Drop, now: Long): Crossing = Crossing(
    drop.moved,
    moveChanges(listed, drop.moved, drop.above, drop.below, drop.group),
    choiceFrom(Decided.MOVED, drop.moved, listed, reordered(listed.map { it.id }, drop.moved, drop.above, drop.below), now),
    crossedDue(listed, drop),
)

/** [picked] with every row of [shown] from [anchor] to [to], or just [to] where there is no run. */
fun rangePicked(shown: List<String>, picked: Set<String>, anchor: String?, to: String): Set<String> {
    val from = shown.indexOf(anchor)
    val end = shown.indexOf(to)
    return if (from < 0 || end < 0) picked + to else picked + shown.subList(minOf(from, end), maxOf(from, end) + 1)
}
