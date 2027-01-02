package com.lifeops.briefing.ui

import com.lifeops.briefing.calendar.StandingPlan
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.TodayEvent
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.eventRank
import com.lifeops.briefing.scheduling.rankedTasks
import com.lifeops.briefing.scheduling.taskRank
import com.lifeops.briefing.scheduling.howShort
import com.lifeops.briefing.scheduling.words
import com.lifeops.briefing.scheduling.Pace
import com.lifeops.briefing.scheduling.realisticDay
import com.lifeops.briefing.scheduling.taskPace
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.ZoneId

/**
 * Whether Today may say all is done, its own list being empty: everything was
 * looked at, and nothing else on the screen still asks for something.
 */
fun allCaughtUp(
    loading: Boolean, notice: String?, missing: List<MissingSource>, briefing: BriefingState,
    routines: List<RoutineLane>,
): Boolean = !loading && notice == null && missing.isEmpty() && briefing.reasons.isEmpty() &&
    routines.none { it.due && !it.actions.done }

/**
 * Under a task's title on Today: when it is due and how much is left; [short] is shown
 * red, and [flag] says by how much in a mark that no other row has.
 */
data class TaskNote(val text: String, val short: Boolean, val flag: String? = null)

/**
 * Of [next]'s tasks, by id, those that are not for today: not [planned] into today,
 * not due today or before, and not one FlowSavvy has at a time up to today. The
 * Overview takes its next task from the others first; see [overviewTasks].
 */
fun laterTasks(
    next: NextTasksState, tasks: List<SyncTask>, planned: Set<String>, now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): Set<String> {
    val today = now.atZone(zone).toLocalDate()
    val byId = tasks.associateBy { it.id }
    fun forToday(task: NextTask): Boolean {
        if (task.id in planned) return true
        // A deadline at midnight belongs to the day it ends.
        val due = byId[task.id]?.deadlineEpochMillis?.let { Instant.ofEpochMilli(it - 1).atZone(zone).toLocalDate() }
        if (due != null && due <= today) return true
        val start = task.start?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
        return start != null && start <= today
    }
    return next.tasks.filterNot(::forToday).mapTo(HashSet()) { it.id }
}

/** The tasks the day's schedule has work for, by id; none where the hours cannot be planned. */
fun plannedToday(tasks: List<SyncTask>, busy: List<TimeSpan>, hours: WorkHours, now: Instant, zone: ZoneId): Set<String> =
    runCatching { StandingPlan.shared.today(tasks, busy, hours, now, zone).mapTo(HashSet()) { it.first } }
        .getOrDefault(HashSet())

/**
 * Whether [task] realistically has to be started by now: the days left to its due day
 * are no more than the days its remaining work takes, and one to spare. A day takes
 * [realisticDay] of it.
 */
fun mustStart(task: SyncTask, hours: WorkHours, now: Instant, zone: ZoneId): Boolean {
    val deadline = task.deadlineEpochMillis ?: return false
    if (task.completed || task.noOwnWork || task.remainingDurationMillis <= 0) return false
    val day = realisticDay(hours.perDay)
    val needed = (task.remainingDurationMillis + day.toMillis() - 1) / day.toMillis()
    // A deadline at midnight belongs to the day it ends.
    val due = Instant.ofEpochMilli(deadline - 1).atZone(zone).toLocalDate()
    return ChronoUnit.DAYS.between(now.atZone(zone).toLocalDate(), due) <= needed + 1
}

/**
 * The tasks whose own work or schedule asks for the Overview: short or tight by
 * [verdicts], with a block [planned] today, or that [mustStart].
 */
fun pressingForOverview(
    tasks: List<SyncTask>, verdicts: Map<String, Fit>, planned: Set<String>, hours: WorkHours, now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): Set<String> = planned + tasks.filter { task ->
    val fit = verdicts[task.id]?.takeUnless { it.released }
    !task.completed && (fit?.short == true || fit?.tight == true || mustStart(task, hours, now, zone))
}.map { it.id }

/** From this widget rank up (see [taskRank]) a thing is worth knowing about whenever it is. */
private val WORTH_KNOWING = eventRank(1)

/**
 * The few of [tasks] the Overview shows, in their order; the rest are on the Tasks
 * page. Those [pressing] (see [pressingForOverview]), those the widgets rank as
 * important (overdue, ASAP, due within a day, high priority) and always the next one:
 * the widgets' first pick, from today's before [later] ones.
 */
