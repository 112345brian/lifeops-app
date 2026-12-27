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
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.isLingering
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.parseQuickAdd
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the window can do to the shared tasks. */
interface TaskCommands {
    fun add(title: String, minutes: Long, due: String, priority: Int, recurrenceJson: String?)
    fun edit(id: String, title: String, minutes: Long, due: String, priority: Int)
    fun setCompleted(id: String, completed: Boolean)
    fun delete(id: String)
}

/** Today's board with the shared tasks on it, as the phone shows them. */
fun withSharedTasks(
    next: NextTasksState, shared: List<SyncTask>, hours: WorkHours, now: Instant, busy: List<TimeSpan> = emptyList(),
): NextTasksState {
    val shown = next.tasks.map { it.id }.toSet()
    val local = shared.filter { it.remainingDurationMillis > 0 && it.id !in shown && it.sourceId !in shown }
        .sortedWith(syncTaskOrder(syncFits(shared, hours, now, ZoneId.systemDefault(), busy)))
        .map { NextTask(id = it.id, title = it.title, start = null) }
    return next.copy(tasks = next.tasks + local)
}

@Composable
fun TasksPage(
    tasks: List<SyncTask>,
    commands: TaskCommands?,
    hours: WorkHours,
    onHoursPerDay: (Int) -> Unit,
    now: Instant,
    busy: List<TimeSpan> = emptyList(),
) {
    var editing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<SyncTask?>(null) }
    val zone = ZoneId.systemDefault()
    val stamp = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")
    val verdicts = syncFits(tasks, hours, now, zone, busy)
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TaskForm(null, "Add task") { title, minutes, due, priority, repeat ->
            commands?.add(title, minutes, due, priority, repeat)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Hours a day", style = MaterialTheme.typography.bodySmall)
            listOf(1, 2, 3, 4, 6).forEach { count ->
                FilterChip(selected = hours.perDay == Duration.ofHours(count.toLong()), onClick = { onHoursPerDay(count) },
                    label = { Text("$count h") })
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
        tasks.sortedWith(syncTaskOrder(verdicts)).forEach { task ->
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    if (editing == task.id) {
                        TaskForm(task, "Save") { title, minutes, due, priority, _ ->
                            commands?.edit(task.id, title, minutes, due, priority)
                            editing = null
                        }
                        TextButton(onClick = { editing = null }) { Text("Cancel") }
                    } else {
                        val done = task.remainingDurationMillis == 0L
                        Text(task.title, style = MaterialTheme.typography.titleMedium)
                        Text(if (done) "Done" else "${task.remainingDurationMillis / 60_000} min left",
                            style = MaterialTheme.typography.bodySmall)
                        if (isLingering(task.deadlineEpochMillis, task.earliestStartEpochMillis, done, now.toEpochMilli())) {
                            Text("Lingering", style = MaterialTheme.typography.bodySmall)
                        }
                        verdicts[task.id]?.let { fit ->
                            Text(fit.label(task.id) { id -> tasks.find { it.id == id }?.title }, style = MaterialTheme.typography.titleSmall,
                                color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                        task.deadlineEpochMillis?.let {
                            Text("Due ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall)
                        }
                        Row {
                            TextButton(onClick = { commands?.setCompleted(task.id, !done) }) {
                                Text(if (done) "Undo done" else "Mark done")
                            }
                            TextButton(onClick = { editing = task.id }) { Text("Edit") }
                            TextButton(onClick = { deleting = task }) { Text("Delete") }
                        }
                    }
                }
            }
        }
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
private fun TaskForm(task: SyncTask?, button: String, onSave: (String, Long, String, Int, String?) -> Unit) {
    var title by remember { mutableStateOf(task?.title.orEmpty()) }
    var minutes by remember { mutableStateOf(task?.let { "${it.estimatedDurationMillis / 60_000}" }.orEmpty()) }
    var due by remember { mutableStateOf(task?.deadlineEpochMillis?.let { dueText(it) }.orEmpty()) }
    var pickedPriority by remember { mutableStateOf(task?.priority?.coerceIn(0, 2)) }
    var asTyped by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    // A new task's line is read; a filled field wins over it.
    val found = if (task == null) parseQuickAdd(title, LocalDateTime.now()).takeIf { it.understoodSomething } else null
    val read = found.takeUnless { asTyped }
    val priority = pickedPriority ?: read?.priority ?: 0
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(title, { title = it }, label = { Text("Task") }, singleLine = true, modifier = Modifier.weight(2f))
            OutlinedTextField(minutes, { minutes = it }, label = { Text("Minutes") }, singleLine = true, modifier = Modifier.weight(0.6f))
            OutlinedTextField(due, { due = it }, label = { Text("Due (2027-01-04 17:00)") }, singleLine = true, modifier = Modifier.weight(1.2f))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Normal", "High", "Highest").forEachIndexed { value, label ->
                FilterChip(selected = priority == value, onClick = { pickedPriority = value }, label = { Text(label) })
            }
            Button(enabled = title.isNotBlank(), onClick = {
                val count = (if (minutes.isBlank()) read?.minutes else minutes.trim().toLongOrNull())
                    ?.takeIf { it in 1..525_600 }
                val date = due.ifBlank { read?.deadline?.let(::dueInput).orEmpty() }
                problem = when {
                    count == null -> "Enter minutes."
                    runCatching { parseDue(date) }.isFailure -> "Check the due date."
                    else -> null
                }
                if (problem == null) {
                    onSave(read?.title ?: title, count!!, date, priority, read?.repeat?.toJson(read.deadline))
                    if (task == null) {
                        title = ""; minutes = ""; due = ""; pickedPriority = null; asTyped = false
                    }
                }
            }) { Text(button) }
        }
        if (found != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                read?.let {
                    // What Add will save, typed fields included.
                    val saved = it.copy(
                        minutes = if (minutes.isBlank()) it.minutes else minutes.trim().toLongOrNull(),
                        deadline = if (due.isBlank()) it.deadline else runCatching { parseDue(due) }.getOrNull()
                            ?.let { at -> LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault()) },
                        priority = priority.takeIf { value -> value > 0 },
                    )
                    Text("${saved.title} · ${saved.summary()}", style = MaterialTheme.typography.bodySmall)
                }
                FilterChip(selected = asTyped, onClick = { asTyped = !asTyped }, label = { Text("As typed") })
            }
        }
        problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}
