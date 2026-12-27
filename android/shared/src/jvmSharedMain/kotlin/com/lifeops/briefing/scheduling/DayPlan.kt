package com.lifeops.briefing.scheduling

import com.lifeops.briefing.availability.WeeklyWindows
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The optional "schedule for the day": fills the window with [tasks] in the
 * order given, taking as much of each as fits, around the [busy] time. Unlike
 * [scheduleTasks] a long task may appear in part, because the rest can happen
 * another day, or after an event. Nothing is placed before its earliest start,
 * or before everything in its [Due.after] is placed in full; an id there that is
 * not in [tasks] holds it back.
 */
fun dayPlan(
    tasks: List<Due>, window: TimeSpan, now: Instant, busy: List<TimeSpan> = emptyList(),
    zone: ZoneId = ZoneId.systemDefault(),
): List<Pair<String, TimeSpan>> {
    val gaps = mutableListOf<TimeSpan>()
    var free = maxOf(window.start, now)
    for (span in busy.sortedBy { it.start }) {
        if (span.start >= window.end) break
        if (span.start > free) gaps += TimeSpan(free, span.start)
        free = maxOf(free, span.end)
    }
    if (free < window.end) gaps += TimeSpan(free, window.end)
    // Each task's own hours, within this window.
    fun at(local: LocalDateTime) = local.atZone(zone).toInstant()
    val open = tasks.map { task ->
        WeeklyWindows.read(task.hours)?.spans(
            LocalDateTime.ofInstant(window.start, zone), LocalDateTime.ofInstant(window.end, zone),
        )?.map { at(it.start) to at(it.end) }
    }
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
    for (gap in gaps) {
        var cursor = gap.start
        // How long task i can run from the cursor; null when it cannot go there.
        fun fitting(i: Int): Duration? {
            val task = tasks[i]
            if (task.earliest > cursor) return null
            if (task.after.any { id -> index[id]?.let { remaining[it] > Duration.ZERO } ?: true }) return null
            val hours = open[i]?.let { spans -> spans.firstOrNull { cursor >= it.first && cursor < it.second } ?: return null }
            val end = if (hours == null) gap.end else minOf(gap.end, hours.second)
            val length = minOf(remaining[i], Duration.between(cursor, end))
            // A sliver at the end of a free stretch is not worth starting on.
            if (length <= Duration.ZERO || (length < remaining[i] && (task.whole || length < task.minBlock))) return null
            return length
        }
        // Looked through from the top each time: finishing one can free an earlier one.
        while (true) {
            val (i, length) = tasks.indices.firstNotNullOfOrNull { i -> fitting(i)?.let { i to it } } ?: break
            val task = tasks[i]
            val last = blocks.lastOrNull()
            if (last != null && last.first == task.id && last.second.end == cursor) {
                blocks[blocks.lastIndex] = task.id to TimeSpan(last.second.start, cursor + length)
            } else blocks += task.id to TimeSpan(cursor, cursor + length)
            remaining[i] = remaining[i] - length
            cursor += length
        }
    }
    return blocks
}
