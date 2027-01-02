package com.lifeops.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import com.lifeops.briefing.reports.Session
import com.lifeops.briefing.reports.sessionKind
import com.lifeops.briefing.reports.sessionWhen
import com.lifeops.briefing.reports.withSession
import com.lifeops.briefing.reports.worklog
import com.lifeops.briefing.reports.worklogCsv
import com.lifeops.briefing.shownMinutes
import com.lifeops.briefing.sync.writeAtomically
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.reports.IdleState
import com.lifeops.briefing.reports.estimateVsSpent
import com.lifeops.briefing.reports.idleStep
import com.lifeops.briefing.reports.minutesUntil
import com.lifeops.briefing.reports.ownEstimateMillis
import com.lifeops.briefing.reports.totals
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.ScreenTitle
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
private enum class Report(val label: String) { ESTIMATES("Estimate vs spent"), WORKLOG("Worklog") }

/** Estimate against time spent over finished tasks, and the worklog. [onOpenTask] shows one on the Tasks page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReportsPage(tasks: List<SyncTask>, commands: TaskCommands?, onOpenTask: (String) -> Unit) {
    val zone = ZoneId.systemDefault()
    var report by remember { mutableStateOf(Report.ESTIMATES) }
    var editing by remember { mutableStateOf<Session?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val listed = remember(tasks) { estimateVsSpent(tasks) }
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
                Report.ESTIMATES -> {
                    val listed = estimateVsSpent(tasks)
                    val untimed = tasks.count { it.completed && it.spentDurationMillis == 0L }
                    val all = totals(listed)
                    if (listed.isEmpty()) note("No time has been recorded.")
                    else {
                        note("${durationWords(all.spentMillis)} spent, ${durationWords(all.estimateMillis)} estimated " +
                            "over ${all.tasks} finished tasks")
                        if (untimed > 0) note("$untimed more have no time recorded")
                    }
                    items(listed, key = { it.id }) { task ->
                        Line(task.title, "${durationWords(task.spentDurationMillis)} spent, " +
                            durationWords(task.ownEstimateMillis) +
                            (if (task.estimateGuessed) " guessed" else " estimated")) { onOpenTask(task.id) }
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

private fun LazyListScope.note(text: String, tag: String? = null) = item {
    Text(text, Modifier.padding(16.dp, 4.dp).then(if (tag == null) Modifier else Modifier.testTag(tag)),
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Line(left: String, right: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp, 4.dp)) {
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
