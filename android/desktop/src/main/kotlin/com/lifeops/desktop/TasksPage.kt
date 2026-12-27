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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.leftLabel
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.shownMinutes
import com.lifeops.briefing.Learning
import com.lifeops.briefing.PastTask
import com.lifeops.briefing.toPastTask
import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.details
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.ui.TaskDetailsFields
import com.lifeops.briefing.ui.TaskDetailsSummary
import com.lifeops.briefing.ui.TaskBreakdown
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.learnedEstimate
import com.lifeops.briefing.partsLabel
import com.lifeops.briefing.suggestKind
import com.lifeops.briefing.availability.isAvailable
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.availability.waitingWords
import com.lifeops.briefing.availability.withDependencies
import com.lifeops.briefing.ui.WaitsFor
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.ui.HoursChoice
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
    /** Null [minutes]: not given, so learned. Blank [kind]: none. */
    fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String, recurrenceJson: String?,
        availableFrom: String, listName: String, extras: TaskExtras = TaskExtras())
    fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String,
        availableFrom: String?, listName: String, extras: TaskExtras = TaskExtras())
    fun setCompleted(id: String, completed: Boolean)
    fun delete(id: String)
    fun logTime(id: String, minutes: Long)
    fun startTimer(id: String)
    fun stopTimer(id: String, part: String?, minutes: Long?)
    fun fixLast(id: String, minutes: Long)
    fun change(id: String, edit: (SyncTask) -> SyncTask)
    fun finishItem(id: String, item: String)
    /** Ask Claude about one task, or the whole plan. */
    fun ask(id: String?)
}

