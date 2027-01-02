package com.lifeops.briefing.scheduling

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Effort still owed on one task, when it can start and when it is owed by. */
data class Due(
    val id: String,
    val remaining: Duration,
    val deadline: Instant,
    val earliest: Instant = Instant.MIN,
    val priority: Int = 0,
    /** The task's scheduling hours as stored (see [HourSets]); null follows [tags] and the default. */
    val hours: String? = null,
    /** The shortest piece worth placing in a day schedule. */
    val minBlock: Duration = Duration.ofMinutes(15),
    /** Placed in one piece or not at all. */
    val whole: Boolean = false,
    /** Its tags, any of which may have scheduling hours; the first that has wins. */
    val tags: List<String> = emptyList(),
    /** Time kept free before and after the work. */
    val bufferBefore: Duration = Duration.ZERO,
    val bufferAfter: Duration = Duration.ZERO,
    /** Open tasks that must be finished before this one. */
    val after: List<String> = emptyList(),
)

/** Time to spare once this task and everything due before it is done; negative is a shortfall. */
data class Fit(
    val spare: Duration,
    val needed: Duration,
    val overdue: Boolean,
    /** Days past the deadline the work would finish; null when it fits or never would. */
    val lateDays: Long? = null,
    /** When short: another task, of no higher priority, whose moving would close the whole gap. */
    val move: String? = null,
    /** Left out of the plan by auto-ignore. */
    val ignored: Boolean = false,
    /** When the plan finishes it; null where it places none of it. */
    val finish: Instant? = null,
    /** Missed too long ago to be still counted: it takes no hours and is left off the sign. */
    val released: Boolean = false,
) {
    val short: Boolean get() = overdue || spare.isNegative
    /** Fits, but with less than a quarter of the work to spare. */
    val tight: Boolean get() = !short && spare < needed.dividedBy(4)
}

/** A missed task is asked about, and keeps its hours, for this long. */
val MISSED_FOR: Duration = Duration.ofDays(7)

private fun released(task: Due, now: Instant) = task.deadline < now.minus(MISSED_FOR)

/** [tasks] with a deadline missed long ago taken away, so that only what waits for one still counts it. */
private fun counted(tasks: List<Due>, now: Instant) =
    tasks.map { if (released(it, now)) it.copy(deadline = Instant.MAX) else it }

/**
 * Answers "is there enough time?" without saying when to do anything. Each day
 * offers what [hours] says, less whatever part of today has already gone. Work
 * due earlier is counted first, so a deadline fits only if everything due by
 * then does. Work that cannot start until later only has the time from then:
 * for each such start, everything that has to be done between it and the
 * deadline must fit between them. A day with [busy] time offers no more than is
 * left free of it between 08:00 and 22:00, so a full calendar lowers the day and
 * a short appointment does not. [busy] must not overlap itself (see [busySpans]).
 *
 * A task others wait for ([Due.after]) is owed by their deadlines too, is counted
 * before them, and is no better off than they are. One with [Instant.MAX] as its
 * deadline has none of its own, and gets a verdict only if a task waiting for it
 * has one.
 *
 * A task missed more than [MISSED_FOR] ago is still overdue, but its work takes
 * no hours from the others unless one of them waits for it.
 */
