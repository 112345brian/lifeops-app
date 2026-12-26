package com.lifeops.briefing.ui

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
    var deadline by remember { mutableStateOf("") }
    var priority by remember { mutableStateOf(0) }
    var date by remember { mutableStateOf(LocalDate.now().toString()) }
    var from by remember { mutableStateOf("") }
    var until by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<ScheduleResult?>(null) }
    var previewTaskIds by remember { mutableStateOf(emptyList<OwnedTaskEntity>()) }
    var busy by remember { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun command(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block(); result = null; message = null }
            catch (e: Exception) { message = e.message ?: "Couldn't save the task." }
            finally { busy = false }
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Tasks and plan") }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Your LifeOps tasks", style = MaterialTheme.typography.headlineMedium)
            Text("Saved on this phone. Your connected FlowSavvy schedule stays separate while local planning is being built.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SectionLabel("Add a task")
            OutlinedTextField(title, { title = it }, label = { Text("What needs doing?") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(minutes, { minutes = it }, label = { Text("Time needed in minutes") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(deadline, { deadline = it }, label = { Text("Deadline, optional") },
                supportingText = { Text("Local time: yyyy-MM-dd HH:mm") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0 to "Normal", 1 to "High", 2 to "Highest").forEach { (value, label) ->
                    FilterChip(selected = priority == value, onClick = { priority = value }, label = { Text(label) })
                }
            }
            Button(enabled = !busy && title.isNotBlank(), onClick = {
                command {
                    val estimate = requireNotNull(minutes.toLongOrNull()?.takeIf { it in 1..525600 }) { "Enter a duration between 1 and 525600 minutes." }
                    val due = deadline.trim().takeIf { it.isNotEmpty() }?.let { LocalDateTime.parse(it, stamp).atZone(zone).toInstant().toEpochMilli() }
                    repository.create(title, Duration.ofMinutes(estimate).toMillis(), System.currentTimeMillis(), due, priority)
                    title = ""; minutes = ""; deadline = ""
                }
            }) { Text("Add task") }
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            HorizontalDivider(thickness = 2.dp)
            SectionLabel("Tasks")
            if (tasks.isEmpty()) Text("Add your first task to build a local plan.")
            tasks.forEach { task ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(task.title, style = MaterialTheme.typography.titleMedium)
                        Text(if (task.completed) "Done" else "${Duration.ofMillis(task.remainingDurationMillis).toMinutes()} min left",
                            style = MaterialTheme.typography.bodySmall)
                        task.deadlineEpochMillis?.let { Text("Due ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall) }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(enabled = !busy, onClick = { command { repository.setCompleted(task.id, !task.completed) } }) {
                                Text(if (task.completed) "Undo done" else "Mark done")
                            }
                            if (!task.completed) TextButton(enabled = !busy, onClick = { command { repository.recordProgress(task.id, Duration.ofMinutes(15).toMillis()) } }) { Text("Log 15 min") }
                        }
                    }
                }
            }
            HorizontalDivider(thickness = 2.dp)
            SectionLabel("Preview a plan")
            Text("Choose an available window. This preview does not yet check your calendar or change any events.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(date, { date = it; result = null }, label = { Text("Date: yyyy-MM-dd") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(from, { from = it; result = null }, label = { Text("From: HH:mm") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(until, { until = it; result = null }, label = { Text("Until: HH:mm") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Button(enabled = !busy, onClick = {
                try {
                    val day = LocalDate.parse(date)
                    val window = TimeSpan(day.atTime(LocalTime.parse(from)).atZone(zone).toInstant(),
                        day.atTime(LocalTime.parse(until)).atZone(zone).toInstant())
                    val completed = tasks.filter { it.completed }.map { it.id }.toSet()
                    val inputs = tasks.mapNotNull { it.toPlanningTask(completed) }
                    result = scheduleTasks(inputs, listOf(window))
                    previewTaskIds = tasks
                    message = null
                } catch (e: Exception) { result = null; message = e.message ?: "Check the date, times and task constraints." }
            }) { Text("Preview plan") }
            result?.let { plan ->
                Text("Preview only", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                val names = previewTaskIds.associate { it.id to it.title }
                plan.blocks.entries.sortedBy { it.value.firstOrNull()?.start }.forEach { (id, blocks) ->
                    blocks.forEach { block ->
                        Text("${stamp.format(block.start.atZone(zone))} – ${block.end.atZone(zone).toLocalTime()}  ${names[id] ?: id}",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
                plan.issues.forEach { (id, issue) -> Text("${names[id] ?: id}: ${issue.name.lowercase().replace('_', ' ')}", color = MaterialTheme.colorScheme.error) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
