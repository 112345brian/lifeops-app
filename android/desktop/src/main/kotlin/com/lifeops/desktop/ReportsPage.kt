package com.lifeops.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.reports.IdleState
import com.lifeops.briefing.reports.Session
import com.lifeops.briefing.reports.burnUp
import com.lifeops.briefing.reports.estimateVsSpent
import com.lifeops.briefing.reports.idleStep
import com.lifeops.briefing.reports.leadTimes
import com.lifeops.briefing.reports.listedTasks
import com.lifeops.briefing.reports.medianDays
import com.lifeops.briefing.reports.minutesUntil
import com.lifeops.briefing.reports.ownEstimateMillis
import com.lifeops.briefing.reports.progress
import com.lifeops.briefing.reports.sessionKind
import com.lifeops.briefing.reports.sessionWhen
import com.lifeops.briefing.reports.throughput
import com.lifeops.briefing.reports.totals
import com.lifeops.briefing.reports.withSession
import com.lifeops.briefing.reports.worklog
import com.lifeops.briefing.reports.worklogCsv
import com.lifeops.briefing.shownMinutes
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.writeAtomically
import com.lifeops.briefing.ui.ScreenTitle
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Report(val label: String) {
    PROGRESS("Progress"), BURN_UP("Burn-up"), THROUGHPUT("Throughput"), ESTIMATES("Estimate vs spent"),
    LEAD_TIME("Lead time"), WORKLOG("Worklog"),
}

private val DATE = DateTimeFormatter.ofPattern("d MMM")

