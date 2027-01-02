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
 */
fun completedWithRepeat(
    all: List<SyncTask>, id: String, completed: Boolean, now: Long, zone: ZoneId = ZoneId.systemDefault(),
): List<SyncTask> {
    val task = requireNotNull(all.find { it.id == id }) { "No such task" }
    var changed = task.completedAs(completed, now, all)
    val rule = Recurrence.parse(task.recurrenceJson)
    // What is counted from when it is done keeps the days it was.
    if (rule != null && (rule.afterDone || rule.times > 1) && completed != task.completed) {
        fun date(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        val day = if (completed) date(now) else task.completedAtEpochMillis?.let(::date) ?: task.doneDays().maxOrNull()
        if (day != null) {
            changed = changed.copy(daysJson = daysJson(dayEntries(changed.daysJson) + (day.toString() to if (completed) "done" else "")))
        }
    }
    val after = all.map { if (it.id == id) changed else it }
    val next = after.find { it.id == nextInstanceId(id) }
    if (completed && !task.completed && next == null) {
        val made = nextInstance(changed, now, zone) ?: return after
        val renewed = freshSubtasks(after, changed, made)
        return after + renewed.next + renewed.made
    }
    if (!completed && task.completed && next != null && isUntouchedSuccessor(changed, next)) {
        // Work on one of its subtasks counts as touching it.
        val subtasks = untouchedSubtasks(after, next) ?: return after
        return after.filter { it.id != next.id && it.id !in subtasks }
    }
    return after
}