/** Today's board with the shared tasks on it, as the phone shows them. */
fun withSharedTasks(
    next: NextTasksState, shared: List<SyncTask>, hours: WorkHours, now: Instant, busy: List<TimeSpan> = emptyList(),
): NextTasksState {
    val shown = next.tasks.map { it.id }.toSet()
    val waiting = waitingOn(shared)
    val local = shared.filter {
        it.remainingDurationMillis > 0 && it.isAvailable(now.toEpochMilli(), waiting) && it.id !in shown && it.sourceId !in shown
    }
        .sortedWith(syncTaskOrder(syncFits(shared, hours, now, ZoneId.systemDefault(), busy)))
        .map { NextTask(id = it.id, title = it.title, start = null) }
    return next.copy(tasks = next.tasks + local)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TasksPage(
    tasks: List<SyncTask>,
    commands: TaskCommands?,
    hours: WorkHours,
    onHoursPerDay: (Int) -> Unit,
    now: Instant,
    busy: List<TimeSpan> = emptyList(),
    /** Running timers, task id to start. */
    timers: Map<String, Long> = emptyMap(),
    /** What became of the last request about each task. */
    asks: Map<String?, String> = emptyMap(),
    /** Attachments and proposals; null where there is nothing to attach to. */
    breakdowns: DesktopBreakdownHost? = null,
) {
    var editing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<SyncTask?>(null) }
    val zone = ZoneId.systemDefault()
    val stamp = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")
    // Work not yet available or waiting is listed apart, but a deadline it cannot meet is still counted.
    val waiting = waitingOn(tasks)
    val (available, upcoming) = tasks.partition { it.completed || it.isAvailable(now.toEpochMilli(), waiting) }
    val verdicts = syncFits(tasks, hours, now, zone, busy)
    var showUpcoming by remember { mutableStateOf(false) }
    var list by remember { mutableStateOf<String?>(null) }
    val lists = tasks.mapNotNull { it.listName }.distinct().sorted()
    val inList = list?.takeIf { it in lists }
    val past = tasks.map { it.toPastTask() }
    val learning = remember(tasks) { Learning(tasks) }
    var session by remember { mutableStateOf<Pair<SyncTask, Boolean>?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TaskForm(null, "Add task", past, hours.sets) { title, minutes, due, priority, kind, repeat, from, name, extras ->
            commands?.add(title, minutes, due, priority, kind, repeat, from.orEmpty(), name, extras)
        }
        if (lists.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = inList == null, onClick = { list = null }, label = { Text("All") })
                lists.forEach { name ->
                    FilterChip(selected = inList == name, onClick = { list = name }, label = { Text(name) })
                }
            }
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
        available.filter { inList == null || it.listName == inList }.sortedWith(syncTaskOrder(verdicts)).forEach { task ->
            key(task.id) {
            val drop = breakdowns?.let { attachmentDrop(task.id, it) } ?: Modifier
            Surface(drop, color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    if (editing == task.id) {
                        TaskForm(task, "Save", past, hours.sets) { title, minutes, due, priority, kind, _, from, name, extras ->
                            commands?.edit(task.id, title, minutes, due, priority, kind, from, name, extras)
                            editing = null
                        }
                        TextButton(onClick = { editing = null }) { Text("Cancel") }
                    } else {
                        val done = task.remainingDurationMillis == 0L
                        Text(task.title, style = MaterialTheme.typography.titleMedium)
                        listOfNotNull(task.listName, task.kind).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                        TaskDetailsSummary(task.colour, task.location, task.notes)
                        Text(if (done) "Done" else leftLabel(task.estimatedDurationMillis, task.spentDurationMillis, task.remainingDurationMillis),
                            style = MaterialTheme.typography.bodySmall)
                        if (isLingering(task.deadlineEpochMillis, task.earliestStartEpochMillis, done, now.toEpochMilli())) {
                            Text("Lingering", style = MaterialTheme.typography.bodySmall)
                        }
                        if (shownMinutes(task.spentDurationMillis) > 0) {
                            Text("${durationWords(task.spentDurationMillis)} spent", style = MaterialTheme.typography.bodySmall)
                        }
                        val started = timers[task.id]
                        started?.let {
                            Text("Timing since ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall)
                        }
                        verdicts[task.id]?.let { fit ->
                            Text(fit.label(task.id) { id -> tasks.find { it.id == id }?.title }, style = MaterialTheme.typography.titleSmall,
                                color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                        TaskBreakdown(task, learning.plan(task),
                            change = { commands?.change(task.id, it) },
                            finish = { commands?.finishItem(task.id, it) })
                        task.deadlineEpochMillis?.let {
                            Text("Due ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall)
                        }
                        asks[task.id]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        HoursChoice(task.hoursSpec, hours.sets) { picked ->
                            commands?.change(task.id) { it.copy(hoursSpec = picked) }
                        }
                        if (!done) breakdowns?.let { DesktopBreakdown(task.id, it) }
                        FlowRow {
                            if (!done) TextButton(onClick = { commands?.ask(task.id) }) { Text("Ask Claude") }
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
                            if (!done) WaitsFor(task, tasks) { ids ->
                                commands?.change(task.id) { it.withDependencies(ids, tasks) }
                            }
                            TextButton(onClick = { deleting = task }) { Text("Delete") }
                        }
                    }
                }
            }
            }
        }
        if (upcoming.isNotEmpty()) {
            TextButton(onClick = { showUpcoming = !showUpcoming }) { Text("Upcoming (${upcoming.size})") }
            if (showUpcoming) {
                upcoming.sortedBy { it.earliestStartEpochMillis }.forEach { task ->
                    val opens = stamp.format(Instant.ofEpochMilli(task.earliestStartEpochMillis).atZone(zone))
                        .takeIf { task.earliestStartEpochMillis > now.toEpochMilli() }
                    val waits = waiting[task.id]?.let { ids -> waitingWords(ids) { id -> tasks.find { it.id == id }?.title } }
                    Text(listOfNotNull(task.title, opens, waits).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    verdicts[task.id]?.takeIf { it.short || it.tight }?.let { fit ->
                        Text(fit.label(task.id) { id -> tasks.find { it.id == id }?.title },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    }
                    Row {
                        if (opens != null) TextButton(onClick = { commands?.edit(task.id, task.title, null,
                            task.deadlineEpochMillis?.let { dueText(it) }.orEmpty(), task.priority, task.kind.orEmpty(),
                            "", task.listName.orEmpty()) }) { Text("Available now") }
                        WaitsFor(task, tasks) { ids -> commands?.change(task.id) { it.withDependencies(ids, tasks) } }
                        TextButton(onClick = { deleting = task }) { Text("Delete") }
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
private fun TaskForm(
    task: SyncTask?, button: String, past: List<PastTask>, sets: HourSets,
    /** After the repeat come "available from" (null: left alone), the list and the rest. */
    onSave: (String, Long?, String, Int, String, String?, String?, String, TaskExtras) -> Unit,
) {
    // The less used fields; open when editing.
    var more by remember { mutableStateOf(task != null) }
    var hours by remember { mutableStateOf(sets.label(task?.hoursSpec)) }
    var block by remember {
        mutableStateOf(if (task?.wholeBlock == true) 0L else (task?.minimumBlockMillis ?: (15 * 60_000L)) / 60_000)
    }
    var blockPicked by remember { mutableStateOf(false) }
    var dropIfMissed by remember { mutableStateOf(task?.dropIfMissed ?: false) }
    var pickedRepeat by remember { mutableStateOf(Recurrence.parse(task?.recurrenceJson)) }
    var repeatPicked by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(task?.details ?: TaskDetails()) }
    var listName by remember { mutableStateOf(task?.listName.orEmpty()) }
    val shownFrom = task?.earliestStartEpochMillis?.takeIf { it > System.currentTimeMillis() }?.let { dueText(it) }.orEmpty()
    var from by remember { mutableStateOf(shownFrom) }
    var title by remember { mutableStateOf(task?.title.orEmpty()) }
    // Blank and null mean not given.
    var minutes by remember {
        mutableStateOf(task?.takeIf { !it.estimateGuessed }?.let { "${it.estimatedDurationMillis / 60_000}" }.orEmpty())
    }
    var typedKind by remember { mutableStateOf(task?.let { it.kind.orEmpty() }) }
    var due by remember { mutableStateOf(task?.deadlineEpochMillis?.let { dueText(it) }.orEmpty()) }
    var pickedPriority by remember { mutableStateOf(task?.priority?.coerceIn(0, 2)) }
    var asTyped by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    // A new task's line is read; a filled field wins over it.
    val found = if (task == null) parseQuickAdd(title, LocalDateTime.now()).takeIf { it.understoodSomething } else null
    val read = found.takeUnless { asTyped }
    val priority = pickedPriority ?: read?.priority ?: 0
    val guess = if (typedKind == null) suggestKind(read?.title ?: title, past) else null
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(from, { from = it }, label = { Text("Available from") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(listName, { listName = it }, label = { Text("List") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        TextButton(onClick = { more = !more }) { Text(if (more) "Less" else "More") }
        if (more) {
            OutlinedTextField(hours, { hours = it }, label = { Text("Hours (set name or mon-fri 09:00-17:00)") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            ChipChoice("Shortest block", listOf(15L to "15 min", 30L to "30 min", 60L to "1 h", 0L to "All"), block) {
                block = it
                blockPicked = true
            }
            val shown = if (repeatPicked) pickedRepeat else
                pickedRepeat ?: read?.repeat?.let { Recurrence.parse(it.toJson(read.deadline)) }
            RepeatFields(shown, due.isNotBlank() || read?.deadline != null) { pickedRepeat = it; repeatPicked = true }
            if (shown != null) {
                FilterChip(selected = dropIfMissed, onClick = { dropIfMissed = !dropIfMissed },
                    label = { Text("Drop if missed") })
            }
            TaskDetailsFields(details) { details = it }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Normal", "High", "ASAP").forEachIndexed { value, label ->
                FilterChip(selected = priority == value, onClick = { pickedPriority = value }, label = { Text(label) })
            }
            Button(enabled = title.isNotBlank(), onClick = {
                val count = (if (minutes.isBlank()) read?.minutes else minutes.trim().toLongOrNull())
                    ?.takeIf { it in 1..525_600 }
                val date = due.ifBlank { read?.deadline?.let(::dueInput).orEmpty() }
                problem = when {
                    count == null && (minutes.isNotBlank() || read?.minutes != null) -> "Check the minutes."
                    runCatching { parseDue(date) }.isFailure -> "Check the due date."
                    runCatching { parseAvailable(from) }.isFailure -> "Check the available date."
                    runCatching { sets.spec(hours) }.isFailure -> "Check the hours."
                    else -> null
                }
                if (problem == null) {
                    val extras = TaskExtras(
                        hours = hours,
                        // An unusual length from elsewhere is left unless one is picked.
                        wholeBlock = (block == 0L).takeIf { blockPicked },
                        minimumBlockMillis = ((if (block == 0L) 15 else block) * 60_000).takeIf { blockPicked },
                        dropIfMissed = dropIfMissed,
                        repeat = if (repeatPicked) pickedRepeat?.toJson().orEmpty() else null,
                        details = details,
                    )
                    onSave(read?.title ?: title, count, date, priority, kind, read?.repeat?.toJson(read.deadline),
                        from.takeIf { task == null || it != shownFrom }, listName, extras)
                    if (task == null) {
                        title = ""; minutes = ""; typedKind = null; due = ""; pickedPriority = null; asTyped = false
                        from = ""
                        hours = ""; block = 15; blockPicked = false; dropIfMissed = false
                        pickedRepeat = null; repeatPicked = false; details = TaskDetails()
                    }
                }
            }) { Text(button) }
        }
        listOfNotNull(guess?.why, learned.why, partsLabel(kind, past)).forEach {
            Text(it, style = MaterialTheme.typography.bodySmall)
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
