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
import com.lifeops.briefing.PastTask
import com.lifeops.briefing.learnedEstimate
import com.lifeops.briefing.partsLabel
import com.lifeops.briefing.suggestKind
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.tasks.QuickAdd
import com.lifeops.briefing.tasks.parseQuickAdd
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
    /** Blank for none. */
    val kind: String,
    /** The user did not give [minutes]. */
    val estimateGuessed: Boolean,
)

/** Add a task, or change [task]. Only the title is needed; the rest is learned or defaulted.
 * A new task's line is read ("essay 2h friday"); what is picked below wins over it.
 * [initialText] came from another app, so it is read only once edited. */
@Composable
fun TaskEditor(
    task: OwnedTaskEntity?,
    busy: Boolean,
    initialText: String? = null,
    /** Earlier tasks, to suggest a kind and fill in an estimate the user has not typed. */
    past: List<PastTask> = emptyList(),
    onBadInput: (String) -> Unit,
    onSave: (TaskDraft) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    var title by remember(task?.id) { mutableStateOf(task?.title ?: initialText.orEmpty()) }
    var asTyped by remember(task?.id) { mutableStateOf(false) }
    // Null until the user gives one; what is shown meanwhile is learned.
    var pickedMinutes by remember(task?.id) {
        mutableStateOf(task?.takeIf { !it.estimateGuessed }?.let { "${it.estimatedDurationMillis / 60_000}" })
    }
    var typedKind by remember(task?.id) { mutableStateOf(task?.let { it.kind.orEmpty() }) }
    var pickedDeadline by remember(task?.id) {
        mutableStateOf(task?.deadlineEpochMillis?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) })
    }
    var pickedPriority by remember(task?.id) { mutableStateOf(task?.priority) }
    var pickedRepeat by remember(task?.id) { mutableStateOf(Recurrence.parse(task?.recurrenceJson)) }
    var repeatPicked by remember(task?.id) { mutableStateOf(task != null) }

    val found = if (task == null && title != initialText) {
        parseQuickAdd(title, LocalDateTime.now()).takeIf { it.understoodSomething }
    } else {
        null
    }
    val read = found.takeUnless { asTyped }
    val guess = if (typedKind == null) suggestKind(read?.title ?: title, past) else null
    val kind = typedKind ?: guess?.kind.orEmpty()
    val learned = learnedEstimate(kind, past)
    val minutes = pickedMinutes ?: read?.minutes?.toString() ?: "${learned.millis / 60_000}"
    val deadline = pickedDeadline ?: read?.deadline
    val priority = pickedPriority ?: read?.priority ?: 0
    val repeat = if (repeatPicked) pickedRepeat else {
        read?.repeat?.let { Recurrence.parse(it.toJson(read.deadline)) }
    }

    fun save() {
        if (busy || title.isBlank()) return
        val estimate = minutes.toLongOrNull()?.takeIf { it in 1..525600 }
            ?: return onBadInput("Minutes must be 1 to 525600.")
        val due = deadline?.atZone(zone)?.toInstant()?.toEpochMilli()
        val rule = repeat?.let {
            if (it.unit != Recurrence.Unit.MONTH) it else it.copy(dayOfMonth = deadline?.dayOfMonth ?: it.dayOfMonth)
        }
        val guessed = pickedMinutes == null && read?.minutes == null
        onSave(TaskDraft(read?.title ?: title, estimate, due, priority, rule, kind, guessed))
        if (task == null) {
            title = ""; asTyped = false; pickedMinutes = null; typedKind = null; pickedDeadline = null
            pickedPriority = null; pickedRepeat = null; repeatPicked = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(title, { title = it }, label = { Text("Task") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }), modifier = Modifier.fillMaxWidth())
        // Under the title, the only required field, so the keyboard never covers it.
        Button(enabled = !busy && title.isNotBlank(), onClick = ::save) { Text(if (task == null) "Add" else "Save") }
        if (found != null) {
            if (read != null) {
                Text(read.title, style = MaterialTheme.typography.titleSmall)
                val saved = QuickAdd(read.title, minutes.toLongOrNull(), deadline, priority.takeIf { it > 0 })
                val every = repeatLabel(repeat?.toJson())
                Text(listOfNotNull(saved.summary(), every).filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall)
            }
            FilterChip(selected = asTyped, onClick = { asTyped = !asTyped }, label = { Text("As typed") })
        }
        OutlinedTextField(kind, { typedKind = it }, label = { Text("Kind") }, singleLine = true,
            supportingText = guess?.let { { Text(it.why) } }, modifier = Modifier.fillMaxWidth())
        Choices(listOf(15, 30, 60, 120).map { "$it" to if (it < 60) "$it min" else "${it / 60} h" }, minutes) { pickedMinutes = it }
        OutlinedTextField(minutes, { pickedMinutes = it }, label = { Text("Minutes") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        listOfNotNull(learned.why, partsLabel(kind, past)).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val due = deadline
            DateButton(due?.toLocalDate(), "Deadline") { pickedDeadline = it.atTime(due?.toLocalTime() ?: LocalTime.of(17, 0)) }
            if (due != null) {
                TimeButton(due.toLocalTime()) { pickedDeadline = due.toLocalDate().atTime(it) }
                if (pickedDeadline != null) TextButton(onClick = { pickedDeadline = null }) { Text("Clear") }
            }
        }
        Choices(listOf(0 to "Normal", 1 to "High", 2 to "Highest"), priority) { pickedPriority = it }
        val units = listOf(
            null to "Once", (Recurrence.Unit.DAY to false) to "Daily", (Recurrence.Unit.DAY to true) to "Weekdays",
            (Recurrence.Unit.WEEK to false) to "Weekly", (Recurrence.Unit.MONTH to false) to "Monthly",
        )
        Choices(units, repeat?.let { it.unit to it.weekdays }) { picked ->
            val after = repeat?.afterDone == true
            repeatPicked = true
            pickedRepeat = picked?.let { (unit, weekdays) -> Recurrence(1, unit, afterDone = after, weekdays = weekdays) }
        }
        // Without a deadline there is no schedule to keep; it always counts from done.
        repeat?.takeIf { deadline != null }?.let { rule ->
            Choices(listOf(false to "On schedule", true to "After done"), rule.afterDone) {
                repeatPicked = true
                pickedRepeat = rule.copy(afterDone = it)
            }
        }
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
    val unit = if (it.weekdays) "weekday" else it.unit.name.lowercase()
    (if (it.every == 1) "Every $unit" else "Every ${it.every} ${unit}s") + if (it.afterDone) " after done" else ""
}
