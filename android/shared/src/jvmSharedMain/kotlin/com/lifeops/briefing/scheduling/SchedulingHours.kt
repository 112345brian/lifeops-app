package com.lifeops.briefing.scheduling

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Explicit local-time rules. Overnight hours belong to the day on which they start. */
data class DailyHours(val start: LocalTime, val end: LocalTime) {
    init { require(start != end) { "Use explicit day boundaries rather than an ambiguous full-day rule" } }
}

data class SchedulingHours(
    val zone: ZoneId,
    val weekly: Map<DayOfWeek, List<DailyHours>>,
    /** An empty override blocks the date; an absent override uses the weekly rule. */
    val overrides: Map<LocalDate, List<DailyHours>> = emptyMap(),
    /** Ranges for a date with no override; null, or a null answer, uses the weekly rule. */
    val rule: ((LocalDate) -> List<DailyHours>?)? = null,
)

/** Resolve wall-clock hours once, clipping to the planning horizon and merging overlaps.
 * DST gaps shift to the next valid local time; overlaps use the earlier offset,
 * following java.time's documented atZone policy. Non-positive resolved intervals
 * (for example a window wholly collapsed by a DST gap) are omitted.
 */
fun schedulingWindows(hours: SchedulingHours, start: Instant, end: Instant): List<TimeSpan> {
    require(start < end)
    var date = start.atZone(hours.zone).toLocalDate().minusDays(1)
    val last = end.atZone(hours.zone).toLocalDate()
    val spans = mutableListOf<TimeSpan>()
    while (!date.isAfter(last)) {
        val rules = hours.overrides[date] ?: hours.rule?.invoke(date) ?: hours.weekly[date.dayOfWeek].orEmpty()
        for (rule in rules) {
            val endDate = if (rule.end < rule.start) date.plusDays(1) else date
            val from = maxOf(start, date.atTime(rule.start).atZone(hours.zone).toInstant())
            val to = minOf(end, endDate.atTime(rule.end).atZone(hours.zone).toInstant())
            // A blocked date also excludes a previous day's overnight carry-over.
            if (from < to) {
                var cursor = from
                while (cursor < to) {
                    val localDate = cursor.atZone(hours.zone).toLocalDate()
                    val midnight = localDate.plusDays(1).atStartOfDay(hours.zone).toInstant()
                    val pieceEnd = minOf(to, midnight)
                    if (hours.overrides[localDate]?.isEmpty() != true) spans.add(TimeSpan(cursor, pieceEnd))
                    cursor = pieceEnd
                }
            }
        }
        date = date.plusDays(1)
    }
    val merged = mutableListOf<TimeSpan>()
    for (span in spans.sortedBy { it.start }) {
        val previous = merged.lastOrNull()
        if (previous != null && span.start <= previous.end) {
            merged[merged.lastIndex] = TimeSpan(previous.start, maxOf(previous.end, span.end))
        } else merged.add(span)
    }
    return merged
}
