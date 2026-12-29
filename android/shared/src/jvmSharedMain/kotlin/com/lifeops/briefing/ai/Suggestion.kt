package com.lifeops.briefing.ai

import com.lifeops.briefing.sync.writeAtomically
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

const val SUGGESTION_FILE_NAME = "suggestion.json"
private const val SHOWN_MS = 24 * 60 * 60 * 1000L

/** The latest thing a model said about the plan; what the Today screen reads. */
data class Suggestion(
    val id: String,
    val at: Long,
    val text: String,
    /** The tasks it is about; empty when it is about the plan. */
    val tasks: List<String> = emptyList(),
) {
    fun toJson(): String = JSONObject().put("id", id).put("at", at).put("text", text).put("tasks", JSONArray(tasks)).toString()

    /** False once everything it talks about has been deleted or done. */
    fun stillApplies(open: Set<String>): Boolean = tasks.isEmpty() || tasks.any { it in open }

    /** Whether Today's sign still shows it: for a day, while what it talks about is open. */
    fun current(open: Set<String>, now: Long): Boolean =
        summaryLine(text) != null && now - at < SHOWN_MS && stillApplies(open)

    fun save(dir: File) {
        dir.mkdirs()
        writeAtomically(File(dir, SUGGESTION_FILE_NAME), toJson())
    }

    /** Saves unless the one already there is newer. */
    fun saveIfNewer(dir: File) {
        if (at >= (load(dir)?.at ?: 0)) save(dir)
    }

    companion object {
        /** Null when [json] is not a suggestion. Other fields are ignored. */
        fun parse(json: String): Suggestion? = runCatching {
            val o = JSONObject(json)
            val tasks = o.optJSONArray("tasks")
            Suggestion(o.getString("id"), o.getLong("at"), o.getString("text"),
                List(tasks?.length() ?: 0) { tasks!!.getString(it) })
        }.getOrNull()

        fun load(dir: File): Suggestion? = runCatching { File(dir, SUGGESTION_FILE_NAME).readText() }.getOrNull()?.let(::parse)
    }
}
