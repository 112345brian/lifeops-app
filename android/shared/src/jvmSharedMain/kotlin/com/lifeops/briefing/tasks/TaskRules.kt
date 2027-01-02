package com.lifeops.briefing.tasks

import java.time.Instant
import com.lifeops.briefing.sync.daysJson
import com.lifeops.briefing.sync.dayEntries
import com.lifeops.briefing.data.doneDays
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.availability.completedAs
import com.lifeops.briefing.data.isUntouchedSuccessor
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.data.nextInstanceId
import com.lifeops.briefing.sync.SyncTask
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

/* The rules every device writes a task by. */

private const val MAX_TITLE = 500

/** A title as it is stored: no NULs, trimmed, not overlong. Throws for a blank one. */
fun cleanTitle(title: String): String = title.replace("\u0000", "").trim().take(MAX_TITLE)
    .also { require(it.isNotEmpty()) { "A title is needed" } }

/** "2027-01-04" means by the end of that day; "2027-01-04 17:00" or with a T, then.
 * Throws for anything else. */
fun parseDueAt(text: String): LocalDateTime = try {
    val value = text.trim()
    if (value.length == 10) LocalDate.parse(value).atTime(23, 59) else LocalDateTime.parse(value.replace(' ', 'T'))
} catch (e: DateTimeParseException) {
    throw IllegalArgumentException("Due must look like 2027-01-04 or 2027-01-04 17:00")
}

/**
 * [all] with task [id] finished or reopened: finishing a repeating task makes the
 * next one, and reopening takes back a next one nobody touched. Throws for an
 * unknown task, and for one that may not be finished yet.
 *
 * Finishing a task finishes every open subtask below it; ask first, see
 * [openPartsQuestion]. Finishing the last open subtask finishes a parent with no work of its
 * own. All that one call finishes is stamped [now], and reopening the task reopens exactly
 * that.
 */
fun completedWithRepeat(
    all: List<SyncTask>, id: String, completed: Boolean, now: Long, zone: ZoneId = ZoneId.systemDefault(),
): List<SyncTask> {
    val task = requireNotNull(all.find { it.id == id }) { "No such task" }
    val tree = TaskTree(all)
    if (completed == task.completed) return all.map { if (it.id == id) task.completedAs(completed, now, all) else it }
    return settled(if (completed) finished(all, task, tree, now, zone) else reopened(all, task, tree, now, zone))
}

private fun finished(
    all: List<SyncTask>, task: SyncTask, tree: TaskTree, now: Long, zone: ZoneId,
): List<SyncTask> {
    // Checked before anything below it changes.
    val done = task.completedAs(true, now, all)
    val below = tree.descendants(task.id).mapNotNull(tree.byId::get).filterNot { it.completed }
    var tasks = all
    // The stamp is only needed where an undo has more than the one task to find.
    val stamp = now.takeIf { tree.parent(task.id) != null || below.isNotEmpty() }
    fun finish(one: SyncTask) {
        tasks = withDone(tasks, one.copy(completed = true, completedAtEpochMillis = stamp), true, now, zone)
    }
    // Deepest first, so that a repeating one among them has its own subtasks done.
    below.asReversed().forEach(::finish)
    finish(if (stamp == null) done.copy(completedAtEpochMillis = task.completedAtEpochMillis) else done)
    var child = task.id
    while (true) {
        val parent = tree.parent(child)?.let { at -> tasks.find { it.id == at } } ?: break
        if (parent.completed || !parent.noOwnWork) break
        if (TaskTree(tasks).children(parent.id).any { at -> tasks.find { it.id == at }?.completed == false }) break
        // One that may not be finished yet stays open, and the tick below it stands.
        runCatching { parent.completedAs(true, now, tasks) }.getOrNull() ?: break
        finish(parent)
        child = parent.id
    }
    return tasks
}

private fun reopened(
    all: List<SyncTask>, task: SyncTask, tree: TaskTree, now: Long, zone: ZoneId,
): List<SyncTask> {
    val stamp = task.completedAtEpochMillis
    val together = if (stamp == null) emptyList() else
        (tree.descendants(task.id) + tree.ancestors(task.id)).mapNotNull(tree.byId::get)
            .filter { it.completed && it.completedAtEpochMillis == stamp }
    return (listOf(task) + together).fold(all) { tasks, one ->
        val there = tasks.find { it.id == one.id } ?: return@fold tasks
        withDone(tasks, there.copy(completed = false), false, now, zone)
    }
}

/** [all] with [changed], just finished or reopened, and what that does to its series. */
private fun withDone(
    all: List<SyncTask>, changed: SyncTask, completed: Boolean, now: Long, zone: ZoneId,
): List<SyncTask> {
    val id = changed.id
    val task = all.first { it.id == id }
    var out = changed
    val rule = Recurrence.parse(task.recurrenceJson)
    // What is counted from when it is done keeps the days it was.
    if (rule != null && (rule.afterDone || rule.times > 1)) {
        fun date(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        val day = if (completed) date(now) else task.completedAtEpochMillis?.let(::date) ?: task.doneDays().maxOrNull()
        if (day != null) {
            out = out.copy(daysJson = daysJson(dayEntries(out.daysJson) + (day.toString() to if (completed) "done" else "")))
        }
    }
    val after = all.map { if (it.id == id) out else it }
    val next = after.find { it.id == nextInstanceId(id) }
    if (completed && !task.completed && next == null) {
        var made = nextInstance(out, now, zone) ?: return after
        // Under a parent that is done with, the next one would open it again at once.
        val parent = made.parentId?.let { at -> after.find { it.id == at } }
        if (parent?.completed == true) {
            made = made.copy(parentId = nextInstanceId(parent.id).takeIf { parent.recurrenceJson != null })
        }
        val renewed = freshSubtasks(after, out, made)
        return after + renewed.next + renewed.made
    }
    if (!completed && task.completed && next != null && isUntouchedSuccessor(out, next)) {
        // Work on one of its subtasks counts as touching it.
        val subtasks = untouchedSubtasks(after, next) ?: return after
        return after.filter { it.id != next.id && it.id !in subtasks }
    }
    return after
}