/** Reports over every task, and the worklog. [onOpenTask] shows one on the Tasks page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReportsPage(
    tasks: List<SyncTask>, commands: TaskCommands?, now: Instant, onOpenTask: (String) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val today = now.atZone(zone).toLocalDate()
    var report by remember { mutableStateOf(Report.PROGRESS) }
    var editing by remember { mutableStateOf<Session?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val rows = remember(tasks) { progress(tasks) }
    val sessions = remember(tasks) { worklog(tasks) }

    editing?.let { session ->
        SessionEditor(session, onDismiss = { editing = null }) { minutes ->
            editing = null
            val entry = session.entry ?: return@SessionEditor
            commands?.change(session.taskId) { it.withSession(entry, minutes * 60_000) }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Reports")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Report.entries.forEach {
                FilterChip(selected = report == it, onClick = { report = it; message = null }, label = { Text(it.label) })
            }
        }
        if (report == Report.WORKLOG) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = sessions.isNotEmpty(), onClick = {
                    chooseCsv()?.let { file ->
                        val csv = worklogCsv(sessions, zone)
                        scope.launch {
                            message = try {
                                withContext(Dispatchers.IO) { writeAtomically(file.absoluteFile, csv) }
                                "Saved ${sessions.size} sessions to ${file.name}"
                            } catch (e: java.io.IOException) {
                                "Could not save: ${e.message}"
                            }
                        }
                    }
                }) { Text("Export CSV") }
                message?.let { Text(it, Modifier.padding(start = 12.dp)) }
            }
        }
        LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
            when (report) {
                Report.PROGRESS -> {
                    if (rows.isEmpty()) note("No task has parts yet.")
                    else {
                        val all = totals(listedTasks(rows))
                        note("${all.done} of ${all.tasks} tasks done · ${durationWords(all.spentMillis)} spent of " +
                            "${durationWords(all.estimateMillis)} estimated, each task counted once", "progress-total")
                    }
                    items(rows, key = { it.whole.id }) { row ->
                        val work = row.work
                        Column(Modifier.fillMaxWidth().clickable { onOpenTask(row.whole.id) }.padding(16.dp, 8.dp)) {
                            Text(row.whole.title, fontWeight = FontWeight.Bold)
                            LinearProgressIndicator(
                                { row.done.toFloat() / row.parts.size }, Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            )
                            Text("${row.done} of ${row.parts.size} parts · ${durationWords(work.spentMillis)} spent of " +
                                "${durationWords(work.estimateMillis)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Report.BURN_UP -> {
                    val burn = burnUp(tasks, today, zone)
                    if (burn.doneUnknown.isNotEmpty()) {
                        note("${burn.doneUnknown.size} finished on an unknown date, not in the finished line")
                    }
                    if (burn.madeUnknown.isNotEmpty()) {
                        note("${burn.madeUnknown.size} made on an unknown date, counted from the start")
                    }
                    item {
                        val scopeColour = MaterialTheme.colorScheme.outline
                        val doneColour = MaterialTheme.colorScheme.primary
                        Row(Modifier.padding(16.dp, 4.dp).testTag("burn-up-legend"),
                            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Key("Total", scopeColour)
                            Key("Finished", doneColour)
                        }
                        Canvas(Modifier.fillMaxWidth().height(180.dp).padding(16.dp)) {
                            val most = maxOf(1, burn.points.maxOf { it.scope })
                            val step = size.width / maxOf(1, burn.points.size - 1)
                            fun at(i: Int, count: Int) = Offset(i * step, size.height * (1 - count.toFloat() / most))
                            burn.points.zipWithNext().forEachIndexed { i, (a, b) ->
                                drawLine(scopeColour, at(i, a.scope), at(i + 1, b.scope), 3f)
                                drawLine(doneColour, at(i, a.done), at(i + 1, b.done), 3f)
                            }
                        }
                    }
                    items(burn.points) {
                        Line(it.date.format(DATE), "${it.done} finished of ${it.scope}")
                    }
                }
                Report.THROUGHPUT -> {
                    val found = throughput(tasks, today, zone)
                    items(found.weeks) { week ->
                        Line("Week of ${week.start.format(DATE)}", "${week.finished.size} finished")
                    }
                    if (found.earlier.isNotEmpty()) item { Line("Earlier", "${found.earlier.size} finished") }
                    if (found.unknown.isNotEmpty()) item { Line("Unknown date", "${found.unknown.size} finished") }
                }
                Report.ESTIMATES -> {
                    val listed = estimateVsSpent(tasks)
                    val untimed = tasks.count { it.completed && it.spentDurationMillis == 0L }
                    val all = totals(listed)
                    note("${durationWords(all.spentMillis)} spent, ${durationWords(all.estimateMillis)} estimated " +
                        "over ${all.tasks} finished tasks")
                    if (untimed > 0) note("$untimed more have no time recorded")
                    items(listed, key = { it.id }) { task ->
                        Line(task.title, "${durationWords(task.spentDurationMillis)} spent, " +
                            durationWords(task.ownEstimateMillis) +
                            (if (task.estimateGuessed) " guessed" else " estimated")) { onOpenTask(task.id) }
                    }
                }
                Report.LEAD_TIME -> {
                    val times = leadTimes(tasks, zone)
                    val unknown = times.count { it.days == null }
                    note("Median ${medianDays(times)?.let { "$it days" } ?: "unknown"}, made to finished")
                    if (unknown > 0) note("$unknown unknown, left out of the median")
                    items(times, key = { it.task.id }) { time ->
                        Line(time.task.title, time.days?.let { "$it days" } ?: "unknown") { onOpenTask(time.task.id) }
                    }
                }
                Report.WORKLOG -> {
                    if (sessions.isEmpty()) note("No time has been recorded.")
                    else note("${durationWords(sessions.sumOf { it.millis })} over ${sessions.size} sessions")
                    items(sessions, key = { "${it.taskId}/${it.entry}" }) { session ->
                        Row(Modifier.fillMaxWidth().padding(16.dp, 2.dp).testTag("session-${session.entry}"),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(sessionWhen(session, zone), Modifier.width(140.dp))
                            Text(session.title, Modifier.weight(1f).clickable { onOpenTask(session.taskId) })
                            Text(sessionKind(session), Modifier.width(80.dp), style = MaterialTheme.typography.bodySmall)
                            Text(durationWords(session.millis), Modifier.width(100.dp))
                            TextButton(enabled = commands != null && session.entry != null,
                                onClick = { editing = session }) { Text("Edit") }
                        }
                    }
                }
            }
        }
    }
}

/** One line of a chart, named. */
@Composable
private fun Key(name: String, colour: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(16.dp, 3.dp).background(colour))
        Text(name, style = MaterialTheme.typography.bodySmall)
    }
}

