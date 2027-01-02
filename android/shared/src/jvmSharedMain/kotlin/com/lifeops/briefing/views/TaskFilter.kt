package com.lifeops.briefing.views

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.DefaultPartRules
import java.time.Instant
import java.time.ZoneId

/* One filter, group and sort for desktop, phone and MCP, with saved views (issue #25).
 * "Project" (has parts) and "Milestone" (due, waits for something, no work) are filters:
 * nothing stores what kind of thing a task is. */

/** Worked out from a task and what blocks it, never stored. */
enum class Status(val label: String) { BLOCKED("Blocked"), READY("Ready"), DOING("Doing"), DONE("Done") }

/** What a task must have to be shown. A null or empty condition asks nothing; all others must hold. */
data class TaskFilter(
    /** Any one of these. */
    val tags: Set<String> = emptySet(),
    val statuses: Set<Status> = emptySet(),
    val priorities: Set<Int> = emptySet(),
    val hasParts: Boolean? = null,
    val hasDue: Boolean? = null,
    val waits: Boolean? = null,
    val noOwnWork: Boolean? = null,
    val repeats: Boolean? = null,
    /** Only parts of this task, at any depth. */
    val partOf: String? = null,
    /** Words in the title. */
    val text: String = "",
    /** Only tasks with no tag. */
    val untagged: Boolean = false,
)

/** What the filter asks of the tags alone. */
fun TaskFilter.holdsTags(held: List<String>): Boolean =
    (tags.isEmpty() || held.any { it in tags }) && (!untagged || held.isEmpty())

enum class GroupBy { NONE, STATUS, TAG, PRIORITY, DUE_DAY, WHOLE }

enum class SortBy { HAND, DUE, PRIORITY, TITLE, CREATED, COMPLETED }

data class SavedView(
    val id: String,
    val name: String,
    val filter: TaskFilter = TaskFilter(),
    val group: GroupBy = GroupBy.NONE,
    val sort: SortBy = SortBy.HAND,
    val descending: Boolean = false,
)

/** [title] is empty for [GroupBy.NONE]. */
data class TaskGroup(val title: String, val tasks: List<SyncTask>)

interface TaskViews {
    fun status(task: SyncTask, tasks: List<SyncTask>, now: Instant): Status

    /** The tasks of [view] in its groups and order; no empty group. A task with several tags or
     * wholes appears under each. The same input gives the same answer on every device. */
    fun apply(view: SavedView, tasks: List<SyncTask>, now: Instant, zone: ZoneId): List<TaskGroup>
}

/**
 * The views the user saved, shared by all devices. Keep them among the synced settings (the
 * keys of `hourOp`, such as "view:<id>"): no table or operation type is needed.
 */
interface SavedViewStore {
    /** By name. */
    fun all(): List<SavedView>

    /** Adds the view, or replaces the one with its id. */
    fun save(view: SavedView)

    /** Does nothing for an unknown id. */
    fun delete(id: String)
}

/** [PartTaskViews] over the app's rules. It throws until issue #23 has written those, and its
 * [SortBy.HAND] assumes the default preference: make a [PartTaskViews] with the user's. */
object DefaultTaskViews : TaskViews by PartTaskViews(DefaultPartRules)
