package com.lifeops.briefing.scheduling

import com.lifeops.briefing.data.NotableEvent
import com.lifeops.briefing.data.TodayEvent
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** One occurrence from the phone's calendar. [busy] is false for events marked free. */
data class CalendarEvent(
    val title: String,
    val span: TimeSpan,
    val allDay: Boolean,
    val busy: Boolean,
    /** Minutes of travel kept beside the event, not part of it. */
    val travelBefore: Int = 0,
    val travelAfter: Int = 0,
    val location: String? = null,
    val tags: List<String> = emptyList(),
) {
    /** The time it takes up: the event and the travel to and from it. */
    val taken: TimeSpan
        get() = if (allDay || travelBefore <= 0 && travelAfter <= 0) span else TimeSpan(
            span.start.minusSeconds(travelBefore.coerceAtLeast(0) * 60L),
            span.end.plusSeconds(travelAfter.coerceAtLeast(0) * 60L),
        )
}

/**
 * One row of Android's `Instances` table; null when it was declined or
 * cancelled. All-day rows are stored as UTC midnights, so they are moved to
 * local midnights of the same dates. The numbers are `CalendarContract`'s:
 * availability 1 is free, self attendee status 2 is declined, status 2 is
 * cancelled.
 */
fun calendarEvent(
    title: String, beginMillis: Long, endMillis: Long, allDay: Boolean,
    availability: Int, selfStatus: Int, status: Int, zone: ZoneId,
): CalendarEvent? {
    if (selfStatus == 2 || status == 2) return null
    val span = if (allDay) {
        fun date(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
        val first = date(beginMillis)
        val after = maxOf(date(endMillis), first.plusDays(1))
        TimeSpan(first.atStartOfDay(zone).toInstant(), after.atStartOfDay(zone).toInstant())
    } else {
        // A zero-length entry is still something to show; a minute keeps it a valid interval.
        val begin = Instant.ofEpochMilli(beginMillis)
        val end = Instant.ofEpochMilli(endMillis)
        TimeSpan(begin, if (end > begin) end else begin.plusSeconds(60))
    }
    return CalendarEvent(title, span, allDay, availability != 1)
}

/** The merged, sorted time the busy events take, travel included. */
fun busySpans(events: List<CalendarEvent>): List<TimeSpan> = mergedSpans(events.filter { it.busy }.map { it.taken })

/** [spans] sorted, none overlapping or touching. */
fun mergedSpans(spans: List<TimeSpan>): List<TimeSpan> {
    val merged = mutableListOf<TimeSpan>()
    for (span in spans.sortedBy { it.start }) {
        val last = merged.lastOrNull()
        if (last != null && span.start <= last.end) {
            merged[merged.lastIndex] = TimeSpan(last.start, maxOf(last.end, span.end))
        } else merged.add(span)
    }
    return merged
}

private val LOCAL_SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

private fun CalendarEvent.localStart(zone: ZoneId): String = LOCAL_SECONDS.format(span.start.atZone(zone))

private fun CalendarEvent.dates(zone: ZoneId): Sequence<LocalDate> {
    val last = span.end.minusMillis(1).atZone(zone).toLocalDate()
    return generateSequence(span.start.atZone(zone).toLocalDate()) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }
}

/** Today's events that have not ended. An all-day event has no start time. */
fun todayEvents(
    events: List<CalendarEvent>, now: Instant, zone: ZoneId, priorityOf: (CalendarEvent) -> Int = { 0 },
): List<TodayEvent> {
    val today = now.atZone(zone).toLocalDate()
    val tomorrow = today.plusDays(1).atStartOfDay(zone).toInstant()
    val todayStart = today.atStartOfDay(zone).toInstant()
    return events.filter { it.span.start < tomorrow && it.span.end > now && it.span.end > todayStart }
        .map { TodayEvent(it.title, if (it.allDay) null else it.localStart(zone), priorityOf(it)) }
}

