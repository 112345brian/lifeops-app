package com.lifeops.briefing.scheduling

import java.time.Duration
import java.time.Instant

/**
 * The optional "schedule for the day": fills the window with [tasks] in the
 * order given, taking as much of each as fits. Unlike [scheduleTasks] a long
 * task may appear in part, because the rest can happen another day.
 */
fun dayPlan(tasks: List<Due>, window: TimeSpan, now: Instant): List<Pair<String, TimeSpan>> {
    var cursor = maxOf(window.start, now)
    val blocks = mutableListOf<Pair<String, TimeSpan>>()
    for (task in tasks) {
        val left = Duration.between(cursor, window.end)
        val length = minOf(task.remaining, left)
        // A sliver at the end of the day is not worth starting on.
        if (length <= Duration.ZERO || (length < task.remaining && length < Duration.ofMinutes(15))) continue
        blocks += task.id to TimeSpan(cursor, cursor + length)
        cursor += length
    }
    return blocks
}
