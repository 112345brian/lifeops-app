package com.lifeops.briefing.data

import com.lifeops.briefing.freshItems
import com.lifeops.briefing.sync.SyncTask
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONException
import org.json.JSONObject

/** [SyncTask.recurrenceJson]: {"every":1,"unit":"week"}, plus "day" for monthly
 * so a series due on the 31st does not drift to the 28th. "from":"done" counts from
 * when it was finished instead of the fixed schedule; "weekdays" (daily only) skips
 * weekends. "from":"done" counts from
 * when it was finished instead of the fixed schedule; "weekdays" (daily only) skips
 * weekends. Finishing one instance
 * creates the next; only one instance of a series is open at a time. */
data class Recurrence(
    val every: Int,
    val unit: Unit,
    val dayOfMonth: Int? = null,
    val afterDone: Boolean = false,
    val weekdays: Boolean = false,
) {
    enum class Unit { DAY, WEEK, MONTH }

    fun toJson(): String = JSONObject().put("every", every).put("unit", unit.name.lowercase())
        .apply {
            dayOfMonth?.let { put("day", it) }
            if (afterDone) put("from", "done")
            if (weekdays) put("weekdays", true)
        }.toString()

    fun step(date: LocalDate): LocalDate = when (unit) {
        Unit.DAY -> if (weekdays) nextWeekdays(date) else date.plusDays(every.toLong())
        Unit.WEEK -> date.plusWeeks(every.toLong())
        Unit.MONTH -> date.plusMonths(every.toLong()).let { it.withDayOfMonth(minOf(dayOfMonth ?: date.dayOfMonth, it.lengthOfMonth())) }
    }

    private fun nextWeekdays(date: LocalDate): LocalDate {
        var day = date
        repeat(every) {
            do day = day.plusDays(1) while (day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY)
        }
        return day
    }

    companion object {
        fun parse(json: String?): Recurrence? {
            if (json.isNullOrBlank()) return null
            return try {
                val o = JSONObject(json)
                val every = o.getInt("every")
                val unit = Unit.entries.firstOrNull { it.name.lowercase() == o.getString("unit") }
                if (every !in 1..1000 || unit == null) null
                else Recurrence(
                    every, unit, o.optInt("day").takeIf { it in 1..31 },
                    afterDone = o.optString("from") == "done",
                    weekdays = unit == Unit.DAY && o.optBoolean("weekdays"),
                )
            } catch (e: JSONException) {
                null
            }
        }
    }
}

/** A monthly repeat follows a due date moved to another day. Its anchor is only
 * there so that short months do not move it. */
fun reanchored(recurrenceJson: String?, from: Long?, to: Long?, zone: ZoneId = ZoneId.systemDefault()): String? {
    val rule = Recurrence.parse(recurrenceJson)
    if (rule == null || rule.unit != Recurrence.Unit.MONTH || to == null) return recurrenceJson
    fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    if (from != null && day(from) == day(to)) return recurrenceJson
    return rule.copy(dayOfMonth = day(to).dayOfMonth).toJson()
}

/** The instance that follows [task] once it is finished at [now], or null if it does
 * not repeat. Missed periods are skipped, not piled up. */
fun nextInstance(task: SyncTask, now: Long, zone: ZoneId = ZoneId.systemDefault()): SyncTask? {
    val rule = Recurrence.parse(task.recurrenceJson) ?: return null
    fun local(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone)
    val deadline = task.deadlineEpochMillis?.let { due ->
        fun at(date: LocalDate) = date.atTime(local(due).toLocalTime()).atZone(zone).toInstant().toEpochMilli()
        if (rule.afterDone) {
            // Counted from today, so the month anchor does not apply.
            at(rule.copy(dayOfMonth = null).step(local(now).toLocalDate()))
        } else {
            var date = local(due).toLocalDate()
            var next: Long
            do {
                date = rule.step(date)
                next = at(date)
            } while (next <= now)
            next
        }
    }
    // Not to be started before the period it belongs to.
    val start = if (deadline == null) {
        rule.step(local(now).toLocalDate()).atStartOfDay(zone).toInstant().toEpochMilli()
    } else {
        val last = if (rule.afterDone) local(now) else local(task.deadlineEpochMillis!!)
        val after = last.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        minOf(after, deadline)
    }
    return task.copy(
        id = nextInstanceId(task.id), completed = false, completedDurationMillis = 0, spentJson = "{}", partsJson = "{}",
        itemsJson = freshItems(task.itemsJson), claudeMillis = 0, claudeWhy = null, sheet = null,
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
fun isUntouchedSuccessor(previous: SyncTask, successor: SyncTask): Boolean {
    val made = runCatching { JSONObject(successor.sourceJson.orEmpty()).getLong("repeatDeadline") }.getOrNull() ?: return false
    return !successor.completed && successor.spentDurationMillis == 0L &&
        successor.title == previous.title && successor.priority == previous.priority &&
        (successor.estimateGuessed || successor.estimatedDurationMillis == previous.estimatedDurationMillis) &&
        successor.recurrenceJson == previous.recurrenceJson && (successor.deadlineEpochMillis ?: -1L) == made
}

/** The instance [id] repeats, or null if it is the first. */
fun previousInstanceId(id: String): String? {
    val n = id.substringAfterLast('~', "").toIntOrNull() ?: return null
    return if (n <= 1) id.substringBeforeLast('~') else id.substringBeforeLast('~') + "~" + (n - 1)
}

/** Whether [task] was made by finishing the one before it. */
fun isRepeat(task: SyncTask): Boolean = task.sourceProvider == null && previousInstanceId(task.id) != null &&
    runCatching { JSONObject(task.sourceJson.orEmpty()).has("repeatDeadline") }.getOrDefault(false)
