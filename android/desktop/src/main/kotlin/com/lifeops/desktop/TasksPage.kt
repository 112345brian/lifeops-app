package com.lifeops.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.leftLabel
import com.lifeops.briefing.Learning
import com.lifeops.briefing.PastTask
import com.lifeops.briefing.toPastTask
import com.lifeops.briefing.ui.TaskBreakdown
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.learnedEstimate
import com.lifeops.briefing.partsLabel
import com.lifeops.briefing.suggestKind
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.fits
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the window can do to the shared tasks. */
interface TaskCommands {
    /** Null [minutes]: not given, so learned. Blank [kind]: none. */
    fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String)
    fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String)
    fun setCompleted(id: String, completed: Boolean)
    fun delete(id: String)
    fun logTime(id: String, minutes: Long)
    fun startTimer(id: String)
    fun stopTimer(id: String, part: String?, minutes: Long?)
    fun fixLast(id: String, minutes: Long)
    fun change(id: String, edit: (SyncTask) -> SyncTask)
    fun finishItem(id: String, item: String)
}

/** Today's board with the shared tasks on it, as the phone shows them. */
fun withSharedTasks(next: NextTasksState, shared: List<SyncTask>): NextTasksState {
    val shown = next.tasks.map { it.id }.toSet()
    val local = shared.filter { it.remainingDurationMillis > 0 && it.id !in shown && it.sourceId !in shown }
        .sortedWith(TASK_ORDER)
        .map { NextTask(id = it.id, title = it.title, start = null) }
    return next.copy(tasks = next.tasks + local)
}

