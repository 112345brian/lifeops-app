package com.lifeops.briefing.ui

import com.lifeops.briefing.data.BriefingState
import org.json.JSONObject

private const val UPDATE_FRESH_MS = 24 * 60 * 60 * 1000L

/** The model's latest update, as the sign's first page shows it. */
data class SignUpdate(val id: String, val at: Long, val text: String, val tasks: List<String> = emptyList()) {
    /** A day old, or everything it talks about done or deleted, and it is gone. */
    fun current(open: Set<String>, now: Long): Boolean =
        now - at < UPDATE_FRESH_MS && (tasks.isEmpty() || tasks.any { it in open })

    fun toJson(): String = JSONObject().put("id", id).put("at", at).put("text", text)
        .put("tasks", org.json.JSONArray(tasks)).toString()

    companion object {
        /** Null for a document that carries no update, such as one with request statuses only. */
        fun parse(o: JSONObject): SignUpdate? {
            val id = o.optString("id")
            val text = o.optString("text")
            if (id.isEmpty() || text.isBlank() || !o.has("at")) return null
            val tasks = o.optJSONArray("tasks")
            return SignUpdate(id, o.optLong("at"), text, List(tasks?.length() ?: 0) { tasks!!.optString(it) })
        }
    }
}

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
