package com.lifeops.briefing

import com.lifeops.briefing.calendar.pinned
import com.lifeops.briefing.sync.SyncTask
import java.time.LocalDateTime
import java.time.ZoneId

/*
 * What was budgeted for the events going on now or about to: from two hours
 * before one starts until two hours after it ends, and for an evening one until
 * midnight at least.
 */

private const val PADDING_MINUTES = 120L
private const val EVENING_MINUTE = 17 * 60
/** For costs recorded before ends were kept. */
private const val USUAL_MINUTES = 120

data class Tonight(val events: List<PlannedCost>) {
    val dollars: Int get() = events.sumOf { it.dollars }
    private val evening: Boolean get() = events.any { (it.minute ?: 0) >= EVENING_MINUTE }
    val title: String get() = if (evening) "Budget for tonight" else "Budget for today"
}

/** From when until when [cost] is shown; an all-day one has its whole day. */
fun budgetWindow(cost: PlannedCost): Pair<LocalDateTime, LocalDateTime> {
    val midnight = cost.day.atStartOfDay()
    val start = cost.minute ?: return midnight to midnight.plusDays(1)
    val end = midnight.plusMinutes((cost.endMinute ?: (start + USUAL_MINUTES)) + PADDING_MINUTES)
    val from = midnight.plusMinutes(start - PADDING_MINUTES)
    return from to if (start >= EVENING_MINUTE) maxOf(end, midnight.plusDays(1)) else end
}

/** Costs that happen at a time or on a date: a task with neither is not tonight's. */
fun datedCosts(
    values: Map<String, String>, tasks: List<SyncTask>, now: LocalDateTime, zone: ZoneId = ZoneId.systemDefault(),
): List<PlannedCost> {
    val dated = tasks.filter { it.deadlineEpochMillis != null || it.pinned.isNotEmpty() }.map { taskCostItem(it.id) }.toSet()
    return plannedCosts(values, tasks, now.toLocalDate(), zone).filter { !it.item.startsWith("t:") || it.item in dated }
}

/** Null when nothing with an amount is on or near. */
fun tonight(costs: List<PlannedCost>, now: LocalDateTime): Tonight? {
    val on = costs.filter { cost ->
        val (from, until) = budgetWindow(cost)
        cost.dollars > 0 && now >= from && now < until
    }
    return if (on.isEmpty()) null else Tonight(on)
}

/** Today's budgeted events that [tonight] does not show yet, for a screen to mention quietly. */
fun laterToday(costs: List<PlannedCost>, now: LocalDateTime): Tonight? {
    val ahead = costs.filter { it.dollars > 0 && it.day == now.toLocalDate() && now < budgetWindow(it).first }
    return if (ahead.isEmpty()) null else Tonight(ahead)
}

/** The next moment what [tonight] says changes; null when nothing is ahead. */
fun nextTonightChange(costs: List<PlannedCost>, now: LocalDateTime): LocalDateTime? = costs
    .filter { it.dollars > 0 }
    .flatMap { budgetWindow(it).toList() }
    .filter { it > now }
    .minOrNull()
