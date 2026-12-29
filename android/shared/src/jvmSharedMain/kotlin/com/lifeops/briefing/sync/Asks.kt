package com.lifeops.briefing.sync

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.util.UUID

/*
 * "Ask Claude". The phone's request travels as one more line among the task
 * changes, which the security rules already allow and the computer already
 * fetches, so asking costs no extra reads. Task changes are version 1, so
 * everything that reads those skips it. The computer's answer comes back inside
 * its own document.
 */

/**
 * A request to judge one task again, or the whole plan when [task] is null. With
 * [breakdown] it asks for proposed steps for [task] instead.
 */
data class Ask(
    val id: String, val at: Long, val task: String? = null, val breakdown: Boolean = false,
    /** With [breakdown]: only how long the task takes in all. */
    val estimate: Boolean = false,
) {
    fun toLine(): String = JSONObject().put("v", "ask").put("id", id).put("t", at).putOpt("task", task)
        .also { if (breakdown) it.put("b", true) }
        .also { if (estimate) it.put("e", true) }.toString()

    companion object {
        fun new(task: String?, at: Long = System.currentTimeMillis(), breakdown: Boolean = false, estimate: Boolean = false) =
            Ask(UUID.randomUUID().toString(), at, task, breakdown, estimate)

        fun parse(line: String): Ask? = try {
            val o = JSONTokener(line.trim()).nextValue() as? JSONObject
            val id = o?.optString("id").orEmpty()
            val at = o?.optLong("t") ?: 0
            if (o?.optString("v") != "ask" || id.isBlank() || id.length > 64 || at <= 0) null
            else Ask(id, at, o.optString("task").takeIf { it.isNotBlank() }, o.optBoolean("b"), o.optBoolean("e"))
        } catch (e: JSONException) {
            null
        }
    }
}

enum class AskState {
    /** The computer could not start the call yet and will try again. */
    WAITING,
    WORKING,
    ANSWERED,
    FAILED,
}

data class AskStatus(
    val id: String,
    val state: AskState,
    val at: Long,
    /** The answer, or why there is none. */
    val text: String = "",
    val task: String? = null,
) {
    val finished get() = state == AskState.ANSWERED || state == AskState.FAILED

    fun toJson(): JSONObject = JSONObject().put("id", id).put("state", state.name).put("at", at)
        .put("text", text).putOpt("task", task)
}

fun askStatuses(array: JSONArray?): List<AskStatus> = (0 until (array?.length() ?: 0)).mapNotNull { i ->
    val o = array!!.optJSONObject(i) ?: return@mapNotNull null
    val state = AskState.entries.find { it.name == o.optString("state") } ?: return@mapNotNull null
    AskStatus(
        o.optString("id"), state, o.optLong("at"), o.optString("text"),
        o.optString("task").takeIf { it.isNotBlank() },
    )
}

/** How long a request may go unanswered before it reads as the computer not listening. */
const val ASK_SILENCE_MS = 2 * 60_000L

/** What to show for a request: waiting, the answer, or why there is none. */
fun askLine(ask: Ask, status: AskStatus?, now: Long): String = when (status?.state) {
    null -> if (now - ask.at < ASK_SILENCE_MS) "Asking Claude…"
    else "No answer. Computer off, or watcher not running."
    AskState.WAITING -> "Waiting: ${status.text}"
    AskState.WORKING -> "Claude is looking…"
    AskState.ANSWERED -> status.text
    AskState.FAILED -> "Not answered: ${status.text}"
}
