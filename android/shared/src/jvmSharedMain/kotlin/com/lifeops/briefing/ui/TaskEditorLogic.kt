package com.lifeops.briefing.ui

import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.DAY_FROM
import com.lifeops.briefing.calendar.DAY_UNTIL
import com.lifeops.briefing.calendar.calendarPlan
import com.lifeops.briefing.calendar.pinned
import com.lifeops.briefing.calendar.unpinned
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/* What the task panel decides, the same on the phone and the computer. */

/** Highest first, as the panel lists them. */
val PRIORITIES: List<Pair<Int, String>> = listOf(2 to "ASAP", 1 to "High", 0 to "Normal", -1 to "Low")

/** When the one after an after-done repeat can be started. [OTHER] is a "can be started" set by hand. */
enum class NextStart { NEXT_DAY, NOT_BEFORE, OTHER }

private fun minuteOfDay(at: LocalDateTime) = at.hour * 60L + at.minute

/** A task due at midnight has no earlier part of that day to open in. */
fun canWaitForTheDay(deadline: LocalDateTime): Boolean = minuteOfDay(deadline) > 0

/** What [rule] of a task due at [deadline] says. "Not before" is a lead back to the start of the due day. */
fun nextStart(rule: Recurrence?, deadline: LocalDateTime?): NextStart = when {
    rule == null || !rule.afterDone -> NextStart.OTHER
    rule.leadMinutes == null -> NextStart.NEXT_DAY
    deadline != null && canWaitForTheDay(deadline) && rule.leadMinutes == minuteOfDay(deadline) -> NextStart.NOT_BEFORE
    else -> NextStart.OTHER
}

/** What saving does to "can be started". */
sealed interface Opens {
    /** As the form shows it. */
    data object Keep : Opens
    data object Now : Opens
    data class At(val time: LocalDateTime) : Opens
}

/** [picked] is what was chosen in this form, [stored] what the task had; untouched, nothing moves. */
fun habitOpens(
    rule: Recurrence?, deadline: LocalDateTime?, picked: NextStart?, stored: NextStart, storedDeadline: LocalDateTime?,
): Opens {
    val mode = picked ?: stored
    if (rule?.afterDone == true && mode == NextStart.NOT_BEFORE && deadline != null && canWaitForTheDay(deadline)) {
        return if (picked == null && deadline == storedDeadline) Opens.Keep
        else Opens.At(deadline.toLocalDate().atStartOfDay())
    }
    return if (mode == NextStart.NOT_BEFORE || picked == NextStart.NEXT_DAY) Opens.Now else Opens.Keep
}

/** "day", "2 weeks". */
private fun interval(rule: Recurrence): String {
    val unit = if (rule.weekdays) "weekday" else rule.unit.name.lowercase()
    return if (rule.every == 1) unit else "${rule.every} ${unit}s"
}

fun notBeforeLabel(rule: Recurrence): String =
    if (rule.every == 1) "Not before 1 ${interval(rule)} has passed" else "Not before ${interval(rule)} have passed"

/** The after-done rule in words. Without a due date nothing starts before its day. */
fun habitSentence(rule: Recurrence, start: NextStart, dated: Boolean): String {
    val every = "Every ${interval(rule)} after I finish"
    return when {
        !dated || start == NextStart.NOT_BEFORE -> "$every, not before then"
        start == NextStart.NEXT_DAY -> "$every, startable the next day"
        else -> every
    }
}

/** Missing a fixed-schedule repeat lets it go; a habit counted from done stays owed.
 * A [stored] choice stays until the kind of repeat changes from [before]. */
fun autoIgnore(picked: Boolean?, rule: Recurrence?, before: Recurrence?, stored: Boolean): Boolean = picked ?: when {
    rule == null -> stored
    before != null && before.afterDone == rule.afterDone -> stored
    else -> !rule.afterDone
}

/** A repeating task on auto-schedule needs a due date; this is the one it starts with. */
fun defaultRepeatDue(today: LocalDate): LocalDateTime = today.atTime(23, 59)

/** Off once locked times cover all the work that is left. */
fun isAutoScheduled(task: SyncTask): Boolean = task.pinned.isEmpty() || task.unpinned() > Duration.ZERO

/** The estimate that leaves nothing to place beside [spans]. */
fun fixedMinutes(spentMillis: Long, spans: List<TimeSpan>): Long =
    ((spentMillis + spans.sumOf { it.duration.toMillis() }) / 60_000).coerceAtLeast(1)

/** Where the planner has [taskId] now, still ahead or under way. */
fun scheduledSpans(
    taskId: String, tasks: List<SyncTask>, events: List<CalEvent>, hours: WorkHours, now: Instant, zone: ZoneId,
    from: LocalTime = DAY_FROM, until: LocalTime = DAY_UNTIL,
): List<TimeSpan> = calendarPlan(tasks, events, hours, now, now.atZone(zone).toLocalDate(), zone, from, until)
    .items.filter { it.task?.id == taskId && !it.preview && !it.done && it.span.end > now }.map { it.span }

/** For a task the planner has nowhere: from the next quarter hour. */
fun fallbackSpan(now: LocalDateTime, minutes: Long, zone: ZoneId): TimeSpan {
    val down = now.truncatedTo(ChronoUnit.HOURS).plusMinutes(now.minute / 15 * 15L)
    val start = (if (down == now) down else down.plusMinutes(15)).atZone(zone).toInstant()
    return TimeSpan(start, start.plus(Duration.ofMinutes(minutes.coerceAtLeast(1))))
}
