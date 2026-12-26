package com.lifeops.briefing.scheduling

import java.time.Duration
import java.time.Instant

/** Pure greedy planner: failure means this policy could not place work, not mathematical infeasibility. */
fun scheduleTasks(
    tasks: List<PlanningTask>,
    availability: List<TimeSpan>,
    busy: List<TimeSpan> = emptyList(),
    previous: Map<String, List<TimeSpan>> = emptyMap(),
    advice: List<PriorityAdvice> = emptyList(),
    preferences: List<SavedPreference> = emptyList(),
    aiEnabled: Boolean = false,
): ScheduleResult {
    require(tasks.map { it.id }.distinct().size == tasks.size) { "Duplicate task IDs" }
    val accepted = acceptedAdvice(tasks, advice, preferences, aiEnabled)
    val adjustments = accepted.associate { it.taskId to it.adjustment }
    val windows = merge(availability)
    val occupied = busy.toMutableList()
    val blocks = linkedMapOf<String, List<TimeSpan>>()
    val issues = linkedMapOf<String, Issue>()
    // A task whose prerequisites cannot ever resolve must not reserve pinned
    // capacity. This topological pass also catches dependents of cycles/missing IDs.
    val unresolved = tasks.toMutableList()
    val resolvedIds = mutableSetOf<String>()
    while (true) {
        val resolvable = unresolved.filter { task -> task.dependencies.all { it in resolvedIds } }
        if (resolvable.isEmpty()) break
        resolvedIds.addAll(resolvable.map { it.id })
        unresolved.removeAll(resolvable.toSet())
    }
    unresolved.forEach { issues[it.id] = Issue.DEPENDENCY }
    val pins = tasks.filter { it.pinned.isNotEmpty() && it.id !in issues }.sortedBy { it.id }
    // Conflicting pins are both invalid; task ID must never decide which user's pin wins.
    for (task in pins) {
        val otherPins = pins.filter { it.id != task.id }.flatMap { it.pinned }
        if (!validPlacement(task, task.pinned, windows, busy + otherPins, task.earliest)) {
            issues[task.id] = Issue.INVALID_PIN
        } else occupied.addAll(task.pinned)
    }
    val pending = tasks.filter { it.id !in issues }.toMutableList()
    val order = compareByDescending<PlanningTask> { it.priority }
        .thenByDescending { adjustments[it.id] ?: 0 }
        .thenBy { it.deadline ?: Instant.MAX }.thenBy { it.id }
    while (pending.isNotEmpty()) {
        // A failed prerequisite invalidates every downstream task. Release their
        // pins before considering independent work, rather than stranding slots.
        while (true) {
            val failedDependents = pending.filter { task -> task.dependencies.any { it in issues } }
            if (failedDependents.isEmpty()) break
            for (task in failedDependents) {
                issues[task.id] = Issue.DEPENDENCY
                occupied.removeAll(task.pinned.toSet())
            }
            pending.removeAll(failedDependents.toSet())
        }
        if (pending.isEmpty()) break
        val ready = pending.filter { t -> t.dependencies.all { it in blocks } }.sortedWith(order)
        if (ready.isEmpty()) {
            pending.sortedBy { it.id }.forEach { issues[it.id] = Issue.DEPENDENCY }
            break
        }
        val task = ready.first()
        pending.remove(task)
        val start = maxOf(task.earliest, task.dependencies.flatMap { blocks.getValue(it) }
            .maxOfOrNull { it.end } ?: task.earliest)
        if (task.pinned.isNotEmpty()) {
            if (task.pinned.any { it.start < start }) {
                issues[task.id] = Issue.INVALID_PIN
                occupied.removeAll(task.pinned.toSet())
            } else blocks[task.id] = task.pinned.sortedBy { it.start }
            continue
        }
        val old = previous[task.id]
        val allocation = if (old != null && validPlacement(task, old, windows, occupied, start)) {
            old.sortedBy { it.start }
        } else allocate(task, windows, occupied, start)
        if (allocation == null) issues[task.id] = Issue.NO_CAPACITY
        else { blocks[task.id] = allocation; occupied.addAll(allocation) }
    }
    return ScheduleResult(blocks.toSortedMap(), issues.toSortedMap(), accepted)
}

private fun merge(intervals: List<TimeSpan>): List<TimeSpan> {
    val result = mutableListOf<TimeSpan>()
    for (span in intervals.sortedBy { it.start }) {
        val last = result.lastOrNull()
        if (last != null && span.start <= last.end) result[result.lastIndex] = TimeSpan(last.start, maxOf(last.end, span.end))
        else result.add(span)
    }
    return result
}

private fun validPlacement(task: PlanningTask, spans: List<TimeSpan>, windows: List<TimeSpan>,
                           occupied: List<TimeSpan>, start: Instant): Boolean {
    if (spans.isEmpty() || (!task.splittable && spans.size != 1)) return false
    if (spans.fold(Duration.ZERO) { sum, s -> sum.plus(s.duration) } != task.remaining) return false
    val sorted = spans.sortedBy { it.start }
    return sorted.zipWithNext().none { (a, b) -> a.overlaps(b) } && sorted.all { s ->
        s.start >= start && (task.deadline == null || s.end <= task.deadline) &&
            windows.any { it.start <= s.start && it.end >= s.end } && occupied.none { it.overlaps(s) } &&
            (spans.size == 1 || s.duration >= task.minimumChunk)
    }
}

private fun allocate(task: PlanningTask, windows: List<TimeSpan>, occupied: List<TimeSpan>,
                     start: Instant): List<TimeSpan>? {
    val free = mutableListOf<TimeSpan>()
    val busy = merge(occupied)
    for (window in windows) {
        var cursor = maxOf(window.start, start)
        val end = minOf(window.end, task.deadline ?: window.end)
        if (cursor >= end) continue
        for (block in busy) {
            if (block.end <= cursor || block.start >= end) continue
            if (block.start > cursor) free.add(TimeSpan(cursor, block.start))
            cursor = maxOf(cursor, block.end)
            if (cursor >= end) break
        }
        if (cursor < end) free.add(TimeSpan(cursor, end))
    }
    if (!task.splittable) return free.firstOrNull { it.duration >= task.remaining }
        ?.let { listOf(TimeSpan(it.start, it.start.plus(task.remaining))) }
    var remaining = task.remaining
    val result = mutableListOf<TimeSpan>()
    for (slot in free) {
        if (slot.duration < task.minimumChunk && slot.duration < remaining) continue
        var length = minOf(slot.duration, remaining)
        val tail = remaining.minus(length)
        // Avoid leaving a final fragment smaller than the configured minimum.
        if (!tail.isZero && tail < task.minimumChunk) length = remaining.minus(task.minimumChunk)
        if (length < task.minimumChunk && length != task.remaining) continue
        result.add(TimeSpan(slot.start, slot.start.plus(length)))
        remaining = remaining.minus(length)
        if (remaining.isZero) return result
    }
    return null
}
