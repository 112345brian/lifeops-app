package com.lifeops.briefing.scheduling

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * What [dayPlan] looks at on [date]. With default hours set, the whole day,
 * since each task's hours say when; a task with none keeps to [from]..[until],
 * as every task does without default hours.
 */
fun planningDay(
    tasks: List<Due>, sets: HourSets, date: LocalDate, zone: ZoneId, from: LocalTime, until: LocalTime,
): Pair<List<Due>, TimeSpan> {
    fun at(day: LocalDate, time: LocalTime) = day.atTime(time).atZone(zone).toInstant()
    if (sets.byId(sets.defaultId) == null) return tasks to TimeSpan(at(date, from), at(date, until))
    val kept = tasks.map {
        if (sets.windowsFor(it.hours, it.tags) == null) it.copy(hours = "daily $from-$until") else it
    }
    return kept to TimeSpan(at(date, LocalTime.MIDNIGHT), at(date.plusDays(1), LocalTime.MIDNIGHT))
}

/**
 * The optional "schedule for the day": fills the window with [tasks] in the
 * order given, taking as much of each as fits, around the [busy] time. Unlike
 * [scheduleTasks] a long task may appear in part, because the rest can happen
 * another day, or after an event. Nothing is placed before its earliest start,
 * or before everything in its [Due.after] is placed in full; an id there that is
 * not in [tasks] holds it back.
 * A task's buffers are kept free around each piece of it, clear of the busy
 * time, the window and its hours; the pieces returned are the work alone.
 * All the work placed, whatever hours each task keeps to, adds up to no more
 * than [limit], the day's maximum.
 */
fun dayPlan(
    tasks: List<Due>, window: TimeSpan, now: Instant, busy: List<TimeSpan> = emptyList(),
    zone: ZoneId = ZoneId.systemDefault(),
    sets: HourSets = HourSets(),
    limit: Duration? = null,
): List<Pair<String, TimeSpan>> {
    @Suppress("NAME_SHADOWING")
    val tasks = planParts(tasks)
    val gaps = mutableListOf<TimeSpan>()
    var free = maxOf(window.start, now)
    for (span in busy.sortedBy { it.start }) {
        if (span.start >= window.end) break
        if (span.start > free) gaps += TimeSpan(free, span.start)
        free = maxOf(free, span.end)
    }
    if (free < window.end) gaps += TimeSpan(free, window.end)
    // Each task's own hours, within this window.
    val open = tasks.map { task ->
        sets.windowsFor(task.hours, task.tags)?.spans(zone, window.start, window.end)?.map { it.start to it.end }
    }
    // Where each stretch of free time really ends, before it is cut below.
    val stretches = gaps.toList()
    // Cut the free time where something becomes startable or its hours begin, so
    // it can be placed from then.
    val cuts = tasks.map { it.earliest } + open.flatMap { it.orEmpty().map { span -> span.first } }
    for (start in cuts.distinct().sorted()) {
        val i = gaps.indexOfFirst { it.start < start && start < it.end }
        if (i < 0) continue
        val gap = gaps[i]
        gaps[i] = TimeSpan(gap.start, start)
        gaps.add(i + 1, TimeSpan(start, gap.end))
    }

    val remaining = tasks.map { it.remaining }.toMutableList()
    val blocks = mutableListOf<Pair<String, TimeSpan>>()
    val index = tasks.indices.associateBy { tasks[it].id }
    // A buffer may run past a cut, so where the last one ended is carried on.
    var taken = Instant.MIN
    var left = limit
    for (gap in gaps) {
        var cursor = maxOf(gap.start, taken)
        val stretch = stretches.first { gap.start >= it.start && gap.end <= it.end }.end
        // Where task i can run with the cursor here, and for how long; null when it cannot go there.
        fun fitting(i: Int): Pair<Instant, Duration>? {
            val task = tasks[i]
            if (task.earliest > cursor || cursor >= gap.end) return null
            if (task.after.any { id -> index[id]?.let { remaining[it] > Duration.ZERO } ?: true }) return null
            val hours = open[i]?.let { spans -> spans.firstOrNull { cursor >= it.first && cursor < it.second } ?: return null }
            // Carrying straight on with the same task needs no second buffer.
            val last = blocks.lastOrNull()?.takeIf { it.first == task.id && it.second.end + task.bufferAfter == cursor }
            val start = last?.second?.end ?: (cursor + task.bufferBefore)
            var end = minOf(gap.end, stretch - task.bufferAfter)
            if (hours != null) end = minOf(end, hours.second - task.bufferAfter)
            var length = minOf(remaining[i], Duration.between(start, end))
            left?.let { length = minOf(length, it) }
            // A sliver at the end of a free stretch is not worth starting on.
            if (length <= Duration.ZERO || (length < remaining[i] && (task.whole || length < task.minBlock))) return null
            return start to length
        }
        // Looked through from the top each time: finishing one can free an earlier one.
        while (true) {
            val (i, place) = tasks.indices.firstNotNullOfOrNull { i -> fitting(i)?.let { i to it } } ?: break
            val (start, length) = place
            val task = tasks[i]
            val last = blocks.lastOrNull()
            if (last != null && last.first == task.id && last.second.end + task.bufferAfter == cursor) {
                blocks[blocks.lastIndex] = task.id to TimeSpan(last.second.start, start + length)
            } else blocks += task.id to TimeSpan(start, start + length)
            remaining[i] = remaining[i] - length
            left = left?.minus(length)
            cursor = start + length + task.bufferAfter
            taken = cursor
        }
    }
    return blocks
}