private fun LazyListScope.note(text: String, tag: String? = null) = item {
    Text(text, Modifier.padding(16.dp, 4.dp).then(if (tag == null) Modifier else Modifier.testTag(tag)),
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Line(left: String, right: String, onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
        .padding(16.dp, 4.dp)) {
        Text(left, Modifier.weight(1f))
        Text(right)
    }
}

/** Minutes of one session; 0 takes it out. */
@Composable
private fun SessionEditor(session: Session, onDismiss: () -> Unit, onSave: (Long) -> Unit) {
    val was = shownMinutes(session.millis).toString()
    var typed by remember { mutableStateOf(was) }
    val minutes = typed.trim().toLongOrNull()?.takeIf { it in 0..24 * 60L }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(session.title) },
        text = {
            OutlinedTextField(typed, { typed = it }, label = { Text("Minutes") }, singleLine = true,
                isError = minutes == null)
        },
        // Unchanged text is not saved: the shown minutes are rounded.
        confirmButton = {
            TextButton(enabled = minutes != null, onClick = { if (typed == was) onDismiss() else onSave(minutes!!) }) {
                Text("Save")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onSave(0) }) { Text("Delete") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

/** Blocks until the dialog closes; null when it was cancelled. */
private fun chooseCsv(): File? {
    val dialog = FileDialog(null as Frame?, "Export worklog", FileDialog.SAVE)
    dialog.file = "lifeops-worklog.csv"
    dialog.isVisible = true
    return dialog.files.firstOrNull()
}

private const val IDLE_LOOK_MS = 15_000L

/** Since the last key or mouse move anywhere; null where this system cannot say. */
internal fun systemIdleMillis(): Long? = try {
    val info = WinUser.LASTINPUTINFO()
    if (!User32.INSTANCE.GetLastInputInfo(info)) null
    // Both are 32-bit counters that wrap; their difference does not care.
    else (Kernel32.INSTANCE.GetTickCount() - info.dwTime).toLong() and 0xFFFFFFFFL
} catch (e: LinkageError) {
    null
}

/** Asks what to do with a running timer once the user is back from being away. */
@Composable
internal fun IdleTimerPrompt(
    tasks: List<SyncTask>, timers: Map<String, Long>, commands: TaskCommands?,
    idle: () -> Long? = ::systemIdleMillis,
    clock: () -> Long = System::currentTimeMillis,
    every: Long = IDLE_LOOK_MS,
) {
    if (commands == null) return
    var state by remember { mutableStateOf(IdleState()) }
    val running by rememberUpdatedState(timers)
    val timing = timers.isNotEmpty()
    LaunchedEffect(timing) {
        if (!timing) state = IdleState()
        else while (true) {
            state = idleStep(state, clock(), idle(), running)
            delay(every)
        }
    }
    val away = state.awaySince ?: return
    val stops = minutesUntil(away, timers)
    if (stops.isEmpty()) return
    val at = Instant.ofEpochMilli(away).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
    val names = stops.keys.joinToString(", ") { id -> tasks.find { it.id == id }?.title ?: "a task" }
    fun answered() { state = state.copy(awaySince = null) }
    AlertDialog(
        onDismissRequest = ::answered,
        title = { Text("Still timing $names") },
        text = { Text("Nothing was touched since $at. Keep the time, or stop the timer as of then?") },
        confirmButton = {
            TextButton(onClick = {
                answered()
                stops.forEach { (id, minutes) -> commands.stopTimer(id, null, minutes) }
            }) { Text("Stop at $at") }
        },
        dismissButton = { TextButton(onClick = ::answered) { Text("Keep the time") } },
    )
}