/**
 * [shown] (FlowSavvy's) plus the phone's, without repeating an event both
 * have: same title and start to the minute. With nothing from the phone,
 * [shown] is returned unchanged.
 */
fun mergeTodayEvents(shown: List<TodayEvent>, phone: List<TodayEvent>, limit: Int = 5): List<TodayEvent> {
    fun key(event: TodayEvent) = event.title.trim().lowercase() to event.start?.take(16)
    // A tag on the phone's copy still marks an event both have.
    val marked = phone.filter { it.priority != 0 }.associate { key(it) to it.priority }
    val kept = if (marked.isEmpty()) shown else shown.map { event ->
        marked[key(event)]?.let { event.copy(priority = it) } ?: event
    }
    val seen = shown.map(::key).toMutableSet()
    val extra = phone.filter { seen.add(key(it)) }
    if (extra.isEmpty()) return kept
    val all = (kept + extra).sortedWith(compareBy(nullsLast()) { it.start })
    return topKeepingOrder(all, limit) { eventRank(it.priority) }
}

/** [events] plus those of [more] that are not already there, by title and start. */
fun mergeCalendar(events: List<CalendarEvent>, more: List<CalendarEvent>): List<CalendarEvent> =
    (events + more).distinctBy { it.title.trim().lowercase() to it.span.start }

/** How many days after today "Coming up" covers, and what can be picked instead. */
const val COMING_UP_DAYS = 7
val COMING_UP_CHOICES = listOf(1, 3, COMING_UP_DAYS, 14)

/**
 * What is coming after today, soonest first, for the next [days] days. A
 * repeating event is named once, at its next time. Past [limit], an important one still
 * takes the place of a later, lesser one.
 */
fun comingUp(
    events: List<CalendarEvent>, now: Instant, zone: ZoneId, days: Int = COMING_UP_DAYS, limit: Int = 8,
    priorityOf: (CalendarEvent) -> Int = { 0 },
): List<NotableEvent> {
    val tomorrow = now.atZone(zone).toLocalDate().plusDays(1)
    val from = tomorrow.atStartOfDay(zone).toInstant()
    val until = tomorrow.plusDays(days.toLong()).atStartOfDay(zone).toInstant()
    val coming = events.filter { it.span.start >= from && it.span.start < until }
        .sortedBy { it.span.start }
        .distinctBy { it.title.trim().lowercase() to it.span.start.atZone(zone).toLocalTime() }
    return topKeepingOrder(coming, limit) { eventRank(priorityOf(it)) }
        .map {
            val day = it.span.start.atZone(zone).toLocalDate()
            NotableEvent(
                it.title, day.toString(), day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.US),
                if (it.allDay) null else it.localStart(zone), priorityOf(it),
            )
        }
}

/** An event as rule scripts see it: one entry for each date it covers. */
data class RuleCalendarEvent(val date: String, val start: String, val title: String, val allDay: Boolean, val busy: Boolean)

fun ruleCalendarEvents(events: List<CalendarEvent>, from: LocalDate, days: Int, zone: ZoneId): List<RuleCalendarEvent> {
    val until = from.plusDays(days.toLong())
    return events.sortedBy { it.span.start }.flatMap { event ->
        event.dates(zone).filter { !it.isBefore(from) && it.isBefore(until) }.map {
            RuleCalendarEvent(it.toString(), event.localStart(zone), event.title, event.allDay, event.busy)
        }.toList()
    }
}

/** Dates with something busy between 18:00 and 21:00, the gym planner's evening. */
fun busyEvenings(events: List<CalendarEvent>, zone: ZoneId): Set<LocalDate> =
    events.filter { it.busy }.flatMap { event ->
        event.dates(zone).filter { date ->
            event.taken.overlaps(
                TimeSpan(
                    date.atTime(LocalTime.of(18, 0)).atZone(zone).toInstant(),
                    date.atTime(LocalTime.of(21, 0)).atZone(zone).toInstant(),
                ),
            )
        }.toList()
    }.toSet()
