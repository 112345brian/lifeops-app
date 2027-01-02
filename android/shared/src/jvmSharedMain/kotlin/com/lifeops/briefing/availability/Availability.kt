package com.lifeops.briefing.availability

import com.lifeops.briefing.tasks.taskTree
import com.lifeops.briefing.scheduling.HourSet
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.namesSets
import com.lifeops.briefing.scheduling.stretches
import com.lifeops.briefing.sync.SyncTask
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Whether a task or routine can be seen and ticked yet. Every way of finishing
 * or skipping one goes through this file: tasks through [completedAs], routines
 * through [RoutineGate.require]. AvailabilityCallersTest keeps it that way.
 */

class NotAvailableException(message: String) : IllegalArgumentException(message)

private val WHEN = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US)

fun availableWords(at: LocalDateTime): String = at.format(WHEN)

fun isAvailable(earliestStartEpochMillis: Long, now: Long): Boolean = earliestStartEpochMillis <= now

/** [waiting] is [waitingOn] over every task. */
fun SyncTask.isAvailable(now: Long, waiting: Map<String, List<String>>): Boolean =
    isAvailable(earliestStartEpochMillis, now) && id !in waiting

/** Throws unless [task] may be finished at [now]. Reopening is always allowed. */
fun requireCanFinish(task: SyncTask, now: Long, all: Collection<SyncTask>) {
    if (task.completed) return
    if (isAvailable(task.earliestStartEpochMillis, now)) {
        // Finishing a parent finishes what is below it, so only the rest holds it back.
        val below = taskTree(all).descendants(task.id).toSet()
        val before = waitingOn(all)[task.id]?.filter { it !in below }?.takeIf { it.isNotEmpty() } ?: return
        val titles = all.associate { it.id to it.title }
        throw NotAvailableException(waitingWords(before, titles::get))
    }
    val at = java.time.Instant.ofEpochMilli(task.earliestStartEpochMillis)
        .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
    throw NotAvailableException("Not available until ${availableWords(at)}")
}

/** The one way a task's done flag changes on either device. */
fun SyncTask.completedAs(completed: Boolean, now: Long, all: Collection<SyncTask>): SyncTask {
    if (completed) requireCanFinish(this, now, all)
    return copy(completed = completed)
}

/**
 * When a routine can be seen and ticked: inside [window] if it has one, and not
 * before [notBefore]. A window is weekly text, or "@a,@b" for any time in those
 * scheduling hours of [sets]; with none of them left it restricts nothing.
 */
data class RoutineGate(
    val window: String? = null, val notBefore: LocalDateTime? = null, private val sets: HourSets = HourSets(),
) {
    private val pools: List<HourSet> = if (namesSets(window)) sets.picked(window) else emptyList()
    private val weekly: WeeklyWindows? = if (namesSets(window)) null else WeeklyWindows.read(window)

    val windowed: Boolean get() = weekly != null || pools.isNotEmpty()

    fun openAt(now: LocalDateTime): Boolean =
        (notBefore == null || now >= notBefore) && (!windowed || stretch(now) != null)

    /** The window stretch open at [now]; null without a window or outside it. */
    fun span(now: LocalDateTime): Span? = if (openAt(now)) stretch(now) else null

    private fun stretch(at: LocalDateTime): Span? =
        if (pools.isEmpty()) weekly?.openAt(at) else sets.stretches(pools, at, 8).firstOrNull { at in it }

    private fun nextStart(after: LocalDateTime): LocalDateTime? = if (pools.isEmpty()) {
        weekly?.nextAfter(after)?.start
    } else {
        // Far enough to find hours that only a change on a date gives.
        sets.stretches(pools, after, 400).firstOrNull { it.start > after }?.start
    }

    /** While closed, when it next opens; null while open. */
    fun opensAt(now: LocalDateTime): LocalDateTime? {
        if (openAt(now)) return null
        val from = if (notBefore != null && notBefore > now) notBefore else now
        if (!windowed) return notBefore
        return stretch(from)?.let { from } ?: nextStart(from)
    }

    /** The next time [openAt] changes, for alarms. */
    fun nextChange(now: LocalDateTime): LocalDateTime? =
        if (openAt(now)) stretch(now)?.end?.plusMinutes(1) else opensAt(now)

    /** Whether an event at one of [times] already answered the stretch open at [now]. */
    fun answered(times: List<String>, now: LocalDateTime): Boolean {
        val span = span(now) ?: return false
        return times.any { runCatching { LocalDateTime.parse(it) >= span.start }.getOrDefault(false) }
    }

    fun require(name: String, at: LocalDateTime) {
        if (openAt(at)) return
        val opens = opensAt(at)?.let { "until ${availableWords(it)}" } ?: "now"
        throw NotAvailableException("$name is not available $opens")
    }

    companion object {
        const val WINDOW = "window"
        const val NOT_BEFORE = "not_before"

        fun parseTime(text: String?): LocalDateTime? = text?.takeIf { it.isNotBlank() }?.let {
            runCatching {
                if (it.length == 10) java.time.LocalDate.parse(it).atStartOfDay() else LocalDateTime.parse(it.replace(' ', 'T'))
            }.getOrNull()
        }

        /** Reads the two keys from a routine's constraints JSON. */
        fun of(constraintsJson: String?, sets: HourSets): RoutineGate {
            val json = runCatching { JSONObject(constraintsJson.orEmpty()) }.getOrNull() ?: return RoutineGate()
            return RoutineGate(
                json.optString(WINDOW).takeIf { it.isNotBlank() },
                parseTime(json.optString(NOT_BEFORE)),
                sets,
            )
        }
    }
}
