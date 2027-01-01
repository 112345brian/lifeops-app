package com.lifeops.briefing.daily

import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.howShort
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val MAX_LINES = 12

/** The user's own part of the briefing, a line per thing; an empty list is left out. */
data class Agenda(
    val today: List<String> = emptyList(),
    val week: List<String> = emptyList(),
    val habits: List<String> = emptyList(),
)

private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private val DAY = DateTimeFormatter.ofPattern("EEE", Locale.US)

private fun List<String>.capped() = if (size <= MAX_LINES) this else take(MAX_LINES - 1) + "${size - MAX_LINES + 1} more"

/** Events, due tasks with their risk, the next six days, and the habits (repeats counted from done) due. */
fun agenda(
    tasks: List<SyncTask>, events: List<CalendarEvent>, hours: WorkHours, busy: List<TimeSpan>, now: Instant, zone: ZoneId,
): Agenda {
    val today = now.atZone(zone).toLocalDate()
    fun start(daysOn: Long) = today.plusDays(daysOn).atStartOfDay(zone).toInstant()
    fun at(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone)

    val open = tasks.filterNot { it.completed }
    val (habits, rest) = open.partition { Recurrence.parse(it.recurrenceJson)?.afterDone == true }
    val due = rest.filter { it.deadlineEpochMillis != null && it.deadlineEpochMillis < start(1).toEpochMilli() }
        .sortedBy { it.deadlineEpochMillis }
    val fits = syncFits(open, hours, now, zone, busy)
    val kept = due.filter { fits[it.id]?.ignored != true }

    fun dueLine(task: SyncTask): String {
        val deadline = task.deadlineEpochMillis!!
        if (deadline <= now.toEpochMilli()) return "Overdue: ${task.title}"
        val fit = fits[task.id]
        val risk = when {
            fit == null -> ""
            fit.short -> " (${fit.howShort()})"
            fit.tight -> " (tight)"
            else -> ""
        }
        return "Due ${TIME.format(at(deadline))}: ${task.title}$risk"
    }

    val sorted = events.distinctBy { it.title.trim().lowercase() to it.span.start }.sortedBy { it.span.start }
    val todays = sorted.filter { it.span.start < start(1) && it.span.end > now }.map {
        if (it.allDay) it.title else "${TIME.format(it.span.start.atZone(zone))} ${it.title}"
    }

    val laterEvents = sorted.filter { it.span.start >= start(1) && it.span.start < start(7) }.map {
        val moment = it.span.start.atZone(zone)
        it.span.start to "${DAY.format(moment)} ${if (it.allDay) "" else TIME.format(moment) + " "}${it.title}"
    }
    val laterDue = open.filter {
        it.deadlineEpochMillis != null && it.deadlineEpochMillis >= start(1).toEpochMilli() &&
            it.deadlineEpochMillis < start(7).toEpochMilli()
    }.map { Instant.ofEpochMilli(it.deadlineEpochMillis!!) to "${DAY.format(at(it.deadlineEpochMillis))} due: ${it.title}" }

    val habitsDue = habits.filter {
        it.earliestStartEpochMillis < start(1).toEpochMilli() &&
            (it.deadlineEpochMillis == null || it.deadlineEpochMillis < start(1).toEpochMilli())
    }.sortedBy { it.deadlineEpochMillis ?: Long.MAX_VALUE }.map {
        val late = it.deadlineEpochMillis != null && it.deadlineEpochMillis <= now.toEpochMilli()
        if (late) "${it.title} (overdue)" else it.title
    }

    return Agenda(
        today = (todays + kept.map(::dueLine)).capped(),
        week = (laterEvents + laterDue).sortedBy { it.first }.map { it.second }.capped(),
        habits = habitsDue.capped(),
    )
}
