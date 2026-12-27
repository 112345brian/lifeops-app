package com.lifeops.briefing.ui

import java.time.LocalTime
import com.lifeops.briefing.scheduling.dayPlan
import com.lifeops.briefing.scheduling.TimeSpan
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import com.lifeops.briefing.scheduling.fits
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.Due
import android.content.Context
import java.time.ZoneOffset
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Alignment
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.TimePicker
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.*
import com.lifeops.briefing.scheduling.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

/** Local task commands are deliberately separate from the connected calendar until migration is reviewed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalTasksScreen() {
    val context = LocalContext.current
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val repository = remember(db) { OwnedTaskRepository(db) }
    val tasks by db.ownedTaskDao().observeAll().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("") }
    var deadline by remember { mutableStateOf<LocalDateTime?>(null) }
    var deleting by remember { mutableStateOf<OwnedTaskEntity?>(null) }
    var priority by remember { mutableStateOf(0) }
    val prefs = remember(context) { context.getSharedPreferences("planning", Context.MODE_PRIVATE) }
    var hoursPerDay by remember { mutableStateOf(prefs.getInt("hoursPerDay", 3)) }
    var showSchedule by remember { mutableStateOf(prefs.getBoolean("daySchedule", false)) }
    var from by remember { mutableStateOf(LocalTime.ofSecondOfDay(prefs.getInt("dayFrom", 9 * 3600).toLong())) }
    var until by remember { mutableStateOf(LocalTime.ofSecondOfDay(prefs.getInt("dayUntil", 17 * 3600).toLong())) }
    var adding by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val stamp = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")

    fun command(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block(); message = null }
            catch (e: Exception) { message = e.message ?: "Couldn't save the task." }
            finally { busy = false }
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Tasks") }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { adding = !adding }, modifier = Modifier.fillMaxWidth()) {
                Text(if (adding) "Close" else "Add a task")
            }
            if (adding) {
                OutlinedTextField(title, { title = it }, label = { Text("What needs doing?") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 60, 120).forEach { value ->
                        FilterChip(selected = minutes == "$value", onClick = { minutes = "$value" },
                            label = { Text(if (value < 60) "$value min" else "${value / 60} h") })
                    }
                }
                OutlinedTextField(minutes, { minutes = it }, label = { Text("Time needed in minutes") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val due = deadline
                    DateButton(due?.toLocalDate(), "Add deadline") { deadline = it.atTime(due?.toLocalTime() ?: LocalTime.of(17, 0)) }
                    if (due != null) {
                        TimeButton(due.toLocalTime()) { deadline = due.toLocalDate().atTime(it) }
                        TextButton(onClick = { deadline = null }) { Text("Clear") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Normal", 1 to "High", 2 to "Highest").forEach { (value, label) ->
                        FilterChip(selected = priority == value, onClick = { priority = value }, label = { Text(label) })
                    }
                }
                Button(enabled = !busy && title.isNotBlank(), onClick = {
                    command {
                        val estimate = requireNotNull(minutes.toLongOrNull()?.takeIf { it in 1..525600 }) { "Enter a duration between 1 and 525600 minutes." }
                        val due = deadline?.atZone(zone)?.toInstant()?.toEpochMilli()
                        repository.create(title, Duration.ofMinutes(estimate).toMillis(), System.currentTimeMillis(), due, priority)
                        title = ""; minutes = ""; deadline = null; adding = false
                    }
                }) { Text("Add task") }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            Text("By priority", style = MaterialTheme.typography.titleSmall)
            Text("Hours a day you can give these", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 2, 3, 4, 6).forEach { hours ->
                    FilterChip(selected = hoursPerDay == hours, label = { Text("$hours h") }, onClick = {
                        hoursPerDay = hours
                        prefs.edit().putInt("hoursPerDay", hours).apply()
                    })
                }
            }
            val now = Instant.now()
            val lastDeadline = tasks.filter { !it.completed }.mapNotNull { it.deadlineEpochMillis }.maxOrNull()
            val busyTime = remember(lastDeadline, showSchedule) {
                val endOfToday = LocalDate.now().plusDays(1).atStartOfDay(zone).toInstant()
                PhoneCalendar.busy(context, now, maxOf(endOfToday, lastDeadline?.let(Instant::ofEpochMilli) ?: endOfToday))
            }
            val verdicts = fits(
                tasks.filter { !it.completed && it.remainingDurationMillis > 0 }.mapNotNull { task ->
                    task.deadlineEpochMillis?.let {
                        Due(task.id, Duration.ofMillis(task.remainingDurationMillis), Instant.ofEpochMilli(it))
                    }
                },
                now, Duration.ofHours(hoursPerDay.toLong()), zone, busyTime,
            )
            if (verdicts.isNotEmpty()) {
                val short = verdicts.values.count { it.short }
                Text(
                    if (short == 0) "Everything with a deadline fits." else "Not enough time for $short of ${verdicts.size}.",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (short == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                )
                if (!PhoneCalendar.isOn(context) || !PhoneCalendar.hasPermission(context)) {
                    Text("Calendar not counted", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (tasks.isEmpty()) Text("No tasks yet.")
            val ordered = tasks.sortedWith(compareBy<OwnedTaskEntity> { it.completed }.thenByDescending { it.priority }
                .thenBy { it.deadlineEpochMillis ?: Long.MAX_VALUE })
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(value = showSchedule, role = Role.Switch) {
                    showSchedule = it
                    prefs.edit().putBoolean("daySchedule", it).apply()
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Schedule for the day", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(checked = showSchedule, onCheckedChange = null)
            }
            if (showSchedule) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TimeButton(from) { from = it; prefs.edit().putInt("dayFrom", it.toSecondOfDay()).apply() }
                    TimeButton(until) { until = it; prefs.edit().putInt("dayUntil", it.toSecondOfDay()).apply() }
                }
                if (from >= until) {
                    Text("The end of the day must be after its start.", color = MaterialTheme.colorScheme.error)
                } else {
                    val today = LocalDate.now()
                    val blocks = dayPlan(
                        ordered.filter { !it.completed && it.remainingDurationMillis > 0 }.map {
                            Due(it.id, Duration.ofMillis(it.remainingDurationMillis), Instant.MAX)
                        },
                        TimeSpan(today.atTime(from).atZone(zone).toInstant(), today.atTime(until).atZone(zone).toInstant()),
                        now,
                        busyTime,
                    )
                    if (blocks.isEmpty()) Text("Nothing to schedule in the rest of today.")
                    val names = tasks.associate { it.id to it.title }
                    val clock = DateTimeFormatter.ofPattern("h:mm a")
                    blocks.forEach { (id, span) ->
                        Text("${clock.format(span.start.atZone(zone))} – ${clock.format(span.end.atZone(zone))}  ${names[id]}")
                    }
                }
                HorizontalDivider()
            }
            // Done last, then by priority; the deadline breaks ties.
            ordered.forEach { task ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(task.title, style = MaterialTheme.typography.titleMedium)
                        Text(if (task.completed) "Done" else "${Duration.ofMillis(task.remainingDurationMillis).toMinutes()} min left",
                            style = MaterialTheme.typography.bodySmall)
                        verdicts[task.id]?.let { fit ->
                            Text(fit.label(), style = MaterialTheme.typography.titleSmall,
                                color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                        task.deadlineEpochMillis?.let { Text("Due ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall) }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(enabled = !busy, onClick = { command { repository.setCompleted(task.id, !task.completed) } }) {
                                Text(if (task.completed) "Undo done" else "Mark done")
                            }
                            TextButton(enabled = !busy, onClick = { deleting = task }) { Text("Delete") }
                            if (!task.completed) TextButton(enabled = !busy, onClick = { command { repository.recordProgress(task.id, Duration.ofMinutes(15).toMillis()) } }) { Text("Log 15 min") }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    deleting?.let { task ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this task?") },
            text = { Text("\"${task.title}\" and its logged progress will be removed from this phone.") },
            confirmButton = {
                TextButton(onClick = { deleting = null; command { db.ownedTaskDao().deleteById(task.id) } }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep") } },
        )
    }
}

private fun Fit.label(): String {
    fun Duration.words(): String {
        val minutes = abs().toMinutes()
        return if (minutes < 60) "$minutes min" else "${minutes / 60} h" + (minutes % 60).let { if (it == 0L) "" else " $it min" }
    }
    return when {
        overdue -> "Overdue"
        short -> "Short by ${spare.words()}"
        tight -> "Tight, ${spare.words()} to spare"
        else -> "Enough time, ${spare.words()} to spare"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateButton(value: LocalDate?, empty: String, onPick: (LocalDate) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) {
        Text(value?.format(DateTimeFormatter.ofPattern("EEE MMM d")) ?: empty)
    }
    if (open) {
        // The picker works in UTC midnights, so convert both ways in UTC.
        val state = rememberDatePickerState((value ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    open = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeButton(value: LocalTime, onPick: (LocalTime) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) { Text(value.format(DateTimeFormatter.ofPattern("h:mm a"))) }
    if (open) {
        val state = rememberTimePickerState(value.hour, value.minute)
        AlertDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = { onPick(LocalTime.of(state.hour, state.minute)); open = false }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
            text = { TimePicker(state) },
        )
    }
}
