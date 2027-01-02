package com.lifeops.briefing.ui

import com.lifeops.briefing.tasks.routine
import com.lifeops.briefing.tasks.skippedDays
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.Urgency
import com.lifeops.briefing.calendar.rowUrgency
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.data.dueAt
import com.lifeops.briefing.data.withLead
import com.lifeops.briefing.scheduling.listGroup
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tags.PRIORITY_PICKED
import com.lifeops.briefing.tags.cleanTag
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.tasks.PartRules
import com.lifeops.briefing.views.Status
import com.lifeops.briefing.views.TaskFilter
import com.lifeops.briefing.views.holdsTags
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/* What the task views show and change, the same on phone and computer. */

/** One of the places tasks are listed. [key] is what is saved to come back to it. */
sealed class TaskView(val key: String, val title: String) {
    data object Inbox : TaskView("inbox", "Inbox")
    data object All : TaskView("all", "All tasks")
    data object Completed : TaskView("done", "Completed")
    data class Named(val name: String) : TaskView(LIST + name, name)

    fun holds(task: SyncTask): Boolean =
        holds(task.tags, task.completed) && (task.completed || task.routine?.off != true)

    fun holds(tags: List<String>, completed: Boolean): Boolean =
        viewFilter.holdsTags(tags) && (completed || Status.DONE !in viewFilter.statuses)

    /** The tag a task added here gets when none is chosen. */
    val newTag: String? get() = (this as? Named)?.name

    companion object {
        private const val LIST = "list:"
        fun of(key: String): TaskView = when {
            key == Inbox.key -> Inbox
            key == Completed.key -> Completed
            key.startsWith(LIST) -> Named(key.removePrefix(LIST))
            else -> All
        }
    }
}

/** The shared filter behind a list, so that it holds the same tasks wherever it is asked for. */
val TaskView.viewFilter: TaskFilter
    get() = when (this) {
        TaskView.Inbox -> TaskFilter(untagged = true)
        TaskView.All -> TaskFilter()
        TaskView.Completed -> TaskFilter(statuses = setOf(Status.DONE))
        is TaskView.Named -> TaskFilter(tags = setOf(name))
    }

/** Not asked of the user now: a switched-off routine, or a repeat skipped [today]. */
fun SyncTask.setAside(today: LocalDate): Boolean =
    !completed && (routine?.off == true || today in skippedDays())

/** How long a list row says [task] takes. One with no work of its own stores only a
 * placeholder estimate, so it says nothing. */
fun rowDuration(task: SyncTask): String? =
    if (task.completed || task.noOwnWork) null else durationWords(task.remainingDurationMillis)

/** "Blocked: ..." with every reason, for a list row; null when nothing holds [task] back. */
fun blockedWords(task: SyncTask, tasks: List<SyncTask>, rules: PartRules = DefaultPartRules): String? {
    val blockers = rules.blockers(task.id, tasks)
    if (blockers.isEmpty()) return null
    // To a row, an open part is something else it waits for; one task is named once.
    val waits = blockers.mapNotNull {
        when (it) {
            is Blocker.OpenPart -> it.id
            is Blocker.WaitsFor -> it.id
            else -> null
        }
    }.distinct()
    val after = blockers.filterIsInstance<Blocker.EarlierPart>().map { it.id }.distinct() - waits.toSet()
    val titles = tasks.associate { it.id to it.title }
    val reasons = listOfNotNull(
        waits.takeIf { it.isNotEmpty() }?.let { ids -> "waiting for " + ids.joinToString(", ") { titles[it] ?: it } },
    ) + after.map { "after ${titles[it] ?: it}" } +
        blockers.filterIsInstance<Blocker.WaitingOn>().map { "waiting on ${it.text}" }
    return "Blocked: " + reasons.joinToString("; ")
}

fun tagNames(tasks: List<SyncTask>): List<String> = tasks.flatMap { it.tags }.distinct().sorted()

/** The due date a dragged task would take; null [due] removes it. */
data class DueChange(val due: Long?)

/** What [drop] asks of the due date, or null when it keeps the order of due dates,
 * or moves the task to another priority, which is the change the user made. */
fun crossedDue(listed: List<SyncTask>, drop: Drop): DueChange? {
    val task = listed.find { it.id == drop.moved } ?: return null
    if (listGroup(task.priority) != drop.group) return null
    fun mate(id: String?) = listed.find { it.id == id }?.takeIf { listGroup(it.priority) == drop.group }
    fun key(of: SyncTask) = of.deadlineEpochMillis ?: Long.MAX_VALUE
    val above = mate(drop.above)
    val below = mate(drop.below)
    return when {
        above != null && key(task) < key(above) -> DueChange(above.deadlineEpochMillis)
        below != null && key(task) > key(below) -> DueChange(below.deadlineEpochMillis)
        else -> null
    }
}

