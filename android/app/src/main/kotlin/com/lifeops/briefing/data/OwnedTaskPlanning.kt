package com.lifeops.briefing.data

import com.lifeops.briefing.scheduling.PlanningTask
import com.lifeops.briefing.scheduling.TimeSpan
import java.time.Duration
import java.time.Instant
import org.json.JSONArray

/** Completed tasks do not consume future effort. Completed prerequisite IDs
 * must come from the same local task snapshot used to build the plan.
 * A repeating task is planned as its open instance; unsupported recurrence is surfaced.
 * Pins use [{"startEpochMillis":123,"endEpochMillis":456}]. */
fun OwnedTaskEntity.toPlanningTask(completedTaskIds: Set<String> = emptySet()): PlanningTask? {
    if (completed || remainingDurationMillis == 0L) return null
    require(recurrenceJson.isNullOrBlank() || Recurrence.parse(recurrenceJson) != null) { "Unsupported recurrence for '$title'" }
    try {
        val dependencyArray = JSONArray(dependenciesJson)
        val dependencies = (0 until dependencyArray.length()).map { index ->
            val value = dependencyArray.get(index)
            require(value is String && value.isNotBlank()) { "Invalid dependency for '$title'" }
            value
        }.toSet() - completedTaskIds
        val pinArray = JSONArray(pinnedBlocksJson)
        val pins = (0 until pinArray.length()).map { index ->
            val pin = pinArray.getJSONObject(index)
            fun instant(key: String): Instant {
                val value = pin.get(key)
                require(value is Int || value is Long) { "Pin $key must be epoch milliseconds for '$title'" }
                return Instant.ofEpochMilli((value as Number).toLong())
            }
            TimeSpan(instant("startEpochMillis"), instant("endEpochMillis"))
        }
        return PlanningTask(
            id = id, remaining = Duration.ofMillis(remainingDurationMillis),
            earliest = Instant.ofEpochMilli(earliestStartEpochMillis),
            deadline = deadlineEpochMillis?.let(Instant::ofEpochMilli),
            priority = priority, dependencies = dependencies,
            splittable = splittable, minimumChunk = Duration.ofMillis(minimumBlockMillis), pinned = pins,
        )
    } catch (error: org.json.JSONException) {
        throw IllegalArgumentException("Invalid scheduling constraints for '$title'", error)
    }
}
