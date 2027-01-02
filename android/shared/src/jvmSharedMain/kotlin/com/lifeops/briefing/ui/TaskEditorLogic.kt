package com.lifeops.briefing.ui

import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.StandingPlan
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.calendar.pinned
import com.lifeops.briefing.calendar.unpinned
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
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

/** "4 times in 7 days". */
fun timesSentence(rule: Recurrence): String =
    "${rule.times} times in ${rule.every} ${if (rule.every == 1) "day" else "days"}"

/** The after-done rule in words. Without a due date nothing starts before its day. */
fun habitSentence(rule: Recurrence, start: NextStart, dated: Boolean): String {
    if (rule.times > 1) return timesSentence(rule) + ", one counted a day"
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
    standing: StandingPlan = StandingPlan.shared,
): List<TimeSpan> = standing.calendar(tasks, events, hours, now, now.atZone(zone).toLocalDate(), zone)
    .items.filter { it.task?.id == taskId && !it.preview && !it.done && it.span.end > now }.map { it.span }

/** For a task the planner has nowhere: from the next quarter hour. */
fun fallbackSpan(now: LocalDateTime, minutes: Long, zone: ZoneId): TimeSpan {
    val down = now.truncatedTo(ChronoUnit.HOURS).plusMinutes(now.minute / 15 * 15L)
    val start = (if (down == now) down else down.plusMinutes(15)).atZone(zone).toInstant()
    return TimeSpan(start, start.plus(Duration.ofMinutes(minutes.coerceAtLeast(1))))
}

/** The auto-ignore flag either editor, or a tool, writes: [autoIgnore], but taking the
 * repeat off ([storedJson] read, [rule] gone) ends it. A one-off keeps being ignored,
 * and so does a task whose rule cannot be read and so is left alone. */
fun savedIgnore(picked: Boolean?, rule: Recurrence?, storedJson: String?, stored: Boolean): Boolean {
    val before = Recurrence.parse(storedJson)
    return if (rule == null && before != null) false else autoIgnore(picked, rule, before, stored)
}

/** A task that already repeats without a due date may stay that way. */
fun needsDue(auto: Boolean, repeat: Recurrence?, storedJson: String?, storedDue: LocalDateTime?): Boolean =
    auto && repeat != null && !(storedJson != null && storedDue == null)

/** What either edit form holds when it is saved. */
data class FormFields(
    val title: String,
    val auto: Boolean,
    val wasAuto: Boolean,
    /** Locked times picked in the form; null leaves the task's. */
    val fixedPins: String? = null,
    val spans: List<TimeSpan> = emptyList(),
    val spentMillis: Long = 0,
    /** Null: not given, so learned. */
    val minutes: Long? = null,
    val deadline: LocalDateTime? = null,
    val hours: String = "",
    val repeat: Recurrence? = null,
    val storedRepeatJson: String? = null,
    val storedDue: LocalDateTime? = null,
    val storedIgnore: Boolean = false,
    val ignorePicked: Boolean? = null,
    val startPicked: NextStart? = null,
)

/** What saving the form would write, or in [problem] why it cannot be saved. */
data class FormDraft(
    val problem: String?,
    /** As SyncTask.pinnedBlocksJson; null leaves them. */
    val lockTo: String?,
    /** Null: learned. */
    val minutes: Long?,
    val opens: Opens,
    val dropIfMissed: Boolean,
)

private val MINUTES = 1L..525_600L

fun formDraft(form: FormFields, sets: HourSets): FormDraft = with(form) {
    val lockTo = when {
        !auto -> fixedPins
        !wasAuto -> "[]"
        else -> null
    }
    val fixed = !auto && lockTo != null
    val length = if (fixed) fixedMinutes(spentMillis, spans) else minutes?.takeIf { it in MINUTES }
    val problem = when {
        title.isBlank() -> "A title is needed."
        !fixed && minutes != null && length == null -> "Minutes must be 1 to 525600."
        needsDue(auto, repeat, storedRepeatJson, storedDue) && deadline == null -> "A repeating task needs a due date."
        runCatching { sets.spec(hours) }.isFailure -> "Hours: a set name or mon-fri 09:00-17:00."
        else -> null
    }
    val storedStart = nextStart(Recurrence.parse(storedRepeatJson), storedDue)
    FormDraft(
        problem, lockTo, length, habitOpens(repeat, deadline, startPicked, storedStart, storedDue),
        savedIgnore(ignorePicked, repeat, storedRepeatJson, storedIgnore),
    )
}

/** Turning auto-schedule off locks where the task is now, or else a time of its length. */
fun pinsWhenFixed(
    planned: List<TimeSpan>, minutes: Long?, learnedMillis: Long, now: LocalDateTime, zone: ZoneId,
): String = encodePins(
    planned.ifEmpty { listOf(fallbackSpan(now, minutes?.takeIf { it in MINUTES } ?: (learnedMillis / 60_000), zone)) },
)
