package com.lifeops.briefing.ui

import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.howShort
import com.lifeops.briefing.scheduling.words
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Whether Today may say all is done, its own list being empty: everything was
 * looked at, and nothing else on the screen still asks for something.
 */
fun allCaughtUp(
    loading: Boolean, notice: String?, missing: List<MissingSource>, briefing: BriefingState,
    routines: List<RoutineLane>,
): Boolean = !loading && notice == null && missing.isEmpty() && briefing.reasons.isEmpty() &&
    routines.none { it.due && !it.actions.done }

/** Under a task's title on Today: when it is due and how much is left; [short] is shown red. */
data class TaskNote(val text: String, val short: Boolean)

/** A note for each of [tasks], by id. [verdicts] are the ones the task list shows. */
fun taskNotes(
    tasks: List<SyncTask>, verdicts: Map<String, Fit>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault(),
): Map<String, TaskNote> = tasks.filterNot { it.completed }.mapNotNull { task ->
    val due = task.deadlineEpochMillis?.let {
        // A deadline at midnight belongs to the day it ends.
        whenLabel(Instant.ofEpochMilli(it - 1).atZone(zone).toLocalDate().toString(), today)
    }
    val left = Duration.ofMillis(task.remainingDurationMillis).takeIf { it >= Duration.ofMinutes(1) }?.words()
    val text = listOfNotNull(due, left).joinToString(" \u00b7 ")
    if (text.isEmpty()) null else task.id to TaskNote(text, verdicts[task.id]?.short == true)
}.toMap()

private val DUE_TODAY_COUNT = Regex("""\d+ tasks due today""")

/**
 * What needs the user now. For tasks kept here that is each one the task list calls
 * short, overdue first, replacing what the [stored] summary said of them. Its task
 * reasons stay only for FlowSavvy's own tasks, when [remote] says there is a FlowSavvy.
 */
fun liveReasons(
    stored: List<AttentionReason>, tasks: List<SyncTask>, verdicts: Map<String, Fit>, remote: Boolean,
): List<AttentionReason> {
    val titles = tasks.map { it.id to it.title }
    val kept = stored.filter { reason ->
        if (reason.domain != "coursework") return@filter true
        val title = reason.title.orEmpty()
        remote && (tasks.isEmpty() || (reasonTaskId(title, titles) == null && !DUE_TODAY_COUNT.matches(title)))
    }
    val short = tasks.filter { verdicts[it.id]?.short == true }
        .sortedWith(compareBy<SyncTask> { !verdicts.getValue(it.id).overdue }
            .thenBy { it.deadlineEpochMillis ?: Long.MAX_VALUE }.thenByDescending { it.priority }.thenBy { it.id })
        .map { task ->
            val fit = verdicts.getValue(task.id)
            AttentionReason(
                "coursework", if (fit.overdue) "fucked" else "risk", task.title,
                if (fit.overdue) "Overdue" else fit.howShort(), taskId = task.id,
            )
        }
    return short + kept
}

/**
 * The id of the task a coursework reason names, or null. A reason is "Overdue:
 * title", "Deadline risk: title ..." or the title alone, so the longest title
 * that ends at a word boundary wins. [tasks] are id to title.
 */
fun reasonTaskId(reason: String, tasks: List<Pair<String, String>>): String? {
    val named = reason.removePrefix("Overdue: ").removePrefix("Deadline risk: ")
    return tasks.filter { (_, title) ->
        title.isNotBlank() && named.startsWith(title) && named.getOrNull(title.length)?.isLetterOrDigit() != true
    }.maxByOrNull { it.second.length }?.first
}