fun overviewTasks(tasks: List<NextTask>, later: Set<String>, pressing: Set<String>, now: Instant): List<NextTask> {
    val millis = now.toEpochMilli()
    val next = rankedTasks(tasks.sortedBy { it.id in later }, millis).firstOrNull()
    return tasks.filter { it == next || it.id in pressing || taskRank(it, millis) >= WORTH_KNOWING }
}

/** Of today's [events], the important ones and always the next one. */
fun overviewEvents(events: List<TodayEvent>): List<TodayEvent> {
    // One with no time of day is next only when nothing has one.
    val next = events.minByOrNull { it.start ?: "~" }
    return events.filter { it == next || eventRank(it.priority) >= WORTH_KNOWING }
}

private val EVENT_TIME = DateTimeFormatter.ofPattern("H:mm")

/** A note for each of [tasks], by id. [verdicts] are the ones the task list shows.
 * A long task behind its pace under [hours] is flagged, unless it is already short. */
fun taskNotes(
    tasks: List<SyncTask>, verdicts: Map<String, Fit>, today: LocalDate, zone: ZoneId, hours: WorkHours,
): Map<String, TaskNote> {
    val ignored = verdicts.filterValues { it.ignored }.keys
    return tasks.filterNot { it.completed }.mapNotNull { task ->
    val due = task.deadlineEpochMillis?.let {
        // A deadline at midnight belongs to the day it ends.
        val day = whenLabel(Instant.ofEpochMilli(it - 1).atZone(zone).toLocalDate().toString(), today)
        // Said as a due date: under the "Today" heading a bare "Tomorrow" reads as the day to do it.
        "Due " + if (day == "Today" || day == "Tomorrow") day.lowercase() else day
    }
    val left = Duration.ofMillis(task.remainingDurationMillis).takeIf { !task.noOwnWork && it >= Duration.ofMinutes(1) }?.words()
    val text = listOfNotNull(due, left).joinToString(" \u00b7 ")
    val short = verdicts[task.id]?.takeIf { it.short }
    val flag = short?.let { if (it.overdue) "Overdue" else it.howShort() }
        ?: taskPace(task, hours, today, zone, tasks, ignored)?.takeIf { it.behind > Duration.ZERO }?.let { paceWords(it, today) }
    if (text.isEmpty()) null else task.id to TaskNote(text, short != null, flag)
    }.toMap()
}

/** What attention reasons advise; the title already says what is wrong. */
private val ADVICE = setOf("Go next chance", "Do or reschedule", "Start soon", "Pause spending", "Check upcoming costs", "Refresh")

/** The line under a reason's title: a fact such as a time or a shortfall, never advice. */
fun AttentionReason.detail(): String? = recommendedAction?.takeUnless { it in ADVICE }

/** Whether a reason can be ticked off: being behind at the gym is a state, not a task. */
fun AttentionReason.isTask(): Boolean = domain != "gym"

private val DUE_TODAY_COUNT = Regex("""\d+ tasks due today""")

/** What the sign has to say: [items], the one to act on first, and how much was left overdue too long to lead. */
data class SignItems(val items: List<AttentionReason>, val oldOverdue: Int = 0) {
    val count: Int get() = items.size + oldOverdue
}

/** Overdue longer than this is only counted. */
private val OLD_OVERDUE_DAYS = 3L
private val EVENT_LEAD = Duration.ofMinutes(60)

/**
 * The sign's order, by what can still be acted on: tasks short or overdue in the last
 * few days, the most time missing first (an overdue task misses all that is left of it),
 * then an event starting within the hour, tasks that are tight, then what is due
 * today. Money, gym and sync never outrank a task.
 *
 * For tasks kept here the live [verdicts] replace what the [stored] summary said of
 * them. Its task reasons stay only for FlowSavvy's own, when [remote] says there is one.
 */
