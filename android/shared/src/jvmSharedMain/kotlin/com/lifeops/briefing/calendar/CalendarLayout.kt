package com.lifeops.briefing.calendar

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

const val DAY_MINUTES = 24 * 60

/** The shortest a block is drawn and laid out as. */
const val MIN_DRAWN_MINUTES = 15

/**
 * One item's piece on one day: minutes from midnight, and its place among what
 * it overlaps. It takes [span] of the [columns] columns, from [column].
 */
data class Placed(
    val item: CalItem,
    val start: Int,
    val end: Int,
    val column: Int = 0,
    val columns: Int = 1,
    val span: Int = 1,
    /** The item runs on from the day before, or into the next. */
    val fromBefore: Boolean = false,
    val after: Boolean = false,
)

/** Items with a time of day shorter than a day, on [date], laid out side by side where they overlap. */
fun dayLayout(items: List<CalItem>, date: LocalDate, zone: ZoneId): List<Placed> {
    val from = date.atStartOfDay(zone).toInstant()
    val to = date.plusDays(1).atStartOfDay(zone).toInstant()
    // Wall clock, so a block lines up with its hour on a day the clocks change.
    fun minute(at: Instant): Int = at.atZone(zone).toLocalTime().toSecondOfDay() / 60
    val pieces = items.filter { !it.allDay && it.span.start < to && it.span.end > from }.map {
        val before = it.span.start < from
        val after = it.span.end > to
        val start = if (before) 0 else minute(it.span.start)
        var end = if (it.span.end >= to) DAY_MINUTES else minute(it.span.end)
        // The hour that repeats when the clocks go back can end "before" it starts.
        end = maxOf(end, start + MIN_DRAWN_MINUTES).coerceAtMost(DAY_MINUTES)
        Placed(it, minOf(start, end - MIN_DRAWN_MINUTES), end, fromBefore = before, after = after)
    }.sortedWith(compareBy<Placed> { it.start }.thenByDescending { it.end }.thenBy { it.item.key })

    val result = mutableListOf<Placed>()
    var cluster = mutableListOf<Placed>()
    var clusterEnd = 0
    fun flush() {
        if (cluster.isEmpty()) return
        val ends = mutableListOf<Int>()
        val inColumns = cluster.map { piece ->
            val free = ends.indexOfFirst { it <= piece.start }
            val column = if (free < 0) ends.size.also { ends += piece.end } else free.also { ends[it] = piece.end }
            piece.copy(column = column)
        }
        inColumns.forEach { piece ->
            // Widen into the columns to the right that stay empty beside it.
            var span = 1
            while (piece.column + span < ends.size && inColumns.none {
                    it.column == piece.column + span && it.start < piece.end && piece.start < it.end
                }
            ) span++
            result += piece.copy(columns = ends.size, span = span)
        }
        cluster = mutableListOf()
    }
    for (piece in pieces) {
        if (piece.start >= clusterEnd) flush()
        cluster += piece
        clusterEnd = if (cluster.size == 1) piece.end else maxOf(clusterEnd, piece.end)
    }
    flush()
    return result
}

/** A bar in the all-day row over [first]..[last] (indexes into the shown days), on its [row]. */
data class Bar(val item: CalItem, val first: Int, val last: Int, val row: Int)

/** All-day items, and ones a day or more long, as bars across the days shown. */
fun allDayBars(items: List<CalItem>, days: List<LocalDate>, zone: ZoneId): List<Bar> {
    val rows = mutableListOf<Int>()
    return items.filter { isAllDayRow(it) }.mapNotNull { item ->
        val first = item.span.start.atZone(zone).toLocalDate()
        val last = item.span.end.minusMillis(1).atZone(zone).toLocalDate()
        val shown = days.indices.filter { days[it] in first..last }
        if (shown.isEmpty()) null else item to (shown.first() to shown.last())
    }.sortedWith(compareBy({ it.second.first }, { -it.second.second }, { it.first.key })).map { (item, range) ->
        val free = rows.indexOfFirst { it < range.first }
        val row = if (free < 0) rows.size.also { rows += range.second } else free.also { rows[it] = range.second }
        Bar(item, range.first, range.second, row)
    }
}

/** Whether an item is drawn in the all-day row and not in the hour grid. */
fun isAllDayRow(item: CalItem): Boolean = item.allDay || item.span.duration.toHours() >= 24

/** Items as [dayLayout] wants them: those not in the all-day row. */
fun timed(items: List<CalItem>): List<CalItem> = items.filterNot(::isAllDayRow)
