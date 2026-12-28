package com.lifeops.briefing.ui

import com.lifeops.briefing.data.BriefingState

/**
 * Whether Today may say all is done, its own list being empty: everything was
 * looked at, and nothing else on the screen still asks for something.
 */
fun allCaughtUp(
    loading: Boolean, notice: String?, missing: List<MissingSource>, briefing: BriefingState,
    nudges: List<String>, routines: List<RoutineLane>,
): Boolean = !loading && notice == null && missing.isEmpty() && briefing.reasons.isEmpty() &&
    nudges.isEmpty() && routines.none { it.due && !it.actions.done }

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