fun fits(
    tasks: List<Due>, now: Instant, hours: WorkHours, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): Map<String, Fit> {
    @Suppress("NAME_SHADOWING")
    val tasks = planParts(tasks)
    val calendar = Capacity(now, hours, zone, busy)
    // Overdue goes by a task's own deadline, not one taken from what waits for it.
    val past = tasks.filter { it.deadline <= now }.mapTo(mutableSetOf()) { it.id }
    val old = tasks.filter { released(it, now) }.associateBy { it.id }
    val work = counted(tasks, now)
    val chain = Chain(work)
    // Buffers take time too; counted once, as if each task were done in one piece.
    val ordered = work.map {
        it.copy(remaining = it.remaining + it.bufferBefore + it.bufferAfter, deadline = chain.deadline(it), earliest = chain.earliest(it))
    }
        .filter { it.deadline != Instant.MAX }
        .sortedWith(compareBy<Due> { it.deadline }.thenBy { chain.depth(it) }.thenBy { it.id })
    val starts = ordered.map { maxOf(it.earliest, now) }
    // Work that has to happen at or after each possible start, counted in deadline order.
    val needed = starts.toSortedSet().plus(now).associateWith { Duration.ZERO }.toMutableMap()
    val windows = ordered.map { hours.sets.windowsFor(it.hours, it.tags) }
    val unions = unionsOf(windows.filterNotNull())
    calendar.anyHours = windows.filterNotNull().reduceOrNull { all, next -> all + next }
    val verdicts = ordered.withIndex().associate { (index, task) ->
        val own = starts[index]
        for (entry in needed) if (entry.key <= own) entry.setValue(entry.value + task.remaining)
        val relevant = needed.filterKeys { it <= own }
        val spares = relevant.mapValues { (from, work) -> calendar.between(from, task.deadline) - work }
        val binding = spares.minBy { it.value }
        val overdue = task.id in past
        val short = !overdue && binding.value.isNegative
        var lateDays: Long? = null
        // The hours this task keeps to, with what each union of them has left.
        var rooms: List<Pair<TaskWindows, Duration>> = emptyList()
        var alone: Duration? = null
        if (short) {
            // The last start to run out of time decides when it can all be done.
            val finishes = relevant.filterKeys { spares.getValue(it).isNegative }
                .map { (from, work) -> calendar.finishDate(from, work) }
            if (finishes.none { it == null }) {
                val due = task.deadline.minusMillis(1).atZone(zone).toLocalDate()
                lateDays = maxOf(1, ChronoUnit.DAYS.between(due, finishes.filterNotNull().max()))
            }
        }
        // Work kept to its own hours must also fit inside those.
        var spare = binding.value
        val window = windows[index]
        if (window != null && !overdue) {
            fun inside(of: TaskWindows, from: Instant) = calendar.inside(of, from, task.deadline)
            // What must be done inside each union of pools, by this deadline.
            val demand = unions.map { union ->
                (0..index).fold(Duration.ZERO) { sum, i ->
                    if (windows[i]?.let(union::contains) == true) sum + ordered[i].remaining else sum
                }
            }
            // Work already short in pools this task is not wholly part of cannot take more than they hold.
            val excess = unions.indices.filter { !unions[it].contains(window) && !demand[it].isZero }
                .map { unions[it] to demand[it] - inside(unions[it], now) }.filter { it.second > Duration.ZERO }
            var bound: TaskWindows = window
            var shared = Duration.ZERO
            var together: Duration? = null
            val lefts = mutableListOf<Pair<TaskWindows, Duration>>()
            for ((i, union) in unions.withIndex()) {
                if (!union.contains(window)) continue
                val lost = excess.filter { union.contains(it.first) }.maxOfOrNull { it.second } ?: Duration.ZERO
                val left = inside(union, now) - (demand[i] - lost)
                lefts += union to left
                if (together == null || left < together) {
                    together = left
                    bound = union
                    shared = demand[i] - lost
                }
            }
            checkNotNull(together)
            val inOwn = inside(window, own) - task.remaining
            spare = minOf(spare, together, inOwn)
            rooms = lefts
            alone = inOwn
            // Late within its hours, even where the day as a whole would do.
            val finishes = listOfNotNull(
                if (together.isNegative) Triple(bound, now, shared) else null,
                if (inOwn.isNegative) Triple(window, own, task.remaining) else null,
            ).map { (of, from, work) -> calendar.finishInside(of, from, work) }
            if (finishes.isNotEmpty()) {
                val due = task.deadline.minusMillis(1).atZone(zone).toLocalDate()
                lateDays = if (finishes.any { it == null }) null else {
                    maxOf(lateDays ?: 1L, ChronoUnit.DAYS.between(due, finishes.filterNotNull().max()))
                }
            }
        }
        // Whether taking task [i] out would leave nothing missing anywhere this one is short.
        fun closes(i: Int): Boolean {
            val freed = ordered[i].remaining
            val days = spares.all { (from, left) -> !(left + if (starts[i] >= from) freed else Duration.ZERO).isNegative }
            val hoursToo = alone?.isNegative != true && rooms.all { (union, left) ->
                !(left + if (windows[i]?.let(union::contains) == true) freed else Duration.ZERO).isNegative
            }
            return days && hoursToo
        }
        // What others wait for keeps their deadline, so a later one of its own moves nothing.
        val move = if (overdue || !spare.isNegative) null else (0 until index)
            .filter { ordered[it].priority <= task.priority && !chain.awaited(ordered[it].id) && closes(it) }
            .map { ordered[it] }
            .minWithOrNull(compareBy<Due> { it.priority }.thenByDescending { it.deadline }.thenBy { it.id })?.id
        task.id to Fit(spare, needed.getValue(binding.key), overdue, lateDays, move)
    }
    // One nothing waits for was left out above; it is still overdue.
    val dropped = old.filterKeys { it !in verdicts }.mapValues { (_, task) ->
        val needed = task.remaining + task.bufferBefore + task.bufferAfter
        Fit(needed.negated(), needed, overdue = true, released = true)
    }
    val worst = chain.worst(ordered, verdicts)
    return worst + dropped + worst.filterKeys { it in old }.mapValues { it.value.copy(released = true) }
}

