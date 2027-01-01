package com.lifeops.briefing.scheduling

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** What keeps a short task from fitting; each names a setting that can be opened. */
sealed interface Limit {
    /** The scheduling hours the task keeps to; [ids] are empty for its own typed hours. */
    data class Hours(val ids: List<String>, val names: String) : Limit
    data object DailyMax : Limit
    data object DayOff : Limit
    data object Events : Limit
}

val Limit.words: String
    get() = "Limit: " + when (this) {
        is Limit.Hours -> names
        Limit.DailyMax -> "daily max"
        Limit.DayOff -> "days off"
        Limit.Events -> "events"
    }

/**
 * For each task [verdicts] calls short (not overdue), the limit whose removal
 * would give it the most time back. A task no single removal helps has none.
 */
fun shortLimits(
    tasks: List<Due>, now: Instant, hours: WorkHours, zone: ZoneId, busy: List<TimeSpan>, verdicts: Map<String, Fit>,
): Map<String, Limit> {
    val short = verdicts.filterValues { it.short && !it.overdue }
    if (short.isEmpty()) return emptyMap()
    val byId = tasks.associateBy { it.id }
    val gains = mutableMapOf<String, Pair<Duration, Limit>>()
    // In this order: an equal gain goes to the earlier one.
    fun without(limit: (Due) -> Limit?, run: () -> Map<String, Fit>) {
        val relaxed = run()
        for ((id, fit) in short) {
            val gain = (relaxed[id]?.spare ?: continue) - fit.spare
            if (gain <= (gains[id]?.first ?: Duration.ZERO)) continue
            gains[id] = gain to (byId[id]?.let(limit) ?: continue)
        }
    }
    fun lifted(limit: Limit) = fitsWithout(limit, tasks, now, hours, zone, busy)
    if (hours.daysOff.isNotEmpty()) without({ Limit.DayOff }) { lifted(Limit.DayOff) }
    if (busy.isNotEmpty()) without({ Limit.Events }) { lifted(Limit.Events) }
    without({ task ->
        hours.sets.windowsFor(task.hours, task.tags)?.let { windows ->
            val sets = windows.pools.mapNotNull { hours.sets.byId(it.key.removePrefix("@")) }
            Limit.Hours(sets.map { it.id }, sets.joinToString(", ") { it.name }.ifEmpty { "its hours" })
        }
    }) { lifted(Limit.Hours(emptyList(), "")) }
    without({ Limit.DailyMax }) { lifted(Limit.DailyMax) }
    return gains.mapValues { it.value.second }
}

/** The verdicts with [limit] taken away altogether. */
fun fitsWithout(
    limit: Limit, tasks: List<Due>, now: Instant, hours: WorkHours, zone: ZoneId, busy: List<TimeSpan>,
): Map<String, Fit> = when (limit) {
    Limit.DayOff -> fits(tasks, now, hours.copy(daysOff = emptySet(), sets = hours.sets.copy(daysOff = emptySet())), zone, busy)
    Limit.Events -> fits(tasks, now, hours, zone)
    is Limit.Hours -> fits(tasks.map { it.copy(hours = ANY_TIME) }, now, hours, zone, busy)
    Limit.DailyMax -> fits(tasks, now, hours.copy(perDay = Duration.ofDays(1), weekly = emptyMap()), zone, busy)
}