fun rankSign(
    stored: List<AttentionReason>, tasks: List<SyncTask>, verdicts: Map<String, Fit>, events: List<TodayEvent>,
    remote: Boolean, now: Instant, zone: ZoneId = ZoneId.systemDefault(),
): SignItems {
    val here = now.atZone(zone).toLocalDateTime()
    val old = here.minusDays(OLD_OVERDUE_DAYS)
    fun at(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDateTime()
    val titles = tasks.map { it.id to it.title }
    val others = stored.filter { it.domain != "coursework" }
    val theirs = stored.filter { reason ->
        val title = reason.title.orEmpty()
        reason.domain == "coursework" && remote &&
            (tasks.isEmpty() || (reasonTaskId(title, titles) == null && !DUE_TODAY_COUNT.matches(title)))
    }
    fun overdueSince(reason: AttentionReason) =
        reason.due?.let { runCatching { LocalDateTime.parse(it.take(19)) }.getOrNull() }

    var oldOverdue = 0
    val missing = mutableListOf<Pair<Duration, AttentionReason>>()
    val tight = mutableListOf<AttentionReason>()
    val today = mutableListOf<AttentionReason>()
    val open = tasks.filter { !it.completed && it.remainingDurationMillis > 0 }
        .sortedWith(compareBy<SyncTask> { verdicts[it.id]?.overdue != true }
            .thenBy { it.deadlineEpochMillis ?: Long.MAX_VALUE }.thenByDescending { it.priority }.thenBy { it.id })
    for (task in open) {
        val fit = verdicts[task.id]?.takeIf { !it.released } ?: continue
        fun reason(severity: String, words: String) =
            AttentionReason("coursework", severity, task.title, words, taskId = task.id)
        val due = task.deadlineEpochMillis?.let { at(it - 1).toLocalDate() }
        when {
            fit.overdue && task.deadlineEpochMillis?.let { at(it) < old } == true -> oldOverdue++
            fit.overdue -> missing += Duration.ofMillis(task.remainingDurationMillis) to reason("fucked", "Overdue")
            fit.short -> missing += fit.spare.negated() to reason("risk", fit.howShort())
            fit.tight -> tight += reason("watch", "Tight, ${fit.spare.words()} to spare")
            due == here.toLocalDate() -> today += reason("watch", "Due today")
        }
    }
    // Stable, so equal shortfalls stay overdue first, then by deadline.
    val pressed = missing.sortedByDescending { it.first }.mapTo(mutableListOf()) { it.second }
    for (reason in theirs) {
        val title = reason.title.orEmpty()
        when {
            title.startsWith("Overdue: ") ->
                if (overdueSince(reason)?.let { it < old } == true) oldOverdue++ else pressed += reason
            title.startsWith("Deadline risk: ") -> tight += reason
            else -> today += reason
        }
    }
    val soon = events.mapNotNull { event ->
        val start = event.start?.let { runCatching { LocalDateTime.parse(it.take(19)) }.getOrNull() }
        if (start == null || start <= here || start > here.plus(EVENT_LEAD)) null
        else start to AttentionReason("event", "watch", event.title, start.format(EVENT_TIME))
    }.sortedBy { it.first }.map { it.second }
    return SignItems(pressed + soon + tight + today + others, oldOverdue)
}

/** When an event row's [at], a local date-time or a bare date, begins; null when it is neither. */
fun eventMillis(at: String, zone: ZoneId = ZoneId.systemDefault()): Long? = runCatching {
    val here = if (at.length > 10) LocalDateTime.parse(at.take(19)) else LocalDate.parse(at).atStartOfDay()
    here.atZone(zone).toInstant().toEpochMilli()
}.getOrNull()

/**
 * The id of the task a coursework reason names, or null. A reason is "Overdue:
 * title", "Deadline risk: title ..." or the title alone, so the longest title
 * that ends at a word boundary wins. [tasks] are id to title.
 */
fun reasonTaskId(reason: String, tasks: List<Pair<String, String>>): String? {
    val named = reason.removePrefix("Overdue: ").removePrefix("Deadline risk: ")
    return tasks.filter { (_, title) ->
        title.isNotBlank() && named.startsWith(title) && named.getOrNull(title.length)?.isLetterOrDigit() != true
    }.maxByOrNull { it.second.length }?.first
}

/** "12 h by Fri", and how far behind when it is. */
fun paceWords(pace: Pace, today: LocalDate): String {
    val day = whenLabel(pace.by.toString(), today).let { if (it == "Today" || it == "Tomorrow") it.lowercase() else it }
    val behind = if (pace.behind > Duration.ZERO) " \u00b7 ${pace.behind.words()} behind" else ""
    return "${pace.byWork.words()} by $day$behind"
}
