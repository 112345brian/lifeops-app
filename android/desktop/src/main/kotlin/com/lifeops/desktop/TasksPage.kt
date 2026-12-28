package com.lifeops.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import com.lifeops.briefing.toPastTask
import com.lifeops.briefing.ui.TaskDetailsSummary
import com.lifeops.briefing.ui.TaskBreakdown
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.availability.isAvailable
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.availability.waitingWords
import com.lifeops.briefing.availability.withDependencies
import com.lifeops.briefing.ui.WaitsFor
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.ui.HoursChoice
import com.lifeops.briefing.scheduling.isLingering
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.sync.SyncTask
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.ui.SwipeRow
import java.time.Duration
import java.time.Instant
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
    /** A task to show straight away. */
    open: String? = null,
) {
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    var openId by remember { mutableStateOf(open) }
    var deleting by remember { mutableStateOf<SyncTask?>(null) }
    var options by remember { mutableStateOf(false) }
    var showUpcoming by remember { mutableStateOf(false) }
    var showDone by remember { mutableStateOf(false) }
    var list by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<Pair<SyncTask, Boolean>?>(null) }
    val zone = ZoneId.systemDefault()
    // Work not yet available or waiting is listed apart, but a deadline it cannot meet is still counted.
    val waiting = waitingOn(tasks)
    val (available, upcoming) = tasks.partition { it.completed || it.isAvailable(now.toEpochMilli(), waiting) }
    val verdicts = syncFits(tasks, hours, now, zone, busy)
    val lists = tasks.mapNotNull { it.listName }.distinct().sorted()
    val inList = list?.takeIf { it in lists }
    val past = tasks.map { it.toPastTask() }

    @Composable
    fun row(task: SyncTask, later: Boolean = false) = key(task.id) {
        val fit = verdicts[task.id]
        val due = task.deadlineEpochMillis?.let(Instant::ofEpochMilli)
        val late = !task.completed && (fit?.short == true || due?.isBefore(now) == true)
        val opens = task.earliestStartEpochMillis.takeIf { later && it > now.toEpochMilli() }
        val drop = breakdowns?.let { attachmentDrop(task.id, it) } ?: Modifier
        // Work that cannot be started yet cannot be finished either.
        val finish: (() -> Unit)? = if (task.completed || later) null else ({ commands?.setCompleted(task.id, true) })
        SwipeRow(drop, onDone = finish) {
            TaskRow(
                title = task.title,
                done = task.completed,
                due = due?.let { "Due " + shortStamp(it, zone) },
                late = late,
                rest = listOfNotNull(
                    durationWords(task.remainingDurationMillis).takeIf { !task.completed },
                    task.listName.takeIf { inList == null },
                    opens?.let { "Opens " + shortStamp(Instant.ofEpochMilli(it), zone) },
                    waiting[task.id]?.takeIf { later }?.let { ids -> waitingWords(ids) { id -> tasks.find { it.id == id }?.title } },
                    "Timing".takeIf { task.id in timers },
                    "Lingering".takeIf { lingering(task, now) },
                ).joinToString(" · "),
                warning = fit?.takeIf { !task.completed && (it.short || it.tight) }?.let { fitLabel(it, task.id, tasks) },
                enabled = !later,
                onToggle = { commands?.setCompleted(task.id, !task.completed) },
                onOpen = { openId = task.id },
            )
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Tasks", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Box {
                    IconButton(onClick = { options = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Options") }
                    DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                        Text("Hours a day", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp))
                        listOf(1, 2, 3, 4, 6).forEach { count ->
                            val picked = hours.perDay == Duration.ofHours(count.toLong())
                            DropdownMenuItem(text = { Text("$count h") },
                                leadingIcon = { if (picked) Icon(Icons.Default.Check, contentDescription = "Picked") },
                                onClick = { options = false; onHoursPerDay(count) })
                        }
                    }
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
            if (lists.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = inList == null, onClick = { list = null }, label = { Text("All") })
                    lists.forEach { name ->
                        FilterChip(selected = inList == name, onClick = { list = name }, label = { Text(name) })
                    }
                }
            }
            val shown = available.sortedWith(syncTaskOrder(verdicts)).filter { inList == null || it.listName == inList }
            listOf(2 to "Do ASAP", 1 to "High priority", 0 to "Normal").forEach { (priority, heading) ->
                val group = shown.filter { !it.completed && it.priority.coerceIn(0, 2) == priority }
                if (group.isNotEmpty()) {
                    Text(heading, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                    HorizontalDivider()
                    group.forEach { row(it) }
                }
            }
            if (upcoming.isNotEmpty()) {
                TextButton(onClick = { showUpcoming = !showUpcoming }) { Text("Upcoming (${upcoming.size})") }
                if (showUpcoming) upcoming.sortedBy { it.earliestStartEpochMillis }.forEach { row(it, later = true) }
            }
            val finished = shown.filter { it.completed }
            if (finished.isNotEmpty()) {
                TextButton(onClick = { showDone = !showDone }) { Text("Completed (${finished.size})") }
                if (showDone) finished.forEach { row(it) }
            }
            // Room for the add button.
            Spacer(Modifier.height(88.dp))
        }
        FloatingActionButton(onClick = { adding = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
            Icon(Icons.Default.Add, contentDescription = "Add a task")
        }
    }

    tasks.find { it.id == openId }?.let { task ->
        Card(onDismiss = { openId = null }) {
            TaskPanel(
                task, tasks, commands, hours, now, verdicts[task.id], timers[task.id], asks[task.id], breakdowns,
                onClose = { openId = null },
                onSession = { running -> session = task to running },
                onEdit = { editing = task.id; openId = null },
                onDelete = { deleting = task; openId = null },
            )
        }
    }
    val edited = editing?.let { id -> tasks.find { it.id == id } }
    if (adding || edited != null) {
        val close = { adding = false; editing = null }
        Card(onDismiss = close) {
            TaskForm(edited, past, hours.sets, lists, onClose = close) { saved ->
                close()
                if (edited == null) {
                    commands?.add(saved.title, saved.minutes, saved.due, saved.priority, saved.kind, saved.recurrenceJson,
                        saved.availableFrom.orEmpty(), saved.listName, saved.extras)
                } else {
                    commands?.edit(edited.id, saved.title, saved.minutes, saved.due, saved.priority, saved.kind,
                        saved.availableFrom, saved.listName, saved.extras)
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
                        commands?.stopTimer(task.id, name, value?.takeIf { minutes != "$initial" })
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

/** A form or a task's actions, over the list. */
@Composable
private fun Card(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.width(560.dp).padding(vertical = 24.dp), shape = MaterialTheme.shapes.large) { content() }
    }
}

private fun lingering(task: SyncTask, now: Instant) =
    isLingering(task.deadlineEpochMillis, task.earliestStartEpochMillis, task.completed, now.toEpochMilli())

private fun fitLabel(fit: Fit, id: String, tasks: List<SyncTask>) =
    fit.label(id) { other -> tasks.find { it.id == other }?.title }

/** "Dec 17, 10 PM". */
private fun shortStamp(at: Instant, zone: ZoneId): String {
    val local = at.atZone(zone)
    return DateTimeFormatter.ofPattern(if (local.minute == 0) "MMM d, h a" else "MMM d, h:mm a").format(local)
}

/** One line of the list: a circle to finish it, then the title, when it is due and how long it takes. */
@Composable
private fun TaskRow(
    title: String, done: Boolean, due: String?, late: Boolean, rest: String, warning: String?,
    enabled: Boolean, onToggle: () -> Unit, onOpen: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).clickable(onClick = onOpen)
        .padding(vertical = 6.dp)) {
        Box(Modifier.size(44.dp).toggleable(value = done, enabled = enabled, role = Role.Checkbox) { onToggle() },
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(22.dp).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape),
                contentAlignment = Alignment.Center) {
                if (done) Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp))
            }
        }
        Column(Modifier.weight(1f).padding(top = 8.dp, start = 4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                due?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall,
                        color = if (late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (rest.isNotEmpty()) Text(rest, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            warning?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** Everything about one task and what can be done with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskPanel(
    task: SyncTask, tasks: List<SyncTask>, commands: TaskCommands?, hours: WorkHours, now: Instant,
    fit: Fit?, started: Long?, asked: String?, breakdowns: DesktopBreakdownHost?,
    onClose: () -> Unit,
    /** Opens "Part done" when true, else "Fix time". */
    onSession: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val stamp = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")
    val learning = remember(tasks) { Learning(tasks) }
    val waiting = waitingOn(tasks)
    val done = task.completed
    // Not yet available, or waiting for another task: it can be changed but not worked on.
    val later = !done && !task.isAvailable(now.toEpochMilli(), waiting)
    val opens = task.earliestStartEpochMillis.takeIf { it > now.toEpochMilli() }
    val drop = breakdowns?.let { attachmentDrop(task.id, it) } ?: Modifier
    Column(drop.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(task.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close") }
        }
        Text(if (done) "Done" else leftLabel(task.estimatedDurationMillis, task.spentDurationMillis, task.remainingDurationMillis),
            style = MaterialTheme.typography.bodySmall)
        if (lingering(task, now)) Text("Lingering", style = MaterialTheme.typography.bodySmall)
        if (shownMinutes(task.spentDurationMillis) > 0) {
            Text("${durationWords(task.spentDurationMillis)} spent", style = MaterialTheme.typography.bodySmall)
        }
        started?.let {
            Text("Timing since ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall)
        }
        if (later) {
            opens?.let { Text("Opens ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall) }
            waiting[task.id]?.let { ids ->
                Text(waitingWords(ids) { id -> tasks.find { it.id == id }?.title }, style = MaterialTheme.typography.bodySmall)
            }
        }
        listOfNotNull(task.listName, task.kind).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        TaskDetailsSummary(task.colour, task.location, task.notes)
        fit?.let {
            Text(fitLabel(it, task.id, tasks), style = MaterialTheme.typography.titleSmall,
                color = if (it.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
        TaskBreakdown(task, learning.plan(task),
            change = { commands?.change(task.id, it) },
            finish = { commands?.finishItem(task.id, it) })
        task.deadlineEpochMillis?.let {
            Text("Due ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall)
        }
        asked?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        HoursChoice(task.hoursSpec, hours.sets) { picked -> commands?.change(task.id) { it.copy(hoursSpec = picked) } }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (later) {
                if (opens != null) TextButton(onClick = {
                    commands?.edit(task.id, task.title, null, task.deadlineEpochMillis?.let { dueText(it) }.orEmpty(),
                        task.priority, task.kind.orEmpty(), "", task.listName.orEmpty())
                }) { Text("Available now") }
            } else {
                TextButton(onClick = { commands?.setCompleted(task.id, !done) }) {
                    Text(if (done) "Undo done" else "Mark done")
                }
                if (started != null) {
                    TextButton(onClick = { commands?.stopTimer(task.id, null, null) }) { Text("Stop") }
                    TextButton(onClick = { onSession(true) }) { Text("Part done") }
                } else if (!done) {
                    TextButton(onClick = { commands?.startTimer(task.id) }) { Text("Start") }
                }
                if (!done) TextButton(onClick = { commands?.logTime(task.id, 15) }) { Text("Log 15 min") }
                if (started == null && lastSession(task.spentJson) != null) {
                    TextButton(onClick = { onSession(false) }) { Text("Fix time") }
                }
            }
            TextButton(onClick = onEdit) { Text("Edit") }
            if (!done) WaitsFor(task, tasks) { ids -> commands?.change(task.id) { it.withDependencies(ids, tasks) } }
            TextButton(onClick = onDelete) { Text("Delete") }
        }
        if (!done && !later) {
            TextButton(onClick = { commands?.ask(task.id) }) { Text("Ask Claude") }
            breakdowns?.let { DesktopBreakdown(task.id, it) }
        }
    }
}