@Composable
fun TasksPage(
    tasks: List<SyncTask>,
    commands: TaskCommands?,
    hoursPerDay: Int,
    onHoursPerDay: (Int) -> Unit,
    now: Instant,
    busy: List<TimeSpan> = emptyList(),
    /** Running timers, task id to start. */
    timers: Map<String, Long> = emptyMap(),
) {
    var editing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<SyncTask?>(null) }
    val zone = ZoneId.systemDefault()
    val stamp = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")
    val verdicts = fits(
        tasks.filter { it.remainingDurationMillis > 0 }.mapNotNull { task ->
            task.deadlineEpochMillis?.let {
                Due(task.id, Duration.ofMillis(task.remainingDurationMillis), Instant.ofEpochMilli(it))
            }
        },
        now, Duration.ofHours(hoursPerDay.toLong()), zone, busy,
    )
    val past = tasks.map { it.toPastTask() }
    val learning = remember(tasks) { Learning(tasks) }
    var session by remember { mutableStateOf<Pair<SyncTask, Boolean>?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TaskForm(null, "Add task", past) { title, minutes, due, priority, kind -> commands?.add(title, minutes, due, priority, kind) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Hours a day", style = MaterialTheme.typography.bodySmall)
            listOf(1, 2, 3, 4, 6).forEach { hours ->
                FilterChip(selected = hoursPerDay == hours, onClick = { onHoursPerDay(hours) }, label = { Text("$hours h") })
            }
        }
        if (verdicts.isNotEmpty()) {
            val short = verdicts.values.count { it.short }
            Text(
                if (short == 0) "Everything with a deadline fits." else "Not enough time for $short of ${verdicts.size}.",
                style = MaterialTheme.typography.titleMedium,
                color = if (short == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            )
        }
        if (tasks.isEmpty()) Text("No tasks yet.")
        tasks.sortedWith(TASK_ORDER).forEach { task ->
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    if (editing == task.id) {
                        TaskForm(task, "Save", past) { title, minutes, due, priority, kind ->
                            commands?.edit(task.id, title, minutes, due, priority, kind)
                            editing = null
                        }
                        TextButton(onClick = { editing = null }) { Text("Cancel") }
                    } else {
                        val done = task.remainingDurationMillis == 0L
                        Text(task.title, style = MaterialTheme.typography.titleMedium)
                        task.kind?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        Text(if (done) "Done" else leftLabel(task.estimatedDurationMillis, task.spentDurationMillis, task.remainingDurationMillis),
                            style = MaterialTheme.typography.bodySmall)
                        if (task.spentDurationMillis > 0) {
                            Text("${task.spentDurationMillis / 60_000} min spent", style = MaterialTheme.typography.bodySmall)
                        }
                        val started = timers[task.id]
                        started?.let {
                            Text("Timing since ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall)
                        }
                        verdicts[task.id]?.let { fit ->
                            Text(fit.label(), style = MaterialTheme.typography.titleSmall,
                                color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                        TaskBreakdown(task, learning.plan(task),
                            change = { commands?.change(task.id, it) },
                            finish = { commands?.finishItem(task.id, it) })
                        task.deadlineEpochMillis?.let {
                            Text("Due ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall)
                        }
                        Row {
                            TextButton(onClick = { commands?.setCompleted(task.id, !done) }) {
                                Text(if (done) "Undo done" else "Mark done")
                            }
                            if (started != null) {
                                TextButton(onClick = { commands?.stopTimer(task.id, null, null) }) { Text("Stop") }
                                TextButton(onClick = { session = task to true }) { Text("Part done") }
                            } else if (!done) {
                                TextButton(onClick = { commands?.startTimer(task.id) }) { Text("Start") }
                            }
                            if (!done) TextButton(onClick = { commands?.logTime(task.id, 15) }) { Text("Log 15 min") }
                            if (started == null && lastSession(task.spentJson) != null) {
                                TextButton(onClick = { session = task to false }) { Text("Fix time") }
                            }
                            TextButton(onClick = { editing = task.id }) { Text("Edit") }
                            TextButton(onClick = { deleting = task }) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
    session?.let { (task, running) ->
        val initial = if (running) {
            (now.toEpochMilli() - (timers[task.id] ?: now.toEpochMilli())).coerceAtLeast(0) / 60_000
        } else {
            (lastSession(task.spentJson)?.second ?: 0) / 60_000
        }
        var name by remember(task.id, running) { mutableStateOf("") }
        var minutes by remember(task.id, running) { mutableStateOf("$initial") }
        val value = minutes.trim().toLongOrNull()?.takeIf { it in 0..1440 }
        AlertDialog(
            onDismissRequest = { session = null },
            title = { Text(if (running) "Part done" else "Last session") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (running) OutlinedTextField(name, { name = it }, label = { Text("Part") }, singleLine = true)
                    OutlinedTextField(minutes, { minutes = it }, label = { Text("Minutes") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = value != null, onClick = {
                    if (running) {
                        commands?.stopTimer(task.id, name, value?.takeIf { minutes != "$initial" && it > 0 })
                    } else {
                        commands?.fixLast(task.id, value!!)
                    }
                    session = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { session = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { task ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this task?") },
            text = { Text("\"${task.title}\" will be removed here and on the phone.") },
            confirmButton = { TextButton(onClick = { commands?.delete(task.id); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep") } },
        )
    }
}

@Composable
private fun TaskForm(task: SyncTask?, button: String, past: List<PastTask>, onSave: (String, Long?, String, Int, String) -> Unit) {
    var title by remember { mutableStateOf(task?.title.orEmpty()) }
    // Blank and null mean not given.
    var minutes by remember {
        mutableStateOf(task?.takeIf { !it.estimateGuessed }?.let { "${it.estimatedDurationMillis / 60_000}" }.orEmpty())
    }
    var typedKind by remember { mutableStateOf(task?.let { it.kind.orEmpty() }) }
    var due by remember { mutableStateOf(task?.deadlineEpochMillis?.let { dueText(it) }.orEmpty()) }
    var priority by remember { mutableStateOf(task?.priority?.coerceIn(0, 2) ?: 0) }
    var problem by remember { mutableStateOf<String?>(null) }
    val guess = if (typedKind == null) suggestKind(title, past) else null
    val kind = typedKind ?: guess?.kind.orEmpty()
    val learned = learnedEstimate(kind, past)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(title, { title = it }, label = { Text("Task") }, singleLine = true, modifier = Modifier.weight(2f))
            OutlinedTextField(kind, { typedKind = it }, label = { Text("Kind") }, singleLine = true, modifier = Modifier.weight(0.8f))
            OutlinedTextField(minutes, { minutes = it }, label = { Text("Minutes") }, singleLine = true,
                placeholder = { Text("${learned.millis / 60_000}") }, modifier = Modifier.weight(0.6f))
            OutlinedTextField(due, { due = it }, label = { Text("Due (2027-01-04 17:00)") }, singleLine = true, modifier = Modifier.weight(1.2f))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Normal", "High", "Highest").forEachIndexed { value, label ->
                FilterChip(selected = priority == value, onClick = { priority = value }, label = { Text(label) })
            }
            Button(enabled = title.isNotBlank(), onClick = {
                val count = minutes.trim().toLongOrNull()?.takeIf { it in 1..525_600 }
                problem = when {
                    count == null && minutes.isNotBlank() -> "Check the minutes."
                    runCatching { parseDue(due) }.isFailure -> "Check the due date."
                    else -> null
                }
                if (problem == null) {
                    onSave(title, count, due, priority, kind)
                    if (task == null) {
                        title = ""; minutes = ""; typedKind = null; due = ""; priority = 0
                    }
                }
            }) { Text(button) }
        }
        listOfNotNull(guess?.why, learned.why, partsLabel(kind, past)).forEach {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}
