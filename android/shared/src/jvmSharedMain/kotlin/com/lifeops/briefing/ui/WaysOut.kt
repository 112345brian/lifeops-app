package com.lifeops.briefing.ui

import androidx.compose.ui.Alignment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.dropOutcome
import com.lifeops.briefing.scheduling.dueOn
import com.lifeops.briefing.scheduling.firstFit
import com.lifeops.briefing.scheduling.hoursOutcome
import com.lifeops.briefing.scheduling.isLingering
import com.lifeops.briefing.scheduling.isOverdue
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.scheduling.laterOutcome
import com.lifeops.briefing.scheduling.missedTasks
import com.lifeops.briefing.scheduling.overBy
import com.lifeops.briefing.scheduling.sweepTasks
import com.lifeops.briefing.scheduling.syncDayLoads
import com.lifeops.briefing.scheduling.weekLine
import com.lifeops.briefing.scheduling.words
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** What the answers are worked out from: the same things the list's verdicts are. */
class Planned(
    val tasks: List<SyncTask>,
    val hours: WorkHours,
    val now: Instant,
    val zone: ZoneId,
    val busy: List<TimeSpan>,
)

/** A way out of a short task that shows its result before it saves. */
sealed interface Way {
    val id: String
    data class Later(override val id: String) : Way
    data class More(override val id: String, val limit: Limit) : Way
    data class Drop(override val id: String) : Way
}