/** What one of the coming days is owed, and what it has to give. */
data class DayLoad(val date: LocalDate, val due: Duration, val free: Duration)

/**
 * The next [days] days, today first. Work counts on the day it is owed by,
 * overdue work today, buffers included; a task others wait for is owed by
 * their deadlines. Hours only: nothing is placed.
 */
fun dayLoads(
    tasks: List<Due>, now: Instant, hours: WorkHours, zone: ZoneId, busy: List<TimeSpan> = emptyList(), days: Int = 7,
): List<DayLoad> {
    val calendar = Capacity(now, hours, zone, busy)
    calendar.anyHours = tasks.mapNotNull { hours.sets.windowsFor(it.hours, it.tags) }.reduceOrNull { all, next -> all + next }
    val work = counted(tasks, now)
    val chain = Chain(work)
    val today = now.atZone(zone).toLocalDate()
    fun midnight(date: LocalDate) = date.atStartOfDay(zone).toInstant()
    val end = midnight(today.plusDays(days.toLong()))
    val owed = work.mapNotNull { task ->
        val deadline = chain.deadline(task).takeIf { it <= end } ?: return@mapNotNull null
        maxOf(today, deadline.minusMillis(1).atZone(zone).toLocalDate()) to
            task.remaining + task.bufferBefore + task.bufferAfter
    }.groupBy({ it.first }, { it.second })
    return (0 until days).map { offset ->
        val date = today.plusDays(offset.toLong())
        DayLoad(date, owed[date].orEmpty().fold(Duration.ZERO, Duration::plus),
            calendar.between(maxOf(now, midnight(date)), midnight(date.plusDays(1))))
    }
}

private const val MAX_UNIONS = 256

/** Each distinct choice of pools and the unions of them, where tasks can crowd
 * each other. Bounded, with the choices themselves always among them. */
private fun unionsOf(windows: List<TaskWindows>): List<TaskWindows> {
    val found = LinkedHashMap<String, TaskWindows>()
    val distinct = windows.distinctBy { it.key }
    distinct.forEach { found[it.key] = it }
    for (window in distinct) {
        for (other in found.values.toList()) {
            if (found.size >= MAX_UNIONS) return found.values.toList()
            val union = other + window
            found.putIfAbsent(union.key, union)
        }
    }
    return found.values.toList()
}

