package com.lifeops.briefing.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.calendar.Urgency
import com.lifeops.briefing.calendar.canBeAutoIgnored
import com.lifeops.briefing.calendar.postponed
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val RED = Urgency.LATE.fill
private val DUE = DateTimeFormatter.ofPattern("EEE, MMM d, h:mm a", Locale.US)

private fun dueText(task: SyncTask, zone: ZoneId): String =
    task.deadlineEpochMillis?.let { "Due " + DUE.format(Instant.ofEpochMilli(it).atZone(zone)) } ?: "No due date"

private fun length(millis: Long): String {
    val minutes = millis / 60_000
    val hours = minutes / 60
    return listOfNotNull("${hours}h".takeIf { hours > 0 }, "${minutes % 60}m".takeIf { minutes % 60 > 0 || hours == 0L })
        .joinToString(" ")
}

/** The red triangle of the header, with how many tasks cannot be done on time. */
@Composable
internal fun LateTriangle(count: Int, onClick: () -> Unit) {
    Row(
        Modifier.clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = "$count late" }
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Canvas(Modifier.size(16.dp, 14.dp)) {
            drawPath(Path().apply {
                moveTo(size.width / 2, 0f); lineTo(size.width, size.height); lineTo(0f, size.height); close()
            }, RED)
            val x = size.width / 2
            drawLine(Color.White, Offset(x, size.height * 0.35f), Offset(x, size.height * 0.66f), 2.dp.toPx())
            drawLine(Color.White, Offset(x, size.height * 0.75f), Offset(x, size.height * 0.88f), 2.dp.toPx())
        }
        Text("$count", color = RED, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 2.dp))
    }
}

/** What could not be scheduled on time, to be dealt with one by one or together. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LateDialog(tasks: List<SyncTask>, zone: ZoneId, today: LocalDate, host: CalendarHost, onClose: () -> Unit) {
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    var postponing by remember { mutableStateOf<List<SyncTask>?>(null) }
    var deleting by remember { mutableStateOf<List<SyncTask>?>(null) }
    // One that is no longer late has left the list, and the choice with it.
    val picked = tasks.filter { it.id in chosen }

    fun complete(these: List<SyncTask>) { these.forEach { host.setDone(it.id, true) }; chosen = emptySet() }
    fun ignorable(task: SyncTask) = task.copy(dropIfMissed = true).canBeAutoIgnored()
    fun ignore(these: List<SyncTask>) {
        these.filter(::ignorable).forEach { task ->
            host.changeTask(task.id) { it.copy(dropIfMissed = true) }
        }
        chosen = emptySet()
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Could not be scheduled on time") },
        text = {
            Column {
                if (tasks.isEmpty()) Text("Nothing is late.")
                else TextButton(onClick = {
                    chosen = if (picked.size == tasks.size) emptySet() else tasks.mapTo(mutableSetOf()) { it.id }
                }) { Text(if (picked.size == tasks.size) "Select none" else "Select all") }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    tasks.forEach { task ->
                        var menu by remember(task.id) { mutableStateOf(false) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RoundCheck(false, MaterialTheme.colorScheme.outline, "Done: ${task.title}") {
                                complete(listOf(task))
                            }
                            Column(Modifier.weight(1f).clickable { onClose(); host.openTask(task.id) }) {
                                Text(task.title)
                                Text(dueText(task, zone), color = RED, style = MaterialTheme.typography.bodySmall)
                                Text(length(task.remainingDurationMillis), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            PickBox(task.id in chosen, "Select ${task.title}") {
                                chosen = if (task.id in chosen) chosen - task.id else chosen + task.id
                            }
                            Box {
                                TextButton(
                                    onClick = { menu = true },
                                    modifier = Modifier.semantics { contentDescription = "Actions for ${task.title}" },
                                ) { Text("⋮") }
                                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                    @Composable
                                    fun action(name: String, run: () -> Unit) =
                                        DropdownMenuItem(text = { Text(name) }, onClick = { menu = false; run() })
                                    action("Complete") { complete(listOf(task)) }
                                    action("Postpone") { postponing = listOf(task) }
                                    if (ignorable(task)) action("Ignore") { ignore(listOf(task)) }
                                    if (host.deleteTask != null) action("Delete") { deleting = listOf(task) }
                                }
                            }
                        }
                    }
                }
                if (picked.isNotEmpty()) FlowRow {
                    TextButton(onClick = { complete(picked) }) { Text("Complete") }
                    TextButton(onClick = { postponing = picked }) { Text("Postpone") }
                    TextButton(onClick = { ignore(picked) }, enabled = picked.any(::ignorable)) {
                        Text("Ignore")
                    }
                    if (host.deleteTask != null) TextButton(onClick = { deleting = picked }) { Text("Delete", color = RED) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )

    postponing?.let { these ->
        MonthPicker(
            today.plusDays(1),
            onPick = { day ->
                these.forEach { task -> host.changeTask(task.id) { postponed(it, day, zone) } }
                postponing = null
                chosen = emptySet()
            },
            onClose = { postponing = null },
        )
    }
    deleting?.let { these ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(if (these.size == 1) "Delete task?" else "Delete ${these.size} tasks?") },
            text = {
                Column {
                    these.forEach { Text(it.title) }
                    if (these.any { it.recurrenceJson != null }) Text("All coming occurrences are deleted with it.")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    these.forEach { host.deleteTask?.invoke(it.id) }
                    deleting = null
                    chosen = emptySet()
                }) { Text(if (these.size == 1) "Delete task" else "Delete tasks", color = RED) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

/** The auto-ignored tasks due on one day. */
@Composable
internal fun IgnoredDialog(tasks: List<SyncTask>, zone: ZoneId, host: CalendarHost, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Ignored") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                tasks.forEach { task ->
                    Text(task.title)
                    Text(dueText(task, zone), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = { onClose(); host.openTask(task.id) }) { Text("Edit") }
                        TextButton(onClick = { host.changeTask(task.id) { it.copy(dropIfMissed = false) }; onClose() }) {
                            Text("Stop ignoring")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}
