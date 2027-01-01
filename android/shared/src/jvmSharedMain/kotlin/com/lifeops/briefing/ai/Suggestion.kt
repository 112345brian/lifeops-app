package com.lifeops.briefing.ai

import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.writeAtomically
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId

const val SUGGESTION_FILE_NAME = "suggestion.json"

/** The open tasks a line can still be about: those short or tight, with their deadlines. */
fun pressedTasks(tasks: List<SyncTask>, fits: Map<String, Fit>): Map<String, Long?> = tasks
    .filter { task -> !task.completed && fits[task.id]?.let { (it.short || it.tight) && !it.released } == true }
    .associate { it.id to it.deadlineEpochMillis }

/** The latest thing a model said about the plan; what the Today screen reads. */
data class Suggestion(
    val id: String,
    val at: Long,
    val text: String,
    /** The tasks it is about; empty when it is about the plan. */
    val tasks: List<String> = emptyList(),
) {
    fun toJson(): String = JSONObject().put("id", id).put("at", at).put("text", text).put("tasks", JSONArray(tasks)).toString()

    /**
     * Whether it still holds, for the sign and for its notification: the day it was
     * said, while every task it is about is still [pressed] (see [pressedTasks]) and
     * none of their deadlines has passed since.
     */
    fun current(pressed: Map<String, Long?>, now: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean =
        summaryLine(text) != null && day(at, zone) == day(now, zone) &&
            tasks.all { id -> id in pressed && pressed[id].let { it == null || it <= at || it > now } }

    private fun day(millis: Long, zone: ZoneId) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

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