/** What waiting does to deadlines, start dates and verdicts. */
private class Chain(tasks: List<Due>) {
    private val byId = tasks.associateBy { it.id }
    private val followers = HashMap<String, MutableList<String>>().also { map ->
        for (task in tasks) for (id in task.after) if (id in byId) map.getOrPut(id) { mutableListOf() } += task.id
    }
    private val deadlines = HashMap<String, Instant>()
    private val starts = HashMap<String, Instant>()
    private val depths = HashMap<String, Int>()

    fun awaited(id: String): Boolean = id in followers

    // Each is remembered before it is worked out, so that a loop ends.
    fun deadline(task: Due): Instant = deadlines[task.id] ?: run {
        deadlines[task.id] = task.deadline
        followers[task.id].orEmpty().fold(task.deadline) { at, id -> minOf(at, deadline(byId.getValue(id))) }
            .also { deadlines[task.id] = it }
    }

    fun earliest(task: Due): Instant = starts[task.id] ?: run {
        starts[task.id] = task.earliest
        task.after.mapNotNull(byId::get).fold(task.earliest) { at, before -> maxOf(at, earliest(before)) }
            .also { starts[task.id] = it }
    }

    /** How many tasks deep in a chain, so that what is waited for is counted first. */
    fun depth(task: Due): Int = depths[task.id] ?: run {
        depths[task.id] = 0
        task.after.mapNotNull(byId::get).fold(0) { most, before -> maxOf(most, depth(before) + 1) }
            .also { depths[task.id] = it }
    }

    /** A task has no more time to spare than what waits for it. */
    fun worst(ordered: List<Due>, verdicts: Map<String, Fit>): Map<String, Fit> {
        if (followers.isEmpty()) return verdicts
        val out = verdicts.toMutableMap()
        for (task in ordered.asReversed()) {
            for (next in followers[task.id].orEmpty().mapNotNull(out::get)) {
                val own = out.getValue(task.id)
                if (next.spare < own.spare) {
                    out[task.id] = own.copy(spare = next.spare, needed = next.needed, lateDays = next.lateDays, move = next.move)
                }
            }
        }
        return out
    }
}

private val DAY_START = LocalTime.of(8, 0)
private val DAY_END = LocalTime.of(22, 0)
/** How far ahead to look for when late work would be done. */
private const val HORIZON_DAYS = 1100