/** [changes] to the order, with the moved task's due date changed too. */
fun withDueChange(
    changes: Map<String, (SyncTask) -> SyncTask>, moved: String, change: DueChange, zone: ZoneId,
): Map<String, (SyncTask) -> SyncTask> {
    val order = changes[moved]
    return changes + (moved to { task: SyncTask -> (order?.invoke(task) ?: task).dueAt(change.due, zone) })
}

/** What can be done to several tasks at once. */
sealed interface Bulk {
    data object Complete : Bulk
    data object Delete : Bulk
    /** Adds [name] to each; null takes all their tags off. */
    data class Tag(val name: String?) : Bulk
    data class Priority(val priority: Int) : Bulk
    /** Null removes the due date. */
    data class DueOn(val date: LocalDate?) : Bulk
    /** Null means now. */
    data class StartAt(val at: Long?) : Bulk

    /** The change to one task, or null for finishing and deleting, which have their own commands. */
    fun edit(zone: ZoneId, now: Long): ((SyncTask) -> SyncTask)? = when (this) {
        Complete, Delete -> null
        is Tag -> { task ->
            val tag = cleanTag(name)
            task.copy(tags = if (tag == null) emptyList() else (task.tags + tag).distinct())
        }
        is Priority -> { task ->
            task.copy(
                priority = priority, prioritySource = PRIORITY_PICKED,
                placedAfter = task.placedAfter.takeIf { priority == task.priority },
            )
        }
        is DueOn -> { task ->
            val time = task.deadlineEpochMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalTime() }
                ?: LocalTime.of(23, 59)
            task.dueAt(date?.atTime(time)?.atZone(zone)?.toInstant()?.toEpochMilli(), zone)
        }
        is StartAt -> { task ->
            task.copy(
                earliestStartEpochMillis = at ?: minOf(now, task.earliestStartEpochMillis),
                recurrenceJson = withLead(task.recurrenceJson, at, task.deadlineEpochMillis, zone),
            )
        }
    }
}

/** [ids] that exist, each after any of the others it waits for, so all can be finished. */
fun inFinishOrder(ids: Collection<String>, tasks: List<SyncTask>): List<String> {
    val byId = tasks.associateBy { it.id }
    val wanted = ids.toSet()
    val seen = HashSet<String>()
    val out = ArrayList<String>()
    fun visit(id: String) {
        val task = byId[id] ?: return
        if (!seen.add(id)) return
        dependencyIds(task.dependenciesJson).filter { it in wanted }.forEach(::visit)
        out += id
    }
    ids.forEach(::visit)
    return out
}

/** Tasks with every word of [query] in the title, notes or location; open ones first. */
fun searchTasks(tasks: List<SyncTask>, query: String): List<SyncTask> {
    val words = query.replace("\u0000", "")
    if (words.isBlank()) return emptyList()
    return tasks.filter { task ->
        matchesSearch(words, task.title, task.tags.joinToString(" ") { "#$it" }, listOfNotNull(task.notes, task.location).joinToString("\n"))
    }.sortedBy { it.completed }
}

/**
 * Events with every word of [query] in the title or location: those not over yet soonest
 * first, then past ones latest first. A repeating event is listed once.
 */
fun searchEvents(events: List<CalEvent>, query: String, now: Instant): List<CalEvent> {
    val words = query.replace("\u0000", "")
    if (words.isBlank()) return emptyList()
    val (coming, past) = events.filter { matchesSearch(words, it.title, null, it.location) }
        .sortedBy { it.span.start }.partition { it.span.end > now }
    return (coming + past.asReversed()).distinctBy { if (it.repeats) "${it.calendarId} ${it.title}" else it.id }
}

enum class DueTone { LATE, TIGHT, FITS, NONE }

/** [fit] is null when no time was planned for the task; see [rowUrgency]. */
fun dueTone(done: Boolean, due: Long?, now: Long, fit: Fit?, bufferDays: Int): DueTone =
    when (rowUrgency(done, due, now, fit, bufferDays)) {
        Urgency.LATE -> DueTone.LATE
        Urgency.SOON -> DueTone.TIGHT
        Urgency.ON_TIME -> DueTone.FITS
        null -> DueTone.NONE
    }
