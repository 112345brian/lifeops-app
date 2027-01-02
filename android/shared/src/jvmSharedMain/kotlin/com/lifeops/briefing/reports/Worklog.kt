package com.lifeops.briefing.reports

import com.lifeops.briefing.MAX_LOG_MILLIS
import com.lifeops.briefing.io.writeCsv
import com.lifeops.briefing.logEntries
import com.lifeops.briefing.logJson
import com.lifeops.briefing.sessionTime
import com.lifeops.briefing.shownMinutes
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One stretch of work. [entry] is null for time recorded before sessions were kept, which
 * cannot be edited; [atEpochMillis] is null where no time was noted. */
data class Session(
    val taskId: String, val title: String, val entry: String?, val atEpochMillis: Long?, val millis: Long,
)

/** Every session of [tasks], newest first, the undated ones last. Their sum is the time spent
 * on the tasks. */
fun worklog(tasks: List<SyncTask>): List<Session> = tasks.distinctBy { it.id }.flatMap { task ->
    val timed = logEntries(task.spentJson).filterValues { it > 0 }.map { (entry, millis) ->
        Session(task.id, task.title, entry, sessionTime(entry).takeIf { it > 0 }, millis)
    }
    val before = task.completedDurationMillis.takeIf { it > 0 }
        ?.let { Session(task.id, task.title, null, null, it) }
    timed + listOfNotNull(before)
}.sortedWith(
    compareByDescending<Session> { it.atEpochMillis ?: Long.MIN_VALUE }.thenBy { it.title }.thenBy { it.entry },
)

/** [this] with the session [entry] lasting [millis]; 0 takes it out of the worklog. An entry
 * that is not there changes nothing. */
fun SyncTask.withSession(entry: String, millis: Long): SyncTask {
    val entries = logEntries(spentJson)
    if (entry !in entries) return this
    return copy(spentJson = logJson(entries + (entry to millis.coerceIn(0, MAX_LOG_MILLIS))))
}

private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** When, as shown and exported. A timer's is when it started, a logged one's when it was logged. */
fun sessionWhen(session: Session, zone: ZoneId): String = session.atEpochMillis
    ?.let { Instant.ofEpochMilli(it).atZone(zone).format(STAMP) } ?: "unknown"

fun sessionKind(session: Session): String = when {
    session.entry == null -> "earlier"
    session.entry.startsWith("timer:") -> "timer"
    session.entry.startsWith("log:") -> "logged"
    else -> "credited"
}

fun worklogCsv(sessions: List<Session>, zone: ZoneId): String = writeCsv(
    listOf(listOf("when", "task", "minutes", "kind", "task id")) + sessions.map {
        listOf(sessionWhen(it, zone), it.title, shownMinutes(it.millis).toString(), sessionKind(it), it.taskId)
    },
)
