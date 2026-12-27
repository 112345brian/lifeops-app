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
 * another day, or after an event. Nothing is placed before its earliest start.
 * A task's buffers are kept free around each piece of it, clear of the busy
 * time, the window and its hours; the pieces returned are the work alone.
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
    // A buffer may run past a cut, so where the last one ended is carried on.
    var taken = Instant.MIN
    for (gap in gaps) {
        var cursor = maxOf(gap.start, taken)
        val stretch = stretches.first { gap.start >= it.start && gap.end <= it.end }.end
        tasks.forEachIndexed { i, task ->
            if (task.earliest > cursor || cursor >= gap.end) return@forEachIndexed
            val hours = open[i]?.let { spans -> spans.firstOrNull { cursor >= it.first && cursor < it.second } ?: return@forEachIndexed }
            // Carrying straight on with the same task needs no second buffer.
            val last = blocks.lastOrNull()?.takeIf { it.first == task.id && it.second.end + task.after == cursor }
            val start = last?.second?.end ?: (cursor + task.before)
            var end = minOf(gap.end, stretch - task.after)
            if (hours != null) end = minOf(end, hours.second - task.after)
            val length = minOf(remaining[i], Duration.between(start, end))
            // A sliver at the end of a free stretch is not worth starting on.
            if (length <= Duration.ZERO || (length < remaining[i] && (task.whole || length < task.minBlock))) return@forEachIndexed
            if (last != null) {
                blocks[blocks.lastIndex] = task.id to TimeSpan(last.second.start, start + length)
            } else blocks += task.id to TimeSpan(start, start + length)
            remaining[i] = remaining[i] - length
            cursor = start + length + task.after
            taken = cursor
        }
    }
    return blocks
}
