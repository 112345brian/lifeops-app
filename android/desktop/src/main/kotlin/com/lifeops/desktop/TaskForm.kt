package com.lifeops.desktop

import com.lifeops.briefing.ui.AskTotal
import com.lifeops.briefing.ui.BLOCK_PRESETS
import com.lifeops.briefing.ui.DurationDialog
import com.lifeops.briefing.ui.HourChips
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.PastTask
import com.lifeops.briefing.TASK_COLOURS
import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.details
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.learnedEstimate
import com.lifeops.briefing.suggestDuration
import com.lifeops.briefing.Field
import com.lifeops.briefing.Filled
import com.lifeops.briefing.suggestDetails
import com.lifeops.briefing.ui.SuggestionChips
import com.lifeops.briefing.partsLabel
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.suggestKind
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.parseQuickAdd
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** What the form saves, in the words [TaskStore] reads. */
data class TaskFormResult(
    val title: String,
    /** Null: not given, so learned. */
    val minutes: Long?,
    /** "2027-01-04 17:00", blank for none. */
    val due: String,
    val priority: Int,
    /** Blank for none. */
    val kind: String,
    /** The repeat read from a new task's line. */
    val recurrenceJson: String?,
    /** Null: left alone. */
    val availableFrom: String?,
    val listName: String,
    val extras: TaskExtras,
)

/** Add a task, or change [task]: the phone's form. Only the title is needed. A new
 * task's line is read ("essay 2h friday"); what is picked below wins over it. */
