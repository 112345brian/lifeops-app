package com.lifeops.briefing.scheduling

import java.time.Duration
import java.time.Instant

/**
 * The optional "schedule for the day": fills the window with [tasks] in the
 * order given, taking as much of each as fits, around the [busy] time. Unlike
 * [scheduleTasks] a long task may appear in part, because the rest can happen
 * another day, or after an event. Nothing is placed before its earliest start.
 */
fun dayPlan(
    tasks: List<Due>, window: TimeSpan, now: Instant, busy: List<TimeSpan> = emptyList(),
): List<Pair<String, TimeSpan>> {
    val gaps = mutableListOf<TimeSpan>()
    var free = maxOf(window.start, now)
    for (span in busy.sortedBy { it.start }) {
        if (span.start >= window.end) break
        if (span.start > free) gaps += TimeSpan(free, span.start)
        free = maxOf(free, span.end)
    }
    if (free < window.end) gaps += TimeSpan(free, window.end)
    // Cut the free time where something becomes startable, so it can be placed from then.
    for (start in tasks.map { it.earliest }.distinct().sorted()) {
        val i = gaps.indexOfFirst { it.start < start && start < it.end }
        if (i < 0) continue
        val gap = gaps[i]
        gaps[i] = TimeSpan(gap.start, start)
        gaps.add(i + 1, TimeSpan(start, gap.end))
    }

    val remaining = tasks.map { it.remaining }.toMutableList()
    val blocks = mutableListOf<Pair<String, TimeSpan>>()
    for (gap in gaps) {
        var cursor = gap.start
        tasks.forEachIndexed { i, task ->
            if (task.earliest > cursor) return@forEachIndexed
            val length = minOf(remaining[i], Duration.between(cursor, gap.end))
            // A sliver at the end of a free stretch is not worth starting on.
            if (length <= Duration.ZERO || (length < remaining[i] && length < Duration.ofMinutes(15))) return@forEachIndexed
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
