package com.lifeops.briefing.scheduling

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** Effort still owed on one task and when it is owed by. */
data class Due(val id: String, val remaining: Duration, val deadline: Instant)

/** Time to spare once this task and everything due before it is done; negative is a shortfall. */
data class Fit(val spare: Duration, val needed: Duration, val overdue: Boolean) {
    val short: Boolean get() = overdue || spare.isNegative
    /** Fits, but with less than a quarter of the work to spare. */
    val tight: Boolean get() = !short && spare < needed.dividedBy(4)
}

/**
 * Answers "is there enough time?" without saying when to do anything. Each day
 * offers [perDay], less whatever part of today has already gone. Work due
 * earlier is counted first, so a deadline fits only if everything due by then
 * does. A day with [busy] time offers no more than is left free of it between
 * 08:00 and 22:00, so a full calendar lowers the day and a short appointment
 * does not. [busy] must not overlap itself (see [busySpans]).
 */
fun fits(
    tasks: List<Due>, now: Instant, perDay: Duration, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): Map<String, Fit> {
    var needed = Duration.ZERO
    return tasks.sortedWith(compareBy<Due> { it.deadline }.thenBy { it.id }).associate { task ->
        needed += task.remaining
        task.id to Fit(capacity(now, task.deadline, perDay, zone, busy) - needed, needed, task.deadline <= now)
    }
}

private val DAY_START = LocalTime.of(8, 0)
private val DAY_END = LocalTime.of(22, 0)

private fun capacity(from: Instant, to: Instant, perDay: Duration, zone: ZoneId, busy: List<TimeSpan>): Duration {
    var total = Duration.ZERO
    var cursor = from
    while (cursor < to) {
        val midnight = cursor.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
        val end = minOf(midnight, to)
        var offered = minOf(perDay, Duration.between(cursor, end))
        val date = cursor.atZone(zone).toLocalDate()
        val open = maxOf(cursor, date.atTime(DAY_START).atZone(zone).toInstant())
        val close = minOf(end, date.atTime(DAY_END).atZone(zone).toInstant())
        if (open < close) {
            val taken = busy.fold(Duration.ZERO) { sum, span ->
                val start = maxOf(span.start, open)
                val stop = minOf(span.end, close)
                if (start < stop) sum + Duration.between(start, stop) else sum
            }
            if (!taken.isZero) offered = minOf(offered, Duration.between(open, close) - taken)
        }
        total += offered
        cursor = midnight
    }
    return total
}

/** The verdict in words, the same on phone and desktop. */
fun Fit.label(): String {
    fun Duration.words(): String {
        val minutes = abs().toMinutes()
        return if (minutes < 60) "$minutes min" else "${minutes / 60} h" + (minutes % 60).let { if (it == 0L) "" else " $it min" }
    }
    return when {
        overdue -> "Overdue"
        short -> "Short by ${spare.words()}"
        tight -> "Tight, ${spare.words()} to spare"
        else -> "Enough time, ${spare.words()} to spare"
    }
}