@Composable
internal fun TaskForm(
    task: SyncTask?,
    past: List<PastTask>,
    sets: HourSets,
    /** Lists already in use, to pick from. */
    lists: List<String>,
    onClose: () -> Unit,
    /** An existing task's state and actions, above its fields. */
    panel: (@Composable () -> Unit)? = null,
    /** Asks Claude for the total; null where nothing can. */
    spark: (() -> Unit)? = null,
    /** Whether a new task can be sent to be broken down. */
    canBreakDown: Boolean = false,
    /** For a new task: the one it waits for. It starts in the same list and hours. */
    follows: SyncTask? = null,
    onSave: (TaskFormResult) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    fun local(at: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), zone)
    var problem by remember { mutableStateOf<String?>(null) }
    var more by remember { mutableStateOf(false) }
    var newList by remember { mutableStateOf(false) }
    var pickingDuration by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf(task?.title.orEmpty()) }
    var asTyped by remember { mutableStateOf(false) }
    // Null until the user gives one; what is shown meanwhile is learned.
    // A total taken or rescaled meanwhile replaces what the form held.
    var pickedMinutes by remember(task?.takeIf { !it.estimateGuessed }?.estimatedDurationMillis) {
        mutableStateOf(task?.takeIf { !it.estimateGuessed }?.let { it.estimatedDurationMillis / 60_000 })
    }
    var typedKind by remember { mutableStateOf(task?.let { it.kind.orEmpty() }) }
    var pickedDeadline by remember { mutableStateOf(task?.deadlineEpochMillis?.let(::local)) }
    var deadlineCleared by remember { mutableStateOf(false) }
    var pickedPriority by remember { mutableStateOf(task?.priority?.coerceIn(0, 2)) }
    var pickedRepeat by remember { mutableStateOf(Recurrence.parse(task?.recurrenceJson)) }
    var repeatPicked by remember { mutableStateOf(false) }
    // Shown only while it is still ahead.
    val shownFrom = remember {
        task?.earliestStartEpochMillis?.takeIf { it > System.currentTimeMillis() }?.let { dueText(it) }.orEmpty()
    }
    var from by remember { mutableStateOf(task?.earliestStartEpochMillis?.takeIf { shownFrom.isNotEmpty() }?.let(::local)) }
    var fromCleared by remember { mutableStateOf(false) }
    var listName by remember { mutableStateOf((task ?: follows)?.listName.orEmpty()) }
    // The stored form, so that several sets keep apart.
    var hours by remember { mutableStateOf((task ?: follows)?.hoursSpec.orEmpty()) }
    var block by remember {
        mutableStateOf(if (task?.wholeBlock == true) 0L else (task?.minimumBlockMillis ?: (15 * 60_000L)) / 60_000)
    }
    var blockPicked by remember { mutableStateOf(false) }
    var dropIfMissed by remember { mutableStateOf(task?.dropIfMissed ?: false) }
    var details by remember { mutableStateOf(task?.details ?: TaskDetails()) }
    // A new task shows the default buffer until one is picked.
    var pickedBefore by remember { mutableStateOf<Int?>(null) }
    var pickedAfter by remember { mutableStateOf<Int?>(null) }
    val buffered = if (task != null) details else details.copy(
        bufferBeforeMinutes = pickedBefore ?: sets.bufferMinutes, bufferAfterMinutes = pickedAfter ?: sets.bufferMinutes,
    )

    // A new task's line is read; a picked field wins over it.
    val found = if (task == null) parseQuickAdd(title, LocalDateTime.now()).takeIf { it.understoodSomething } else null
    val read = found.takeUnless { asTyped }
    val guess = if (typedKind == null) suggestKind(read?.title ?: title, past) else null
    val kind = typedKind ?: guess?.kind.orEmpty()
    val wanted = read?.title ?: title
    val learned = remember(wanted, kind, past) {
        if (task == null) suggestDuration(wanted, kind, past) else learnedEstimate(kind, past)
    }
    val minutes = pickedMinutes ?: read?.minutes
    val deadline = pickedDeadline ?: read?.deadline.takeUnless { deadlineCleared }
    val priority = pickedPriority ?: read?.priority ?: 0
    val opens = from ?: read?.startAt?.takeUnless { fromCleared }
    val readRepeat = read?.repeat?.toJson(read.deadline)
    val repeat = if (repeatPicked) pickedRepeat else pickedRepeat ?: Recurrence.parse(readRepeat)

    var breakDown by remember { mutableStateOf(false) }
    val offers = if (task != null) emptyList() else {
        val filled = Filled(listName, details.location.orEmpty(), hours, deadline != null || deadlineCleared)
        val length = minutes ?: (learned.millis / 60_000)
        remember(wanted, past, length, filled, sets) {
            suggestDetails(wanted, past, length, filled, sets, LocalDateTime.now(), zone)
        }.filter { canBreakDown || it.field != Field.BREAKDOWN }
    }

    fun result(): TaskFormResult {
        val count = minutes?.takeIf { it in 1..525_600 }
        val fromText = opens?.let(::dueInput).orEmpty()
        val extras = TaskExtras(
            hours = hours,
            // An unusual length from elsewhere is left unless one is picked.
            wholeBlock = (block == 0L).takeIf { blockPicked },
            minimumBlockMillis = ((if (block == 0L) 15 else block) * 60_000).takeIf { blockPicked },
            dropIfMissed = dropIfMissed,
            repeat = if (repeatPicked) pickedRepeat?.toJson().orEmpty() else null,
            details = buffered,
            waitsFor = listOfNotNull(follows?.id),
            breakDown = breakDown && offers.any { it.field == Field.BREAKDOWN },
        )
        return TaskFormResult(
            read?.title ?: title, count, deadline?.let(::dueInput).orEmpty(), priority, kind, readRepeat,
            fromText.takeIf { task == null || it != shownFrom }, listName, extras,
        )
    }

    // The fields as the form opened, before anything was touched.
    val opened = remember { task?.let { result() } }

    fun save() {
        if (title.isBlank()) return
        problem = when {
            minutes != null && minutes !in 1..525_600 -> "Check the minutes."
            runCatching { sets.spec(hours) }.isFailure -> "Check the hours."
            else -> null
        }
        if (problem != null) return
        val saved = result()
        onSave(saved.copy(extras = saved.extras.copy(opened = opened)))
    }


    val titleFocus = remember { FocusRequester() }
    if (task == null) LaunchedEffect(Unit) { titleFocus.requestFocus() }

    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close") }
            Spacer(Modifier.weight(1f))
            Button(enabled = title.isNotBlank(), onClick = ::save) { Text(if (task == null) "Add" else "Save") }
        }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextField(title, { title = it }, placeholder = { Text("essay 2h friday", style = MaterialTheme.typography.headlineSmall) },
                textStyle = MaterialTheme.typography.headlineSmall, singleLine = true,
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier.fillMaxWidth().focusRequester(titleFocus))
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (found != null) {
                read?.let {
                    Text(it.title, style = MaterialTheme.typography.titleSmall)
                    // What Add will save, picked fields included.
                    val saved = it.copy(minutes = minutes, deadline = deadline, priority = priority.takeIf { value -> value > 0 },
                        startAt = opens)
                    Text(saved.summary(), style = MaterialTheme.typography.bodySmall)
                }
                FilterChip(selected = asTyped, onClick = { asTyped = !asTyped }, label = { Text("As typed") })
            }
            follows?.let { Text("After ${it.title}", style = MaterialTheme.typography.bodySmall) }
            panel?.invoke()
            SuggestionChips(offers, breakDown, { breakDown = it }) { offer ->
                when (offer.field) {
                    Field.LIST -> listName = offer.value
                    Field.PLACE -> details = details.copy(location = offer.value)
                    Field.HOURS -> hours = offer.value
                    Field.DUE -> pickedDeadline = LocalDateTime.parse(offer.value)
                    Field.BREAKDOWN -> Unit
                }
            }

            FormCard {
                FieldRow("List") {
                    Pick(listName.ifBlank { "None" },
                        listOf("" to "None") + lists.map { it to it } + (NEW to "New list")) {
                        newList = it == NEW
                        listName = if (it == NEW) "" else it
                    }
                }
                if (newList) OutlinedTextField(listName, { listName = it }, label = { Text("New list") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                FieldRow("I need") {
                    TextButton(onClick = { pickingDuration = true }) {
                        Text(durationWords((minutes?.takeIf { it > 0 } ?: (learned.millis / 60_000)) * 60_000))
                    }
                    spark?.let { AskTotal(it) }
                }
                learned.why?.takeIf { pickedMinutes == null && read?.minutes == null }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                FieldRow("Due by") {
                    val due = deadline
                    DateButton(due?.toLocalDate(), "No deadline") {
                        pickedDeadline = it.atTime(due?.toLocalTime() ?: LocalTime.of(17, 0))
                        deadlineCleared = false
                    }
                    if (due != null) {
                        TimeButton(due.toLocalTime()) { pickedDeadline = due.toLocalDate().atTime(it) }
                        IconButton(onClick = { pickedDeadline = null; deadlineCleared = true }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear deadline")
                        }
                    }
                }
                FieldRow("Priority") {
                    val names = listOf(0 to "Normal", 1 to "High", 2 to "ASAP")
                    Pick(names.first { it.first == priority.coerceIn(0, 2) }.second, names) { pickedPriority = it }
                }
            }
            TextButton(onClick = { more = !more }) { Text(if (more) "Fewer options" else "More options") }

            if (more) {
            FormCard {
                FieldRow("during") { HourChips(sets, hours, { hours = it }) }
                FieldRow("Can be started") {
                    DateButton(opens?.toLocalDate(), "now") {
                        from = it.atTime(opens?.toLocalTime() ?: LocalTime.MIDNIGHT)
                        fromCleared = false
                    }
                    if (opens != null) {
                        TimeButton(opens.toLocalTime()) { from = opens.toLocalDate().atTime(it) }
                        IconButton(onClick = { from = null; fromCleared = true }) {
                            Icon(Icons.Default.Close, contentDescription = "Start now")
                        }
                    }
                }
                OutlinedTextField(kind, { typedKind = it }, label = { Text("Kind") }, singleLine = true,
                    supportingText = guess?.let { { Text(it.why) } }, modifier = Modifier.fillMaxWidth())
                partsLabel(kind, past)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }

            FormCard {
                RepeatFields(repeat, deadline != null) { pickedRepeat = it; repeatPicked = true }
                if (repeat != null) {
                    FilterChip(selected = dropIfMissed, onClick = { dropIfMissed = !dropIfMissed },
                        label = { Text("Drop if missed") })
                }
            }

            FormCard {
                Row(Modifier.fillMaxWidth().toggleable(value = block != 0L, role = Role.Switch) {
                    block = if (it) 15L else 0L
                    blockPicked = true
                }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Splittable", Modifier.weight(1f))
                    Switch(checked = block != 0L, onCheckedChange = null)
                }
                if (block != 0L) FieldRow("Min duration") {
                    Pick(durationWords(block * 60_000), BLOCK_PRESETS.map { it to durationWords(it * 60_000) }) {
                        block = it
                        blockPicked = true
                    }
                }
            }

            FormCard {
                listOf("Buffer before" to true, "Buffer after" to false).forEach { (label, before) ->
                    val value = if (before) buffered.bufferBeforeMinutes else buffered.bufferAfterMinutes
                    fun words(m: Int) = if (m == 0) "None" else durationWords(m * 60_000L)
                    FieldRow(label) {
                        Pick(words(value), listOf(0, 5, 15, 30, 60).map { it to words(it) }) {
                            if (before) pickedBefore = it else pickedAfter = it
                            details = if (before) details.copy(bufferBeforeMinutes = it) else details.copy(bufferAfterMinutes = it)
                        }
                    }
                }
                FieldRow("Colour") {
                    Pick(TASK_COLOURS.firstOrNull { it.second.equals(details.colour, ignoreCase = true) }?.first
                        ?: details.colour ?: "None",
                        listOf<Pair<String?, String>>(null to "None") + TASK_COLOURS.map { it.second to it.first }) {
                        details = details.copy(colour = it)
                    }
                }
                OutlinedTextField(details.location.orEmpty(), { details = details.copy(location = it) },
                    label = { Text("Location") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }

            }
            if (more || !task?.notes.isNullOrBlank()) FormCard {
                OutlinedTextField(details.notes.orEmpty(), { details = details.copy(notes = it) },
                    label = { Text("Notes") }, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    if (pickingDuration) {
        DurationDialog(minutes ?: (learned.millis / 60_000), { pickingDuration = false }) {
            pickedMinutes = it
            pickingDuration = false
        }
    }
}

private const val NEW = "\u0001new"

@Composable
private fun FormCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}

@Composable
internal fun FieldRow(label: String, value: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        value()
    }
}

/** A value that opens its choices. */
@Composable
internal fun <T> Pick(shown: String, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text(shown) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onPick(value) })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateButton(value: LocalDate?, empty: String, onPick: (LocalDate) -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(value?.format(DateTimeFormatter.ofPattern("EEE MMM d")) ?: empty) }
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

/** Typed rather than dialled, for a keyboard. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeButton(value: LocalTime, onPick: (LocalTime) -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(value.format(DateTimeFormatter.ofPattern("h:mm a"))) }
    if (open) {
        val state = rememberTimePickerState(value.hour, value.minute)
        AlertDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = { onPick(LocalTime.of(state.hour, state.minute)); open = false }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
            text = { TimeInput(state) },
        )
    }
}