/** The time on offer between two moments, remembering whole days already worked out. */
private class Capacity(
    now: Instant, private val hours: WorkHours, private val zone: ZoneId, private val busy: List<TimeSpan>,
) {
    private val first: LocalDate = now.atZone(zone).toLocalDate()
    /** Entry k is the time on offer in the k whole days from [first]. */
    private val totals = mutableListOf(Duration.ZERO)
    /** Every task's hours together; set before anything is asked. */
    var anyHours: TaskWindows? = null

    private fun midnight(date: LocalDate): Instant = date.atStartOfDay(zone).toInstant()

    /** The time on offer in one stretch that does not cross midnight. */
    private fun part(from: Instant, to: Instant): Duration {
        // Hours outside 08:00 to 22:00 are still there when a busy calendar fills that.
        val byDay = waking(from, to)
        return anyHours?.let { maxOf(byDay, inside(it, from, to)) } ?: byDay
    }

    private fun waking(from: Instant, to: Instant): Duration {
        val date = from.atZone(zone).toLocalDate()
        val offered = minOf(hours.on(date), Duration.between(from, to))
        val open = maxOf(from, date.atTime(DAY_START).atZone(zone).toInstant())
        val close = minOf(to, date.atTime(DAY_END).atZone(zone).toInstant())
        if (open >= close) return offered
        val taken = busy.fold(Duration.ZERO) { sum, span ->
            val start = maxOf(span.start, open)
            val stop = minOf(span.end, close)
            if (start < stop) sum + Duration.between(start, stop) else sum
        }
        return if (taken.isZero) offered else minOf(offered, Duration.between(open, close) - taken)
    }

    private fun upTo(days: Int): Duration {
        while (totals.size <= days) {
            val date = first.plusDays(totals.size - 1L)
            totals += totals.last() + part(midnight(date), midnight(date.plusDays(1)))
        }
        return totals[days]
    }

    private fun index(date: LocalDate): Int = ChronoUnit.DAYS.between(first, date).toInt()

    /** [from] must not be before now. */
    fun between(from: Instant, to: Instant): Duration {
        if (from >= to) return Duration.ZERO
        val start = from.atZone(zone).toLocalDate()
        val end = to.atZone(zone).toLocalDate()
        if (start == end) return part(from, to)
        val last = midnight(end)
        return part(from, midnight(start.plusDays(1))) + (upTo(index(end)) - upTo(index(start) + 1)) +
            if (to > last) part(last, to) else Duration.ZERO
    }

    private val seen = mutableMapOf<Triple<String, Instant, Instant>, Duration>()

    /** Time on offer inside [window] between two moments, no day over its own hours. */
    fun inside(window: TaskWindows, from: Instant, to: Instant): Duration {
        if (from >= to) return Duration.ZERO
        return seen.getOrPut(Triple(window.key, from, to)) {
            val perDay = mutableMapOf<LocalDate, Duration>()
            val end = minOf(to, from.plus(Duration.ofDays(HORIZON_DAYS.toLong())))
            for (span in window.spans(zone, from, end)) {
                // Each day's share counts against that day's hours.
                var start = span.start
                while (start < span.end) {
                    val day = start.atZone(zone).toLocalDate()
                    val stop = minOf(span.end, midnight(day.plusDays(1)))
                    val free = busy.fold(Duration.between(start, stop)) { left, taken ->
                        val a = maxOf(taken.start, start)
                        val b = minOf(taken.end, stop)
                        if (a < b) left - Duration.between(a, b) else left
                    }
                    perDay[day] = minOf(hours.on(day), (perDay[day] ?: Duration.ZERO) + free)
                    start = stop
                }
            }
            perDay.values.fold(Duration.ZERO, Duration::plus)
        }
    }

    /** [finishDate] for work kept inside [window]. */
    fun finishInside(window: TaskWindows, from: Instant, work: Duration): LocalDate? {
        var date = from.atZone(zone).toLocalDate()
        var start = from
        var done = Duration.ZERO
        repeat(HORIZON_DAYS) {
            val next = midnight(date.plusDays(1))
            done += inside(window, start, next)
            if (done >= work) return date
            date = date.plusDays(1)
            start = next
        }
        return null
    }

    /** The day by which [work] started at [from] is done; null if not within [HORIZON_DAYS]. */
    fun finishDate(from: Instant, work: Duration): LocalDate? {
        var date = from.atZone(zone).toLocalDate()
        var done = part(from, midnight(date.plusDays(1)))
        repeat(HORIZON_DAYS) {
            if (done >= work) return date
            date = date.plusDays(1)
            done += part(midnight(date), midnight(date.plusDays(1)))
        }
        return null
    }
}

/** A length of time as "45 min", "3 h" or "2 h 30 min". */
fun Duration.words(): String {
    val minutes = abs().toMinutes()
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h" + (minutes % 60).let { if (it == 0L) "" else " $it min" }
}

/** "late by 2 days", or how much time is missing when it would never be done. */
fun Fit.howShort(): String = lateDays?.let { "Late by $it ${if (it == 1L) "day" else "days"}" } ?: "Short by ${spare.words()}"

/** What a model is told of a task pressed for time; null for one with time to spare. */
fun Fit.pressure(): String? = when {
    short -> "SHORT: ${howShort()}"
    tight -> "TIGHT: ${spare.words()} to spare"
    else -> null
}

/** The verdict in words, the same on phone and desktop. [id] is the task it is shown on. */
fun Fit.label(id: String, title: (String) -> String?): String = when {
    ignored -> "Ignored"
    overdue -> "Overdue"
    short -> "Short ${spare.words()}" + (move?.takeIf { it != id }?.let(title)?.let { ". Move $it" } ?: "")
    tight -> "Tight, ${spare.words()} to spare"
    else -> "Enough time, ${spare.words()} to spare"
}
