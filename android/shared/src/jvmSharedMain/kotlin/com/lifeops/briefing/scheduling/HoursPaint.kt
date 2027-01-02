package com.lifeops.briefing.scheduling

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Hours painted by dragging along a day, and the changes a set's page holds until
 * Save. Times are minutes from the day's midnight; an overnight range ends past
 * [DAY_MINUTES].
 */

const val DAY_MINUTES = 1440

/** A drag lands on a quarter hour. */
const val PAINT_STEP = 15

private fun minutes(time: LocalTime) = time.hour * 60 + time.minute

private fun timeAt(minute: Int) = LocalTime.ofSecondOfDay(minute % DAY_MINUTES * 60L)

val DailyHours.fromMinute: Int get() = minutes(start)
val DailyHours.untilMinute: Int get() = minutes(end) + if (end < start) DAY_MINUTES else 0

private fun rangeOf(from: Int, until: Int) = dailyHours(timeAt(from), timeAt(until))

/** The quarter hour nearest [minute], within the day. */
fun snapMinute(minute: Float): Int = ((minute / PAINT_STEP).roundToInt() * PAINT_STEP).coerceIn(0, DAY_MINUTES)

/** What a drag took hold of. */
sealed interface Grab {
    /** A new stretch from [anchor]. */
    data class Paint(val anchor: Int) : Grab

    data class Start(val range: DailyHours) : Grab

    data class End(val range: DailyHours) : Grab
}

/** The edge within [reach] minutes of [minute], the nearest one, or a new stretch. */
fun grabAt(ranges: List<DailyHours>, minute: Float, reach: Float): Grab {
    val edges = ranges.flatMap { range ->
        listOfNotNull(
            abs(minute - range.fromMinute) to Grab.Start(range),
            // An overnight range's end is on the next day's strip.
            if (range.untilMinute <= DAY_MINUTES) abs(minute - range.untilMinute) to Grab.End(range) else null,
        )
    }
    return edges.filter { it.first <= reach }.minByOrNull { it.first }?.second ?: Grab.Paint(snapMinute(minute))
}

/**
 * [ranges] as they were when the drag began, with it carried to [minute]. Ranges
 * that come to overlap or touch are one. A resized range keeps a quarter hour.
 */
fun dragged(ranges: List<DailyHours>, grab: Grab, minute: Float): List<DailyHours> {
    val to = snapMinute(minute)
    val next = when (grab) {
        is Grab.Paint ->
            if (to == grab.anchor) ranges else ranges + rangeOf(minOf(to, grab.anchor), maxOf(to, grab.anchor))
        is Grab.Start -> {
            val until = grab.range.untilMinute
            // An overnight range stays one: its start stays after its end's clock time.
            val least = if (until > DAY_MINUTES) until - DAY_MINUTES + PAINT_STEP else 0
            val most = maxOf(least, minOf(until, DAY_MINUTES) - PAINT_STEP)
            ranges - grab.range + rangeOf(to.coerceIn(least, most), until)
        }
        is Grab.End -> {
            val from = grab.range.fromMinute
            ranges - grab.range + rangeOf(from, maxOf(to, minOf(from + PAINT_STEP, DAY_MINUTES)))
        }
    }
    return mergedRanges(next)
}

/** The range of [result] that the drag is making, to say its times. */
fun touched(result: List<DailyHours>, grab: Grab): DailyHours? {
    val at = when (grab) {
        is Grab.Paint -> grab.anchor
        is Grab.Start -> grab.range.untilMinute - 1
        is Grab.End -> grab.range.fromMinute
    }
    return result.firstOrNull { at >= it.fromMinute && at <= it.untilMinute }
}

private fun prefix(id: String) = "set:$id:"

private fun List<DailyHours>?.inOrder() = orEmpty().sortedBy { it.start }

/** The set as its page shows it, with [draft]'s keys laid over what is stored. */
fun HourSet.withDraft(draft: Map<String, String>): HourSet {
    val days = week.toMutableMap()
    DayOfWeek.entries.forEach { day -> draft["${prefix(id)}day:${day.value}"]?.let { days[day] = parseRanges(it) } }
    val on = dates.toMutableMap()
    val dated = "${prefix(id)}date:"
    draft.filterKeys { it.startsWith(dated) }.forEach { (key, value) ->
        val date = LocalDate.parse(key.removePrefix(dated))
        when (value) {
            "" -> on.remove(date)
            "off" -> on[date] = emptyList()
            else -> on[date] = parseRanges(value)
        }
    }
    return copy(name = draft["${prefix(id)}name"] ?: name, week = days, dates = on)
}

/**
 * What Save writes: the keys of [draft] for this set that differ from what is
 * stored. A blank name is never one, since a blank name deletes the set.
 */
fun HourSet.unsaved(draft: Map<String, String>): Map<String, String> {
    val changes = mutableMapOf<String, String>()
    for ((key, value) in draft) {
        if (!key.startsWith(prefix(id))) continue
        val part = key.removePrefix(prefix(id))
        when {
            part == "name" -> {
                val typed = nameChange(id, value).values.single()
                if (typed.isNotEmpty() && typed != name) changes[key] = typed
            }
            part.startsWith("day:") -> {
                val day = DayOfWeek.of(part.removePrefix("day:").toInt())
                if (parseRanges(value) != week[day].inOrder()) changes[key] = value
            }
            part.startsWith("date:") -> {
                val date = LocalDate.parse(part.removePrefix("date:"))
                val differs = when (value) {
                    "" -> date in dates
                    "off" -> dates[date] != emptyList<DailyHours>()
                    else -> dates[date] == null || parseRanges(value) != dates[date].inOrder()
                }
                if (differs) changes[key] = value
            }
        }
    }
    return changes
}

/** [draft] without what this set already has stored, so that a later sync shows. */
fun HourSet.pruned(draft: Map<String, String>): Map<String, String> {
    val kept = unsaved(draft).keys
    return draft.filterKeys { !it.startsWith(prefix(id)) || it in kept || it == "${prefix(id)}name" && draft[it].isNullOrBlank() }
}

/** [draft] without anything for the set [id]. */
fun withoutSet(draft: Map<String, String>, id: String): Map<String, String> =
    draft.filterKeys { !it.startsWith(prefix(id)) }
