package com.lifeops.briefing.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.Recurrence
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** What the add and edit forms save. */
data class TaskDraft(
    val title: String,
    val minutes: Long,
    val deadlineEpochMillis: Long?,
    val priority: Int,
    val recurrence: Recurrence?,
)

/** Add a task, or change [task]. Only the title is needed; it takes 30 minutes unless told. */
@Composable
fun TaskEditor(
    task: OwnedTaskEntity?,
    busy: Boolean,
    onBadInput: (String) -> Unit,
    onSave: (TaskDraft) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    var title by remember(task?.id) { mutableStateOf(task?.title ?: "") }
    var minutes by remember(task?.id) { mutableStateOf("${task?.estimatedDurationMillis?.div(60_000) ?: 30}") }
    var deadline by remember(task?.id) {
        mutableStateOf(task?.deadlineEpochMillis?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) })
    }
    var priority by remember(task?.id) { mutableStateOf(task?.priority ?: 0) }
    var repeat by remember(task?.id) { mutableStateOf(Recurrence.parse(task?.recurrenceJson)) }

    fun save() {
        if (busy || title.isBlank()) return
        val estimate = minutes.toLongOrNull()?.takeIf { it in 1..525600 }
            ?: return onBadInput("Minutes must be 1 to 525600.")
        val due = deadline?.atZone(zone)?.toInstant()?.toEpochMilli()
        val rule = repeat?.let {
            if (it.unit != Recurrence.Unit.MONTH) it else it.copy(dayOfMonth = deadline?.dayOfMonth ?: it.dayOfMonth)
        }
        onSave(TaskDraft(title, estimate, due, priority, rule))
        if (task == null) {
            title = ""; minutes = "30"; deadline = null; priority = 0; repeat = null
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(title, { title = it }, label = { Text("Task") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }), modifier = Modifier.fillMaxWidth())
        // Under the title, the only required field, so the keyboard never covers it.
        Button(enabled = !busy && title.isNotBlank(), onClick = ::save) { Text(if (task == null) "Add" else "Save") }
        Choices(listOf(15, 30, 60, 120).map { "$it" to if (it < 60) "$it min" else "${it / 60} h" }, minutes) { minutes = it }
        OutlinedTextField(minutes, { minutes = it }, label = { Text("Minutes") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val due = deadline
            DateButton(due?.toLocalDate(), "Deadline") { deadline = it.atTime(due?.toLocalTime() ?: LocalTime.of(17, 0)) }
            if (due != null) {
                TimeButton(due.toLocalTime()) { deadline = due.toLocalDate().atTime(it) }
                TextButton(onClick = { deadline = null }) { Text("Clear") }
            }
        }
        Choices(listOf(0 to "Normal", 1 to "High", 2 to "Highest"), priority) { priority = it }
        val units = listOf(null to "Once", Recurrence.Unit.DAY to "Daily", Recurrence.Unit.WEEK to "Weekly",
            Recurrence.Unit.MONTH to "Monthly")
        Choices(units, repeat?.unit) { unit -> repeat = unit?.let { Recurrence(1, it) } }
    }
}

@Composable
private fun <T> Choices(options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            FilterChip(selected = selected == value, onClick = { onPick(value) }, label = { Text(label) })
        }
    }
}

fun repeatLabel(recurrenceJson: String?): String? = Recurrence.parse(recurrenceJson)?.let {
    val unit = it.unit.name.lowercase()
    if (it.every == 1) "Every $unit" else "Every ${it.every} ${unit}s"
}
