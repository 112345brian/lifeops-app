package com.lifeops.briefing.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONException
import org.json.JSONObject

/** [OwnedTaskEntity.recurrenceJson]: {"every":1,"unit":"week"}, plus "day" for monthly
 * so a series due on the 31st does not drift to the 28th. Finishing one instance
 * creates the next; only one instance of a series is open at a time. */
data class Recurrence(val every: Int, val unit: Unit, val dayOfMonth: Int? = null) {
    enum class Unit { DAY, WEEK, MONTH }

    fun toJson(): String = JSONObject().put("every", every).put("unit", unit.name.lowercase())
        .apply { dayOfMonth?.let { put("day", it) } }.toString()

    fun step(date: LocalDate): LocalDate = when (unit) {
        Unit.DAY -> date.plusDays(every.toLong())
        Unit.WEEK -> date.plusWeeks(every.toLong())
        Unit.MONTH -> date.plusMonths(every.toLong()).let { it.withDayOfMonth(minOf(dayOfMonth ?: date.dayOfMonth, it.lengthOfMonth())) }
    }

    companion object {
        fun parse(json: String?): Recurrence? {
            if (json.isNullOrBlank()) return null
            return try {
                val o = JSONObject(json)
                val every = o.getInt("every")
                val unit = Unit.entries.firstOrNull { it.name.lowercase() == o.getString("unit") }
                if (every !in 1..1000 || unit == null) null
                else Recurrence(every, unit, o.optInt("day").takeIf { it in 1..31 })
            } catch (e: JSONException) {
                null
            }
        }
    }
}

/** The instance that follows [task] once it is finished at [now], or null if it does
 * not repeat. Missed periods are skipped, not piled up. */
fun nextInstance(task: OwnedTaskEntity, now: Long, zone: ZoneId = ZoneId.systemDefault()): OwnedTaskEntity? {
    val rule = Recurrence.parse(task.recurrenceJson) ?: return null
    fun local(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone)
    val deadline = task.deadlineEpochMillis?.let { due ->
        var date = local(due).toLocalDate()
        var next: Long
        do {
            date = rule.step(date)
            next = date.atTime(local(due).toLocalTime()).atZone(zone).toInstant().toEpochMilli()
        } while (next <= now)
        next
    }
    // Not to be started before the period it belongs to.
    val start = if (deadline == null) {
        rule.step(local(now).toLocalDate()).atStartOfDay(zone).toInstant().toEpochMilli()
    } else {
        val after = local(task.deadlineEpochMillis!!).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        minOf(after, deadline)
    }
    return task.copy(
        id = nextInstanceId(task.id), completed = false, completedDurationMillis = 0,
        earliestStartEpochMillis = start, deadlineEpochMillis = deadline,
        pinnedBlocksJson = "[]", sourceProvider = null, sourceId = null,
        sourceJson = JSONObject().put("repeatDeadline", deadline ?: -1L).toString(),
    )
}

fun nextInstanceId(id: String): String {
    val n = id.substringAfterLast('~', "").toIntOrNull() ?: 0
    return (if (n == 0) id else id.substringBeforeLast('~')) + "~" + (n + 1)
}

/** True while [successor] is still exactly what finishing [previous] created, so undo may remove it. */
fun isUntouchedSuccessor(previous: OwnedTaskEntity, successor: OwnedTaskEntity): Boolean {
    val made = runCatching { JSONObject(successor.sourceJson.orEmpty()).getLong("repeatDeadline") }.getOrNull() ?: return false
    return !successor.completed && successor.completedDurationMillis == 0L &&
        successor.title == previous.title && successor.priority == previous.priority &&
        successor.estimatedDurationMillis == previous.estimatedDurationMillis &&
        successor.recurrenceJson == previous.recurrenceJson && (successor.deadlineEpochMillis ?: -1L) == made
}
