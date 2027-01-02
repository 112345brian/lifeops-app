package com.lifeops.briefing.ai

import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.handOrder
import com.lifeops.briefing.scheduling.pressure
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val MAX_TASKS = 40
private const val MAX_EVENTS = 30
private const val MAX_TITLE = 120

/** What the model is told: the open tasks and the coming week's calendar. */
fun judgePrompt(
    tasks: List<SyncTask>, events: List<CalendarEvent>, now: Instant, zone: ZoneId, fits: Map<String, Fit> = emptyMap(),
    hours: WorkHours? = null,
    person: Person = Person(),
): String {
    val date = DateTimeFormatter.ofPattern("EEE yyyy-MM-dd HH:mm", Locale.US).withZone(zone)
    fun title(text: String) = text.replace(Regex("\\s+"), " ").trim().take(MAX_TITLE)
    val open = tasks.filterNot { it.completed }
        .sortedWith(compareBy<SyncTask> { it.deadlineEpochMillis ?: Long.MAX_VALUE }.thenByDescending { it.priority })
    val week = now.plus(Duration.ofDays(7))
    val coming = events.filter { it.span.end > now && it.span.start < week }.sortedBy { it.span.start }
    return buildString {
        appendLine(summaryRules("A task marked SHORT will miss its deadline, one marked TIGHT barely makes it"))
        appendLine("Now: ${date.format(now)}")
        hours?.let { appendLine(hoursLine(it, now, zone)) }
        appendLine()
        appendLine("Open tasks:")
        if (open.isEmpty()) appendLine("none")
        open.take(MAX_TASKS).forEach { task ->
            val left = (task.estimatedDurationMillis - task.completedDurationMillis).coerceAtLeast(0) / 60_000
            val due = task.deadlineEpochMillis?.let { date.format(Instant.ofEpochMilli(it)) } ?: "no date"
            appendLine("- ${title(task.title)} | due $due | $left min left | priority ${task.priority}" +
                fits[task.id]?.pressure()?.let { " | $it" }.orEmpty())
        }
        if (open.size > MAX_TASKS) appendLine("(${open.size - MAX_TASKS} more)")
        val byHand = handOrder(tasks, hours?.sets?.prefer ?: Prefer.PRIORITY)
        if (byHand.isNotEmpty()) {
            appendLine("The order they set by hand, first first; it beats your judgment: " +
                byHand.joinToString("; ") { title(it.title) })
        }
        appendLine()
        appendLine("Calendar, next 7 days:")
        if (coming.isEmpty()) appendLine("nothing known")
        coming.take(MAX_EVENTS).forEach {
            val time = if (it.allDay) "all day" else "${Duration.between(it.span.start, it.span.end).toMinutes()} min"
            appendLine("- ${date.format(it.span.start)} | $time | ${title(it.title)}")
        }
        appendLine()
        append(planningContext(person, tasks, emptyList(), hours, now, zone))
    }
}
