package com.lifeops.briefing.data

import com.lifeops.briefing.tasks.partsKept
import com.lifeops.briefing.availability.WeeklyWindows
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.calendar.pins
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.details
import com.lifeops.briefing.freshItems
import com.lifeops.briefing.sync.SyncTask
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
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
 * instance creates the next; only one instance of a series is open at a time.
 *
 * Custom rules (see [recurrenceFromRrule]) add "monthDays" (negative counts from
 * the month's end), "pos" (which of the matching days: 2 is the second, -1 the
 * last), "months", "wkst", and the series' end: "until" a date or "count"
 * instances left including this one. "except" lists dates with no instance.
 *
 * "times" (2 or more, on a plain count of days counted from done only) makes it
 * "times in every that many rolling days": finishing one opens the next the
 * following day while fewer days than that are done, and otherwise on the day
 * the oldest of them leaves the window. "doneOn" holds those days, carried from
 * each instance to the next; one day counts once. It has no lead.
 *
 * A missed one of a fixed schedule is ignored (see [isIgnored]) unless "keep"
 * is set. One counted "from":"done" is a habit: owed until it is done. */
data class Recurrence(
    val every: Int,
    val unit: Unit,
    val dayOfMonth: Int? = null,
    val afterDone: Boolean = false,
    val weekdays: Boolean = false,
    val days: Set<DayOfWeek> = emptySet(),
    val leadMinutes: Long? = null,
    val monthDays: Set<Int> = emptySet(),
    val positions: Set<Int> = emptySet(),
    val months: Set<Int> = emptySet(),
    val weekStart: DayOfWeek = DayOfWeek.MONDAY,
    val until: LocalDate? = null,
    val count: Int? = null,
    val except: Set<LocalDate> = emptySet(),
    val times: Int = 1,
    val doneOn: Set<LocalDate> = emptySet(),
) {
    enum class Unit { DAY, WEEK, MONTH, YEAR }

    fun toJson(): String = JSONObject().put("every", every).put("unit", unit.name.lowercase())
        .apply {
            dayOfMonth?.let { put("day", it) }
            if (afterDone) put("from", "done")
            if (weekdays) put("weekdays", true)
            if (days.isNotEmpty()) put("days", JSONArray(days.sorted().map(WeeklyWindows::short)))
            leadMinutes?.let { put("lead", it) }
            if (monthDays.isNotEmpty()) put("monthDays", JSONArray(monthDays.sorted()))
            if (positions.isNotEmpty()) put("pos", JSONArray(positions.sorted()))
            if (months.isNotEmpty()) put("months", JSONArray(months.sorted()))
            if (weekStart != DayOfWeek.MONDAY) put("wkst", WeeklyWindows.short(weekStart))
            until?.let { put("until", it.toString()) }
            count?.let { put("count", it) }
            if (except.isNotEmpty()) put("except", JSONArray(except.sorted().map(LocalDate::toString)))
            if (times > 1) put("times", times)
            if (doneOn.isNotEmpty()) put("doneOn", JSONArray(doneOn.sorted().map(LocalDate::toString)))
        }.toString()

    /** This rule as [count] times in every [every] days; 1 is a plain repeat again.
     * Only a plain count of days can be done several times. */
    fun timesPer(count: Int): Recurrence {
        require(unit == Unit.DAY && !weekdays) { "Only a count of days can have times" }
        val wanted = count.coerceIn(1, MAX_TIMES)
        return if (wanted == 1) copy(times = 1, doneOn = emptySet())
        else copy(times = wanted, afterDone = true, leadMinutes = null)
    }

    /** With a [times] count: the days counted once one is done [today], and the
     * day the next opens. */
    internal fun window(today: LocalDate): Pair<Set<LocalDate>, LocalDate> {
        val recent = (doneOn + today).filter { it > today.minusDays(every.toLong()) }.sorted()
        val opens = if (recent.size < times) today.plusDays(1) else recent[recent.size - times].plusDays(every.toLong())
        return recent.toSet() to opens
    }

    fun step(date: LocalDate): LocalDate = when (unit) {
        Unit.DAY -> if (weekdays) nextWeekdays(date) else date.plusDays(every.toLong())
        Unit.WEEK -> if (days.isEmpty()) date.plusWeeks(every.toLong()) else nextChosenDay(date)
        Unit.MONTH -> if (onCalendarDays) nextCalendarDay(date) else
            date.plusMonths(every.toLong()).let { it.withDayOfMonth(minOf(dayOfMonth ?: date.dayOfMonth, it.lengthOfMonth())) }
        Unit.YEAR -> if (onCalendarDays) nextCalendarDay(date) else date.plusYears(every.toLong())
    }

    private val onCalendarDays get() = monthDays.isNotEmpty() || days.isNotEmpty() || months.isNotEmpty()

    /** The next matching day of a custom monthly or yearly rule. */
    private fun nextCalendarDay(date: LocalDate): LocalDate {
        fun later(from: LocalDate) =
            if (unit == Unit.MONTH) from.plusMonths(every.toLong()) else from.plusYears(every.toLong())
        var period = if (unit == Unit.MONTH) date.withDayOfMonth(1) else date.withDayOfYear(1)
        repeat(MAX_EMPTY_PERIODS) {
            matching(period, date).firstOrNull { it > date }?.let { return it }
            period = later(period)
        }
        // A rule no date satisfies still moves forward.
        return later(date)
    }

    private fun matching(period: LocalDate, anchor: LocalDate): List<LocalDate> {
        val inPeriod = if (unit == Unit.MONTH) {
            listOf(period).filter { months.isEmpty() || it.monthValue in months }
        } else {
            months.ifEmpty { setOf(anchor.monthValue) }.sorted().map { period.withMonth(it) }
        }
        return inPeriod.flatMap { month ->
            val length = month.lengthOfMonth()
            fun chosen(day: Int) = days.isEmpty() || month.withDayOfMonth(day).dayOfWeek in days
            val found = when {
                monthDays.isNotEmpty() ->
                    monthDays.map { if (it < 0) length + 1 + it else it }.filter { it in 1..length && chosen(it) }
                days.isNotEmpty() -> (1..length).filter(::chosen)
                else -> listOf(minOf(dayOfMonth ?: anchor.dayOfMonth, length))
            }.distinct().sorted()
            val kept = if (positions.isEmpty()) found else
                positions.mapNotNull { found.getOrNull(if (it > 0) it - 1 else found.size + it) }.distinct().sorted()
            kept.map { month.withDayOfMonth(it) }
        }
    }

    /** The next chosen weekday; past the end of a week, [every] weeks on. */
    private fun nextChosenDay(date: LocalDate): LocalDate {
        fun place(day: DayOfWeek) = (day.value - weekStart.value + 7) % 7
        days.filter { place(it) > place(date.dayOfWeek) }.minByOrNull(::place)
            ?.let { return date.with(TemporalAdjusters.next(it)) }
        val start = date.with(TemporalAdjusters.previousOrSame(weekStart)).plusWeeks(every.toLong())
        return start.with(TemporalAdjusters.nextOrSame(days.minBy(::place)))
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
                    times = o.optInt("times", 1).takeIf {
                        unit == Unit.DAY && !o.optBoolean("weekdays") && o.optString("from") == "done"
                    }?.coerceIn(1, MAX_TIMES) ?: 1,
                    doneOn = o.optJSONArray("doneOn")?.let { list ->
                        (0 until list.length()).map { LocalDate.parse(list.getString(it)) }.toSet()
                    }.orEmpty(),
                    afterDone = o.optString("from") == "done",
                    weekdays = unit == Unit.DAY && o.optBoolean("weekdays"),
                    days = o.optJSONArray("days")?.takeIf { unit != Unit.DAY }?.let { list ->
                        WeeklyWindows.days((0 until list.length()).joinToString(",") { list.getString(it) })
                    }.orEmpty(),
                    leadMinutes = if (o.has("lead")) o.getLong("lead").takeIf { it in 0..MAX_LEAD_MINUTES } else null,
                    monthDays = o.ints("monthDays").filter { it != 0 && it in -31..31 }.toSet(),
                    positions = o.ints("pos").filter { it != 0 && it in -366..366 }.toSet(),
                    months = o.ints("months").filter { it in 1..12 }.toSet(),
                    weekStart = o.optString("wkst").takeIf { it.isNotEmpty() }
                        ?.let { WeeklyWindows.days(it).single() } ?: DayOfWeek.MONDAY,
                    until = o.optString("until").takeIf { it.isNotEmpty() }?.let(LocalDate::parse),
                    count = if (o.has("count")) o.getInt("count").coerceAtLeast(1) else null,
                    except = o.optJSONArray("except")?.let { list ->
                        (0 until list.length()).map { LocalDate.parse(list.getString(it)) }.toSet()
                    }.orEmpty(),
                )
            } catch (e: JSONException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            } catch (e: DateTimeException) {
                null
            }
        }

        private fun JSONObject.ints(name: String): List<Int> =
            optJSONArray(name)?.let { list -> (0 until list.length()).map { list.getInt(it) } }.orEmpty()

        private const val MAX_EMPTY_PERIODS = 500
        private const val MAX_LEAD_MINUTES = 10L * 366 * 24 * 60
        private const val MAX_TIMES = 999
    }
}

