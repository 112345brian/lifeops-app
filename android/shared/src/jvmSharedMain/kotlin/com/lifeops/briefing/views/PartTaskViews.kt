package com.lifeops.briefing.views

import com.lifeops.briefing.tasks.taskTree
import com.lifeops.briefing.tasks.routine
import com.lifeops.briefing.data.isRepeating
import com.lifeops.briefing.isDone
import com.lifeops.briefing.items
import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.scheduling.inTaskOrder
import com.lifeops.briefing.scheduling.listGroup
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.PartRules
import com.lifeops.briefing.ui.PRIORITIES
import com.lifeops.briefing.ui.matchesSearch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val NO_TAG = "No tag"
private const val NO_DUE = "No due date"
private const val NOT_A_PART = "Not a part"

private val DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.US)

/**
 * The one filter, group and sort. What blocks a task and what its parts are come from [rules];
 * [prefer] is the user's setting, which [SortBy.HAND] and every tie follow.
 *
 * A sort has a natural direction (soonest due, most urgent, A to Z, oldest), which
 * [SavedView.descending] turns round. Tasks without the sorted value are last either way.
 */
class PartTaskViews(private val rules: PartRules, private val prefer: Prefer = Prefer.PRIORITY) : TaskViews {

    override fun status(task: SyncTask, tasks: List<SyncTask>, now: Instant): Status = when {
        task.completed -> Status.DONE
        rules.blockers(task.id, tasks).isNotEmpty() -> Status.BLOCKED
        started(task) || rules.allParts(task.id, tasks).any { it.completed || started(it) } -> Status.DOING
        else -> Status.READY
    }

    override fun apply(view: SavedView, tasks: List<SyncTask>, now: Instant, zone: ZoneId): List<TaskGroup> {
        val statuses = HashMap<String, Status>()
        fun statusOf(task: SyncTask) = statuses.getOrPut(task.id) { status(task, tasks, now) }

        // Ordered over every task before filtering, so that places moved by hand hold.
        val shown = sorted(inTaskOrder(tasks, prefer).filter(matcher(view.filter, tasks, ::statusOf)), view)
        if (shown.isEmpty()) return emptyList()
        return when (view.group) {
            GroupBy.NONE -> listOf(TaskGroup("", shown))
            GroupBy.STATUS -> {
                val by = shown.groupBy(::statusOf)
                Status.entries.mapNotNull { status -> by[status]?.let { TaskGroup(status.label, it) } }
            }
            GroupBy.PRIORITY -> {
                val by = shown.groupBy { listGroup(it.priority) }
                PRIORITIES.mapNotNull { (priority, label) -> by[priority]?.let { TaskGroup(label, it) } }
            }
            GroupBy.DUE_DAY -> {
                val by = shown.groupBy { task -> task.deadlineEpochMillis?.let { day(it, zone) } }
                by.keys.filterNotNull().sorted().map { TaskGroup(DAY.format(it), by.getValue(it)) } +
                    listOfNotNull(by[null]?.let { TaskGroup(NO_DUE, it) })
            }
            GroupBy.TAG -> {
                val tags = shown.flatMap { it.tags }.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER.thenBy { it })
                tags.map { tag -> TaskGroup(tag, shown.filter { tag in it.tags }) } +
                    rest(NO_TAG, shown.filter { it.tags.isEmpty() })
            }
            GroupBy.WHOLE -> {
                val wholes = shown.associate { it.id to rules.wholes(it.id, tasks) }
                val groups = wholes.values.flatten().distinctBy { it.id }
                    .sortedWith(compareBy<SyncTask, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.id })
                groups.map { whole ->
                    TaskGroup(whole.title, shown.filter { task -> wholes.getValue(task.id).any { it.id == whole.id } })
                } + rest(NOT_A_PART, shown.filter { wholes.getValue(it.id).isEmpty() })
            }
        }
    }

    private fun matcher(filter: TaskFilter, tasks: List<SyncTask>, statusOf: (SyncTask) -> Status): (SyncTask) -> Boolean {
        val ids = tasks.mapTo(HashSet()) { it.id }
        val under = filter.partOf?.let { whole -> rules.allParts(whole, tasks).mapTo(HashSet()) { it.id } }
        val words = filter.text.replace("\u0000", "")
        // The cheap conditions first: parts and status are asked of the rules.
        return { task ->
            // A switched-off routine's open task is in no view.
            (task.completed || task.routine?.off != true) &&
                filter.holdsTags(task.tags) &&
                (filter.priorities.isEmpty() || listGroup(task.priority) in filter.priorities) &&
                asked(filter.hasDue) { task.deadlineEpochMillis != null } &&
                asked(filter.noOwnWork) { task.noOwnWork } &&
                asked(filter.repeats) { task.isRepeating } &&
                // What it was set to wait for, met or not: a milestone stays one when it is ready.
                asked(filter.waits) {
                    !task.waitingOn.isNullOrBlank() || taskTree(tasks).links(task.id).any { it in ids }
                } &&
                matchesSearch(words, task.title, null, null) &&
                (under == null || task.id in under) &&
                asked(filter.hasParts) { rules.parts(task.id, tasks).isNotEmpty() } &&
                (filter.statuses.isEmpty() || statusOf(task) in filter.statuses)
        }
    }

    /** [ordered] stays as the order among equals. */
    private fun sorted(ordered: List<SyncTask>, view: SavedView): List<SyncTask> = when (view.sort) {
        SortBy.HAND -> if (view.descending) ordered.asReversed() else ordered
        SortBy.DUE -> by(ordered, view.descending) { it.deadlineEpochMillis }
        SortBy.PRIORITY -> by(ordered, view.descending) { -listGroup(it.priority) }
        SortBy.TITLE -> by(ordered, view.descending) { it.title.lowercase(Locale.ROOT) }
        SortBy.CREATED -> by(ordered, view.descending) { it.createdAtEpochMillis }
        SortBy.COMPLETED -> by(ordered, view.descending) { it.completedAtEpochMillis }
    }

    private fun <K : Comparable<K>> by(tasks: List<SyncTask>, descending: Boolean, key: (SyncTask) -> K?): List<SyncTask> {
        val values: Comparator<K> = if (descending) reverseOrder() else naturalOrder()
        return tasks.sortedWith { a, b -> nullsLast(values).compare(key(a), key(b)) }
    }

    private fun asked(wanted: Boolean?, actual: () -> Boolean) = wanted == null || wanted == actual()

    /** Work has been put in: time on it, or a step or item ticked. */
    private fun started(task: SyncTask) = task.spentDurationMillis > 0 || items(task).any { isDone(it, task) }

    private fun day(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

    private fun rest(title: String, tasks: List<SyncTask>) =
        if (tasks.isEmpty()) emptyList() else listOf(TaskGroup(title, tasks))
}
