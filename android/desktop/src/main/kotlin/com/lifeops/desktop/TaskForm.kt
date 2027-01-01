package com.lifeops.desktop

import com.lifeops.briefing.ui.AskTotal
import com.lifeops.briefing.ui.BLOCK_PRESETS
import com.lifeops.briefing.ui.DurationDialog
import com.lifeops.briefing.ui.HourChips
import com.lifeops.briefing.ui.NextStart
import com.lifeops.briefing.ui.Opens
import com.lifeops.briefing.ui.PRIORITIES
import com.lifeops.briefing.ui.PanelMenu
import com.lifeops.briefing.ui.REPEAT_PRESETS
import com.lifeops.briefing.ui.StatusPill
import com.lifeops.briefing.ui.SwitchRow
import com.lifeops.briefing.ui.autoIgnore
import com.lifeops.briefing.ui.canWaitForTheDay
import com.lifeops.briefing.ui.defaultRepeatDue
import com.lifeops.briefing.ui.fallbackSpan
import com.lifeops.briefing.ui.fixedMinutes
import com.lifeops.briefing.ui.habitOpens
import com.lifeops.briefing.ui.isAutoScheduled
import com.lifeops.briefing.ui.nextStart
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.calendar.pins
import com.lifeops.briefing.scheduling.TimeSpan
import androidx.compose.material3.Checkbox
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.produceState
import java.time.Duration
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    /** Where the calendar has a task now, for turning auto-schedule off. */
    scheduled: (String) -> List<TimeSpan> = { emptyList() },
    onSave: (TaskFormResult) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    fun local(at: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), zone)
    var problem by remember { mutableStateOf<String?>(null) }
    // A repeating task opens with its repeat in view.
    var more by remember { mutableStateOf(task?.recurrenceJson != null) }
    var autoPicked by remember { mutableStateOf<Boolean?>(null) }
    // Null leaves the task's locked times.
    var fixedPins by remember { mutableStateOf<String?>(null) }
    var ignorePicked by remember { mutableStateOf<Boolean?>(null) }
    var startPicked by remember { mutableStateOf<NextStart?>(null) }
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
    var pickedPriority by remember { mutableStateOf(task?.priority?.coerceIn(-1, 2)) }
    var pickedRepeat by remember { mutableStateOf(Recurrence.parse(task?.recurrenceJson)) }
    var repeatPicked by remember { mutableStateOf(false) }
    // Shown only while it is still ahead.
    val shownFrom = remember {
        task?.earliestStartEpochMillis?.takeIf { it > System.currentTimeMillis() }?.let { dueText(it) }.orEmpty()
    }
    var from by remember { mutableStateOf(task?.earliestStartEpochMillis?.takeIf { shownFrom.isNotEmpty() }?.let(::local)) }
    var listName by remember { mutableStateOf(task?.listName.orEmpty()) }
    // The stored form, so that several sets keep apart.
    var hours by remember { mutableStateOf(task?.hoursSpec.orEmpty()) }
    var block by remember {
        mutableStateOf(if (task?.wholeBlock == true) 0L else (task?.minimumBlockMillis ?: (15 * 60_000L)) / 60_000)
    }
    var blockPicked by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(task?.details ?: TaskDetails()) }

    // A new task's line is read; a picked field wins over it.
    val found = if (task == null) parseQuickAdd(title, LocalDateTime.now()).takeIf { it.understoodSomething } else null
    val read = found.takeUnless { asTyped }
    val guess = if (typedKind == null) suggestKind(read?.title ?: title, past) else null
    val kind = typedKind ?: guess?.kind.orEmpty()
    val learned = learnedEstimate(kind, past)
    val minutes = pickedMinutes ?: read?.minutes
    val priority = pickedPriority ?: read?.priority ?: 0
    val readRepeat = read?.repeat?.toJson(read.deadline)
    val repeat = if (repeatPicked) pickedRepeat else pickedRepeat ?: Recurrence.parse(readRepeat)
    val wasAuto = remember(task?.pinnedBlocksJson) { task?.let(::isAutoScheduled) ?: true }
    val auto = autoPicked ?: wasAuto
    // A task that already repeats without a due date may stay that way.
    val needsDue = auto && repeat != null && !(task?.recurrenceJson != null && task.deadlineEpochMillis == null)
    val deadline = pickedDeadline ?: read?.deadline.takeUnless { deadlineCleared }
        ?: if (needsDue && !deadlineCleared) defaultRepeatDue(LocalDate.now()) else null
    val storedRule = Recurrence.parse(task?.recurrenceJson)
    val storedDue = task?.deadlineEpochMillis?.let(::local)
    val storedStart = nextStart(storedRule, storedDue)
    val habitStart = repeat?.afterDone == true && (startPicked ?: storedStart) == NextStart.NOT_BEFORE && deadline != null
    val ignored = autoIgnore(ignorePicked, repeat, storedRule, task?.dropIfMissed ?: false)
    val spans = pins(fixedPins ?: task?.pinnedBlocksJson ?: "[]", task?.completed == true)
    // The planner runs off the UI thread.
    val planned by produceState(emptyList<TimeSpan>(), task?.id) {
        value = withContext(Dispatchers.IO) { runCatching { task?.let { scheduled(it.id) } }.getOrNull().orEmpty() }
    }

    fun result(): TaskFormResult {
        // Null leaves the locked times.
        val lockTo = when {
            !auto -> fixedPins
            !wasAuto -> "[]"
            else -> null
        }
        val count = if (!auto && lockTo != null) fixedMinutes(task?.spentDurationMillis ?: 0, spans)
            else minutes?.takeIf { it in 1..525_600 }
        // Blank is "now", which drops how early the repeat opens.
        val fromText = when (val opens = habitOpens(repeat, deadline, startPicked, storedStart, storedDue)) {
            Opens.Keep -> from?.let(::dueInput).orEmpty()
            Opens.Now -> ""
            is Opens.At -> dueInput(opens.time)
        }
        val unchanged = when (habitOpens(repeat, deadline, startPicked, storedStart, storedDue)) {
            Opens.Keep -> task != null && fromText == shownFrom
            Opens.Now -> false
            is Opens.At -> false
        }
        val extras = TaskExtras(
            hours = hours,
            // An unusual length from elsewhere is left unless one is picked.
            wholeBlock = (block == 0L).takeIf { blockPicked },
            minimumBlockMillis = ((if (block == 0L) 15 else block) * 60_000).takeIf { blockPicked },
            dropIfMissed = ignored,
            pins = lockTo,
            repeat = if (repeatPicked) pickedRepeat?.toJson().orEmpty() else null,
            details = details,
        )
        return TaskFormResult(
            read?.title ?: title, count, deadline?.let(::dueInput).orEmpty(), priority, kind, readRepeat,
            fromText.takeIf { !unchanged && !(task == null && it.isEmpty()) }, listName, extras,
        )
    }

    // The fields as the form opened, before anything was touched.
    val opened = remember { task?.let { result() } }

    fun save(action: FormAction? = null) {
        if (title.isBlank()) return
        problem = when {
            auto && minutes != null && minutes !in 1..525_600 -> "Check the minutes."
            needsDue && deadline == null -> "A repeating task needs a due date."
            runCatching { sets.spec(hours) }.isFailure -> "Check the hours."
            else -> null
        }
        if (problem != null) return
        val saved = result()
        onSave(saved.copy(extras = saved.extras.copy(opened = opened, action = action)))
    }

    /** The menu acts on the task as it is stored, not on what is half typed. */
    fun menu(action: FormAction) {
        opened?.let { onSave(it.copy(extras = it.extras.copy(opened = it, action = action))) }
    }

    fun toggleAuto(on: Boolean) {
        autoPicked = on
        if (!on && wasAuto && fixedPins == null) {
            val length = minutes?.takeIf { it in 1..525_600 } ?: (learned.millis / 60_000)
            fixedPins = encodePins(planned.ifEmpty { listOf(fallbackSpan(LocalDateTime.now(), length, zone)) })
        }
    }


    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close") }
            if (task != null) StatusPill(when {
                task.completed -> "Completed"
                !auto -> "Fixed time"
                else -> planned.firstOrNull()?.let {
                    "Scheduled " + DateTimeFormatter.ofPattern("EEE h:mm a").format(it.start.atZone(zone))
                } ?: "Not scheduled"
            })
            Spacer(Modifier.weight(1f))
            if (task != null) PanelMenu(
                autoIgnore = ignored.takeIf { repeat != null || task.dropIfMissed },
                onAutoIgnore = { ignorePicked = it },
                onDuplicate = { menu(FormAction.DUPLICATE) },
                onDelete = { menu(FormAction.DELETE) },
            )
            Button(enabled = title.isNotBlank(), onClick = { save() }) { Text(if (task == null) "Add" else "Save") }
        }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
            if (task != null) Checkbox(task.completed, onCheckedChange = { done ->
                save(if (done) FormAction.COMPLETE else FormAction.REOPEN)
            }, modifier = Modifier.semantics { contentDescription = "Done" })
            TextField(title, { title = it }, placeholder = { Text("Add title", style = MaterialTheme.typography.headlineSmall) },
                textStyle = MaterialTheme.typography.headlineSmall, singleLine = true,
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }), modifier = Modifier.weight(1f))
            }
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (found != null) {
                read?.let {
                    Text(it.title, style = MaterialTheme.typography.titleSmall)
                    // What Add will save, picked fields included.
                    val saved = it.copy(minutes = minutes, deadline = deadline, priority = priority.takeIf { value -> value > 0 })
                    Text(saved.summary(), style = MaterialTheme.typography.bodySmall)
                }
                FilterChip(selected = asTyped, onClick = { asTyped = !asTyped }, label = { Text("As typed") })
            }
            panel?.invoke()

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
            }

            FormCard {
                SwitchRow("Auto-schedule", auto, ::toggleAuto)
                if (!auto && spans.isNotEmpty()) {
                    val start = LocalDateTime.ofInstant(spans.first().start, zone)
                    val end = LocalDateTime.ofInstant(spans.last().end, zone)
                    fun fix(from: LocalDateTime, to: LocalDateTime) {
                        if (to <= from) {
                            problem = "The end must be after the start."
                            return
                        }
                        problem = null
                        fixedPins = encodePins(listOf(TimeSpan(from.atZone(zone).toInstant(), to.atZone(zone).toInstant())))
                    }
                    // A new start keeps the length.
                    fun move(to: LocalDateTime) = fix(to, to.plus(Duration.between(start, end)))
                    FieldRow("Starts") {
                        DateButton(start.toLocalDate(), "Date") { move(it.atTime(start.toLocalTime())) }
                        TimeButton(start.toLocalTime()) { move(start.toLocalDate().atTime(it)) }
                    }
                    FieldRow("Ends") {
                        DateButton(end.toLocalDate(), "Date") { fix(start, it.atTime(end.toLocalTime())) }
                        TimeButton(end.toLocalTime()) { fix(start, end.toLocalDate().atTime(it)) }
                    }
                }
            }

            FormCard {
                if (auto) {
                FieldRow("I need") {
                    TextButton(onClick = { pickingDuration = true }) {
                        Text(durationWords((minutes?.takeIf { it > 0 } ?: (learned.millis / 60_000)) * 60_000))
                    }
                    spark?.let { AskTotal(it) }
                }
                learned.why?.takeIf { pickedMinutes == null }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                FieldRow("during") { HourChips(sets, hours, { hours = it }) }
                }
                FieldRow("Priority") {
                    Pick(PRIORITIES.first { it.first == priority.coerceIn(-1, 2) }.second, PRIORITIES) { pickedPriority = it }
                }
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
                TextButton(onClick = { more = !more }) {
                    Text((if (more) "Fewer options" else "More options") +
                        (repeat?.let { r -> REPEAT_PRESETS.firstOrNull { it.first == r.unit to r.weekdays }?.second }
                            ?.takeIf { !more }?.let { " \u00B7 $it" } ?: ""))
                }
            }

            if (more) {
            FormCard {
                FieldRow("Can be started") {
                    val opens = if (habitStart) deadline?.toLocalDate()?.atStartOfDay() else from
                    DateButton(opens?.toLocalDate(), "Now") {
                        from = it.atTime(opens?.toLocalTime() ?: LocalTime.MIDNIGHT)
                        startPicked = NextStart.OTHER
                    }
                    if (opens != null) {
                        TimeButton(opens.toLocalTime()) {
                            from = opens.toLocalDate().atTime(it)
                            startPicked = NextStart.OTHER
                        }
                        IconButton(onClick = { from = null; startPicked = NextStart.OTHER }) {
                            Icon(Icons.Default.Close, contentDescription = "Start now")
                        }
                    }
                }
            }

            FormCard {
                RepeatFields(repeat, deadline != null, startPicked ?: storedStart,
                    offerNotBefore = deadline?.let(::canWaitForTheDay) == true,
                    onStart = {
                        pickedRepeat = repeat?.copy(leadMinutes = null)
                        repeatPicked = true
                        startPicked = it
                        if (it == NextStart.NEXT_DAY) from = null
                    }) { pickedRepeat = it; repeatPicked = true }
                if (repeat != null) SwitchRow("Auto-ignore", ignored) { ignorePicked = it }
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
                    val value = if (before) details.bufferBeforeMinutes else details.bufferAfterMinutes
                    fun words(m: Int) = if (m == 0) "None" else durationWords(m * 60_000L)
                    FieldRow(label) {
                        Pick(words(value), listOf(0, 5, 15, 30, 60).map { it to words(it) }) {
                            details = if (before) details.copy(bufferBeforeMinutes = it) else details.copy(bufferAfterMinutes = it)
                        }
                    }
                }
            }

            FormCard {
                OutlinedTextField(kind, { typedKind = it }, label = { Text("Kind") }, singleLine = true,
                    supportingText = guess?.let { { Text(it.why) } }, modifier = Modifier.fillMaxWidth())
                partsLabel(kind, past)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            }

            FormCard {
                FieldRow("Colour") {
                    Pick(TASK_COLOURS.firstOrNull { it.second.equals(details.colour, ignoreCase = true) }?.first
                        ?: details.colour ?: "None",
                        listOf<Pair<String?, String>>(null to "None") + TASK_COLOURS.map { it.second to it.first }) {
                        details = details.copy(colour = it)
                    }
                }
            }

            FormCard {
                OutlinedTextField(details.notes.orEmpty(), { details = details.copy(notes = it) },
                    label = { Text("Notes") }, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(details.location.orEmpty(), { details = details.copy(location = it) },
                    label = { Text("Location") }, singleLine = true, modifier = Modifier.fillMaxWidth())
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