/** The four ways out under a short task. An overdue one has no hours to add to. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WaysOutButtons(id: String, limit: Limit?, onWay: (Way) -> Unit, onBreakDown: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { onWay(Way.Later(id)) }) { Text("Later date") }
        limit?.let { TextButton(onClick = { onWay(Way.More(id, it)) }) { Text("More hours") } }
        TextButton(onClick = onBreakDown) { Text("Break down") }
        TextButton(onClick = { onWay(Way.Drop(id)) }) { Text("Drop") }
    }
}

/** The one dialog behind [way]. Nothing is saved until its button is pressed. */
@Composable
fun WayDialog(
    way: Way, planned: Planned, onClose: () -> Unit,
    onDeadline: (id: String, deadline: Long) -> Unit, onDrop: (id: String) -> Unit, onOpenLimit: (Limit) -> Unit,
) {
    val task = planned.tasks.find { it.id == way.id } ?: return
    when (way) {
        is Way.Later -> LaterDialog(task, planned, onClose) { onDeadline(task.id, it); onClose() }
        is Way.More -> {
            val result by computed(way, planned.tasks, planned.hours, initial = "…") {
                hoursOutcome(way.limit, planned.tasks, task.id, planned.hours, planned.now, planned.zone, planned.busy)
            }
            AlertDialog(
                onDismissRequest = onClose,
                title = { Text(way.limit.words) },
                text = { Text(result) },
                confirmButton = { TextButton(onClick = { onOpenLimit(way.limit); onClose() }) { Text("Open") } },
                dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
            )
        }
        is Way.Drop -> {
            val result by computed(way, planned.tasks, planned.hours, initial = "…") {
                dropOutcome(planned.tasks, task.id, planned.hours, planned.now, planned.zone, planned.busy)
            }
            AlertDialog(
                onDismissRequest = onClose,
                title = { Text("Drop \"${task.title}\"?") },
                text = {
                    Column {
                        Text(result)
                        if (task.recurrenceJson != null) Text("Stops repeating")
                    }
                },
                confirmButton = { TextButton(onClick = { onDrop(task.id); onClose() }) { Text("Drop") } },
                dismissButton = { TextButton(onClick = onClose) { Text("Keep") } },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LaterDialog(task: SyncTask, planned: Planned, onClose: () -> Unit, onSave: (Long) -> Unit) {
    var picked by remember(task.id) { mutableStateOf<LocalDate?>(null) }
    var picking by remember { mutableStateOf(false) }
    // Wrapped: "not worked out yet" and "no date fits" are told apart.
    val first by computed(task.id, planned.tasks, planned.hours, initial = null) {
        listOf(firstFit(planned.tasks, task.id, planned.hours, planned.now, planned.zone, planned.busy))
    }
    val date = picked ?: first?.single()
    val deadline = date?.let { dueOn(task, it, planned.zone) }?.takeIf { it > planned.now.toEpochMilli() }
    val result by computed(deadline, planned.tasks, planned.hours, initial = "") {
        deadline?.let {
            laterOutcome(planned.tasks, task.id, it, planned.hours, planned.now, planned.zone, planned.busy)
        }.orEmpty()
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(task.title) },
        text = {
            Column {
                TextButton(onClick = { picking = true }) {
                    Text(date?.format(DateTimeFormatter.ofPattern("EEE MMM d")) ?: "Pick date")
                }
                Text(if (date == null && first != null) "No date fits" else result)
            }
        },
        confirmButton = { TextButton(enabled = deadline != null, onClick = { onSave(deadline!!) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
    if (picking) {
        // The picker works in UTC midnights, so convert both ways in UTC.
        val state = rememberDatePickerState(
            (date ?: planned.now.atZone(planned.zone).toLocalDate()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { picked = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    picking = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

/** Whether the coming week fits, in hours: one line, and a row a day when tapped. */
@Composable
fun WeekLine(planned: Planned, verdicts: Map<String, Fit>) {
    var open by remember { mutableStateOf(false) }
    val minute = planned.now.epochSecond / 60
    val days by computed(planned.tasks, planned.hours, planned.busy, minute, initial = emptyList()) {
        syncDayLoads(planned.tasks, planned.hours, planned.now, planned.zone, planned.busy)
    }
    if (days.isEmpty() || planned.tasks.none { !it.completed }) return
    val over = overBy(days)
    val end = days.last().date.plusDays(1).atStartOfDay(planned.zone).toInstant().toEpochMilli()
    // Hours of its own can make one short where the week as a whole has room.
    val short = over.any { it } ||
        planned.tasks.any { verdicts[it.id]?.let { fit -> fit.short && !fit.overdue } == true && (it.deadlineEpochMillis ?: Long.MAX_VALUE) <= end }
    val error = MaterialTheme.colorScheme.error
    val plain = MaterialTheme.colorScheme.onSurface
    Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp)) {
        Text(weekLine(days), style = MaterialTheme.typography.titleMedium, color = if (short) error else plain)
        if (open) days.zip(over).forEach { (day, tooMuch) ->
            Text(
                "${day.date.format(DateTimeFormatter.ofPattern("EEE d"))} · ${day.due.words()} due · ${day.free.words()} free",
                style = MaterialTheme.typography.bodyMedium, color = if (tooMuch) error else plain,
            )
        }
    }
}

/** Asks about one missed task at a time, the newest first. Unanswered, it goes after a week. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MissedCard(planned: Planned, onWay: (Way) -> Unit, onDone: (id: String) -> Unit) {
    val missed = missedTasks(planned.tasks, planned.now)
    val task = missed.firstOrNull() ?: return
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RoundCheck(false, MaterialTheme.colorScheme.outline, "Done: ${task.title}") { onDone(task.id) }
            Text(
                "Missed: ${task.title}" + if (missed.size > 1) " (+${missed.size - 1})" else "",
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onWay(Way.Later(task.id)) }) { Text("New date") }
            TextButton(onClick = { onWay(Way.Drop(task.id)) }) { Text("Drop") }
        }
    }
}

/** The weekly look at what is overdue, short or lingering: a new date, drop it, or keep it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SweepScreen(planned: Planned, verdicts: Map<String, Fit>, onWay: (Way) -> Unit, onClose: () -> Unit) {
    var kept by remember { mutableStateOf(emptySet<String>()) }
    val left = sweepTasks(planned.tasks, verdicts, planned.now, planned.hours.sets.prefer).filter { it.id !in kept }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            Column(Modifier.padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Sweep", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text("Done") }
                }
                if (left.isEmpty()) Text("Nothing left")
                LazyColumn {
                    items(left, key = { it.id }) { task ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Text(task.title, style = MaterialTheme.typography.bodyLarge)
                            val why = when {
                                isOverdue(task, planned.now) -> "Overdue"
                                isLingering(task, planned.now) -> "Lingering"
                                else -> verdicts[task.id]
                                    ?.label(task.id) { id -> planned.tasks.find { it.id == id }?.title }.orEmpty()
                            }
                            Text(why, style = MaterialTheme.typography.bodySmall,
                                color = if (why == "Lingering") MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.error)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { onWay(Way.Later(task.id)) }) { Text("New date") }
                                TextButton(onClick = { onWay(Way.Drop(task.id)) }) { Text("Drop") }
                                TextButton(onClick = { kept = kept + task.id }) { Text("Keep") }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}