/** Whether this task comes round again: what a "Repeats" filter shows. */
val SyncTask.isRepeating: Boolean get() = Recurrence.parse(recurrenceJson) != null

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

/** [this] due at [due]; a monthly repeat follows it. Every change of a due date
 * outside an edit form goes through here. */
fun SyncTask.dueAt(due: Long?, zone: ZoneId): SyncTask =
    copy(deadlineEpochMillis = due, recurrenceJson = reanchored(recurrenceJson, deadlineEpochMillis, due, zone))

/** The instance that follows [task] once it is finished at [now], or null if it does
 * not repeat or its series has ended. Missed periods are skipped, not piled up.
 * One counted from when it is done follows only a finished [task]: a miss is not
 * a completion, and starts no countdown.
 *
 * A task whose locked times cover all of its work is a fixed one (auto-schedule
 * off), and the next is fixed at the same clock time. A lock on only part of the
 * work is a one-off move, which the next one does not take over. */
fun nextInstance(task: SyncTask, now: Long, zone: ZoneId = ZoneId.systemDefault()): SyncTask? {
    val rule = Recurrence.parse(task.recurrenceJson) ?: return null
    if (rule.afterDone && !task.completed) return null
    fun local(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone)
    /** How many instances of a counted series this move passes. */
    var used = 0
    val window = if (rule.times > 1) rule.window(local(now).toLocalDate()) else null
    fun following(from: LocalDate, stepper: Recurrence = rule): LocalDate? {
        if (window != null) {
            used = 1
            if (rule.count != null && used >= rule.count) return null
            var opens = window.second
            while (opens in rule.except) opens = opens.plusDays(1)
            return opens.takeIf { rule.until == null || it <= rule.until }
        }
        var date = from
        do {
            date = stepper.step(date)
            used++
            if (rule.count != null && used >= rule.count) return null
            if (rule.until != null && date > rule.until) return null
        } while (date in rule.except)
        return date
    }
    val deadline = task.deadlineEpochMillis?.let { due ->
        fun at(date: LocalDate) = date.atTime(local(due).toLocalTime()).atZone(zone).toInstant().toEpochMilli()
        if (rule.afterDone) {
            // Counted from today, so the month anchor does not apply.
            at(following(local(now).toLocalDate(), rule.copy(dayOfMonth = null)) ?: return null)
        } else {
            var date = local(due).toLocalDate()
            var next: Long
            do {
                date = following(date) ?: return null
                next = at(date)
            } while (next <= now)
            next
        }
    }
    // Not to be started before the period it belongs to, or as long before the
    // due time as the user chose.
    val lead = rule.leadMinutes.takeIf { window == null }
    val locked = pins(task.pinnedBlocksJson)
    val fixed = locked.takeIf { spans ->
        spans.sumOf { it.duration.toMillis() } >= maxOf(1, task.estimatedDurationMillis)
    }
    val undated = when {
        deadline != null -> null
        fixed == null || rule.afterDone -> following(local(now).toLocalDate()) ?: return null
        // A fixed one keeps to its own series of days.
        else -> {
            var date = local(fixed.first().start.toEpochMilli()).toLocalDate()
            val time = local(fixed.first().start.toEpochMilli()).toLocalTime()
            do {
                date = following(date) ?: return null
            } while (date.atTime(time).atZone(zone).toInstant().toEpochMilli() <= now)
            date
        }
    }
    val start = if (window != null) {
        // Not before the day the count drops below [times].
        (deadline?.let { local(it).toLocalDate() } ?: undated!!).atStartOfDay(zone).toInstant().toEpochMilli()
    } else if (lead != null && deadline != null) {
        local(deadline).toLocalDateTime().minusMinutes(lead).atZone(zone).toInstant().toEpochMilli()
    } else if (lead != null) {
        undated!!.atTime(local(task.earliestStartEpochMillis).toLocalTime())
            .atZone(zone).toInstant().toEpochMilli()
    } else if (deadline == null) {
        undated!!.atStartOfDay(zone).toInstant().toEpochMilli()
    } else {
        val last = if (rule.afterDone) local(now) else local(task.deadlineEpochMillis!!)
        val after = last.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        minOf(after, deadline)
    }
    val moved = fixed?.let { spans ->
        // As many days on as the due date, or the day itself where there is none.
        val from = local(task.deadlineEpochMillis ?: spans.first().start.toEpochMilli()).toLocalDate()
        val to = deadline?.let { local(it).toLocalDate() } ?: undated!!
        val days = ChronoUnit.DAYS.between(from, to)
        spans.map {
            val at = local(it.start.toEpochMilli()).plusDays(days).toInstant()
            TimeSpan(at, at + it.duration)
        }
    }
    return task.copy(
        recurrenceJson = if (rule.count == null && window == null) task.recurrenceJson else
            rule.copy(count = rule.count?.let { it - used }, doneOn = window?.first.orEmpty()).toJson(),
        id = nextInstanceId(task.id), completed = false, completedDurationMillis = 0, spentJson = "{}", partsJson = "{}",
        itemsJson = freshItems(task.itemsJson), claudeMillis = 0, claudeWhy = null, sheet = null, assessment = null,
        earliestStartEpochMillis = start, deadlineEpochMillis = deadline,
        pinnedBlocksJson = moved?.let { encodePins(it) } ?: "[]", sourceProvider = null, sourceId = null, placedAfter = null,
        waitingOn = null, checkAgainEpochMillis = null, createdAtEpochMillis = null, completedAtEpochMillis = null,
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
        sameRule(previous.recurrenceJson, successor.recurrenceJson) && successor.details == previous.details &&
        successor.waitingOn == null && partsKept(previous, successor) &&
        (successor.deadlineEpochMillis ?: -1L) == made
}

/** Equal but for what each repeat changes: the instances left and the days done. */
private fun sameRule(a: String?, b: String?): Boolean {
    if (a == b) return true
    val first = Recurrence.parse(a) ?: return false
    fun Recurrence.asSet() = copy(count = null, doneOn = emptySet())
    return first.asSet() == Recurrence.parse(b)?.asSet()
}

/** The instance [id] repeats, or null if it is the first. */
fun previousInstanceId(id: String): String? {
    val n = id.substringAfterLast('~', "").toIntOrNull() ?: return null
    return if (n <= 1) id.substringBeforeLast('~') else id.substringBeforeLast('~') + "~" + (n - 1)
}

/** Whether [task] was made by finishing the one before it. */
fun isRepeat(task: SyncTask): Boolean = task.sourceProvider == null && previousInstanceId(task.id) != null &&
    runCatching { JSONObject(task.sourceJson.orEmpty()).has("repeatDeadline") }.getOrDefault(false)
