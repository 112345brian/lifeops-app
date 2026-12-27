package com.lifeops.briefing.data

import com.lifeops.briefing.availability.WeeklyWindows
import com.lifeops.briefing.details
import com.lifeops.briefing.freshItems
import com.lifeops.briefing.sync.SyncTask
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** [SyncTask.recurrenceJson]: {"every":1,"unit":"week"}, plus "day" for monthly
 * so a series due on the 31st does not drift to the 28th, "days":["mon","thu"]
 * for chosen weekdays of a weekly one, "weekdays" (daily only) to skip weekends,
 * "from":"done" to count from when it was finished instead of the fixed
 * schedule, and "lead": how many minutes before its due time each one becomes
 * available (0 without a due date: at the same time of day). Finishing one
 * instance creates the next; only one instance of a series is open at a time. */
data class Recurrence(
    val every: Int,
    val unit: Unit,
    val dayOfMonth: Int? = null,
    val afterDone: Boolean = false,
    val weekdays: Boolean = false,
    val days: Set<DayOfWeek> = emptySet(),
    val leadMinutes: Long? = null,
) {
    enum class Unit { DAY, WEEK, MONTH, YEAR }

    fun toJson(): String = JSONObject().put("every", every).put("unit", unit.name.lowercase())
        .apply {
            dayOfMonth?.let { put("day", it) }
            if (afterDone) put("from", "done")
            if (weekdays) put("weekdays", true)
            if (days.isNotEmpty()) put("days", JSONArray(days.sorted().map(WeeklyWindows::short)))
            leadMinutes?.let { put("lead", it) }
        }.toString()

    fun step(date: LocalDate): LocalDate = when (unit) {
        Unit.DAY -> if (weekdays) nextWeekdays(date) else date.plusDays(every.toLong())
        Unit.WEEK -> if (days.isEmpty()) date.plusWeeks(every.toLong()) else nextChosenDay(date)
        Unit.MONTH -> date.plusMonths(every.toLong()).let { it.withDayOfMonth(minOf(dayOfMonth ?: date.dayOfMonth, it.lengthOfMonth())) }
        Unit.YEAR -> date.plusYears(every.toLong())
    }

    /** The next chosen weekday; past the end of a week, [every] weeks on. */
    private fun nextChosenDay(date: LocalDate): LocalDate {
        days.filter { it > date.dayOfWeek }.minOrNull()?.let { return date.with(TemporalAdjusters.next(it)) }
        val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(every.toLong())
        return monday.with(TemporalAdjusters.nextOrSame(days.min()))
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
                    days = o.optJSONArray("days")?.takeIf { unit == Unit.WEEK }?.let { list ->
                        WeeklyWindows.days((0 until list.length()).joinToString(",") { list.getString(it) })
                    }.orEmpty(),
                    leadMinutes = if (o.has("lead")) o.getLong("lead").takeIf { it in 0..MAX_LEAD_MINUTES } else null,
                )
            } catch (e: JSONException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        }

        private const val MAX_LEAD_MINUTES = 10L * 366 * 24 * 60
    }
}

/** The repeat rule with the offset from "available from" to the due time written
 * into it, so that every later instance keeps it. Null [availableFrom] drops it. */
fun withLead(recurrenceJson: String?, availableFrom: Long?, deadline: Long?, zone: ZoneId = ZoneId.systemDefault()): String? {
    val rule = Recurrence.parse(recurrenceJson) ?: return recurrenceJson
    fun local(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDateTime()
    val lead = availableFrom?.let { from ->
        deadline?.let { Duration.between(local(from), local(it)).toMinutes().coerceAtLeast(0) } ?: 0
    }
    return rule.copy(leadMinutes = lead).toJson()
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
    // Not to be started before the period it belongs to, or as long before the
    // due time as the user chose.
    val lead = rule.leadMinutes
    val start = if (lead != null && deadline != null) {
        local(deadline).toLocalDateTime().minusMinutes(lead).atZone(zone).toInstant().toEpochMilli()
    } else if (lead != null) {
        rule.step(local(now).toLocalDate()).atTime(local(task.earliestStartEpochMillis).toLocalTime())
            .atZone(zone).toInstant().toEpochMilli()
    } else if (deadline == null) {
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
        successor.recurrenceJson == previous.recurrenceJson && successor.details == previous.details &&
        (successor.deadlineEpochMillis ?: -1L) == made
}

/** The instance [id] repeats, or null if it is the first. */
fun previousInstanceId(id: String): String? {
    val n = id.substringAfterLast('~', "").toIntOrNull() ?: return null
    return if (n <= 1) id.substringBeforeLast('~') else id.substringBeforeLast('~') + "~" + (n - 1)
}

/** Whether [task] was made by finishing the one before it. */
fun isRepeat(task: SyncTask): Boolean = task.sourceProvider == null && previousInstanceId(task.id) != null &&
    runCatching { JSONObject(task.sourceJson.orEmpty()).has("repeatDeadline") }.getOrDefault(false)
