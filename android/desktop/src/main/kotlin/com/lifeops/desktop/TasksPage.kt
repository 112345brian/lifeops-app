package com.lifeops.desktop

import com.lifeops.briefing.ui.TaskCostRow
import com.lifeops.briefing.progressLabel
import com.lifeops.briefing.progressOf
import com.lifeops.briefing.ui.computed
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.scheduling.syncLimits
import com.lifeops.briefing.ui.Planned
import com.lifeops.briefing.ui.SweepScreen
import com.lifeops.briefing.ui.Way
import com.lifeops.briefing.ui.WayDialog
import com.lifeops.briefing.ui.WaysOutButtons
import com.lifeops.briefing.ui.WeekLine
import com.lifeops.briefing.scheduling.sweepTasks
import com.lifeops.briefing.scheduling.Limit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.lifeops.briefing.ui.TaskBreakdown
import com.lifeops.briefing.ui.MoreMenu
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
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.lazy.items
import com.lifeops.briefing.ui.SearchField
import com.lifeops.briefing.ui.matchesSearch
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
import com.lifeops.briefing.ui.ProposeOrder
import com.lifeops.briefing.taste.choiceFrom
import com.lifeops.briefing.taste.Decided
import com.lifeops.briefing.taste.Choice
import com.lifeops.briefing.scheduling.reordered
import com.lifeops.briefing.ai.OrderProposal
import com.lifeops.briefing.ui.rememberMovableRows
import com.lifeops.briefing.ui.movableRows
import com.lifeops.briefing.ui.ListRow
import com.lifeops.briefing.scheduling.moveChanges
import com.lifeops.briefing.scheduling.listGroup
import com.lifeops.briefing.scheduling.inTaskOrder
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.PaddingValues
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
    /** Keeps what the user put ahead of what. */
    fun remember(made: List<Choice>)
    fun undoBreakdown(id: String)
    /** From the calendar: locked to [locked], or finding its own time when null. */
    fun addAt(title: String, minutes: Long, locked: TimeSpan?)
}

@Composable
fun TasksPage(
    tasks: List<SyncTask>,
    commands: TaskCommands?,
    hours: WorkHours,
    now: Instant,
    busy: List<TimeSpan> = emptyList(),
    /** Running timers, task id to start. */
    timers: Map<String, Long> = emptyMap(),
    /** Attachments and proposals; null where there is nothing to attach to. */
    breakdowns: DesktopBreakdownHost? = null,
    /** A task to show straight away. */
    open: String? = null,
    /** Opens the setting behind a "short" verdict. */
    onOpenLimit: (Limit) -> Unit = {},
    /** Asks the model for an order of the tasks as listed; null when none can be asked. */
    propose: ((List<SyncTask>) -> OrderProposal?)? = null,
    shortcuts: Shortcuts? = null,
) {
    var adding by remember { mutableStateOf(false) }
    // Null while not searching.
    var query by remember { mutableStateOf<String?>(null) }
    var searchFocus by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf(open) }
    /** The task a new one is being added after. */
    var after by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<SyncTask?>(null) }
    var showUpcoming by remember { mutableStateOf(false) }
    var showDone by remember { mutableStateOf(false) }
    var list by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<Pair<SyncTask, Boolean>?>(null) }
    var way by remember { mutableStateOf<Way?>(null) }
    var sweeping by remember { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    // Work not yet available or waiting is listed apart, but a deadline it cannot meet is still counted.
    val waiting = waitingOn(tasks)
    val (available, upcoming) = tasks.partition { it.completed || it.isAvailable(now.toEpochMilli(), waiting) }
    val verdicts by computed(tasks, hours, busy, now, initial = emptyMap()) { syncFits(tasks, hours, now, zone, busy) }
    val limits by computed(tasks, hours, busy, verdicts, initial = emptyMap()) {
        syncLimits(tasks, hours, now, zone, busy, verdicts)
    }
    val lists = tasks.mapNotNull { it.listName }.distinct().sorted()
    val inList = list?.takeIf { it in lists }
    val past = tasks.map { it.toPastTask() }

    @Composable
    fun row(task: SyncTask, later: Boolean = false, handle: Modifier = Modifier) = key(task.id) {
        val fit = verdicts[task.id]
        val due = task.deadlineEpochMillis?.let(Instant::ofEpochMilli)
        val late = !task.completed && (fit?.short == true || due?.isBefore(now) == true)
        val opens = task.earliestStartEpochMillis.takeIf { later && it > now.toEpochMilli() }
        val drop = breakdowns?.let { attachmentDrop(task.id, it) } ?: Modifier
        // Work that cannot be started yet cannot be finished either.
        val finish: (() -> Unit)? = if (task.completed || later) null else ({ commands?.setCompleted(task.id, true) })
        SwipeRow(handle.then(drop), onDone = finish) {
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
                ways = fit?.takeIf { !task.completed && it.short }?.let { {
                    WaysOutButtons(task.id, limits[task.id], onWay = { way = it }, onBreakDown = { editing = task.id })
                } },
                enabled = !later,
                onToggle = { commands?.setCompleted(task.id, !task.completed) },
                onOpen = { editing = task.id },
            )
        }
    }

    val (open, done) = inTaskOrder(tasks, verdicts).filter { task -> available.any { it.id == task.id } }
        .partition { !it.completed }
    fun here(task: SyncTask) = inList == null || task.listName == inList
    val headings = listOf(2 to "Do ASAP", 1 to "High priority", 0 to "Normal")
    // Every open task, headed by priority, whatever list is shown: moves are worked out over all.
    val listed = headings.flatMap { (group, _) -> open.filter { listGroup(it.priority) == group } }
    val rows = headings.flatMap { (group, title) ->
        val under = listed.filter { listGroup(it.priority) == group && here(it) }
        if (under.isEmpty()) emptyList()
        else listOf(ListRow.Heading(group, title)) + under.map { ListRow.Open(it.id) }
    }
    val finished = done.filter(::here)
    val listState = rememberLazyListState()
    val movable = rememberMovableRows(rows, listState) { drop ->
        moveChanges(listed, drop.moved, drop.above, drop.below, drop.group)
            .forEach { (id, edit) -> commands?.change(id, edit) }
        choiceFrom(Decided.MOVED, drop.moved, listed, reordered(listed.map { it.id }, drop.moved, drop.above, drop.below),
            System.currentTimeMillis())?.let { commands?.remember(listOf(it)) }
    }

    LaunchedEffect(shortcuts?.newWanted) {
        if (shortcuts?.newWanted == true) {
            shortcuts.newWanted = false
            if (editing == null) adding = true
        }
    }
    LaunchedEffect(shortcuts?.searchWanted) {
        if (shortcuts?.searchWanted == true) {
            shortcuts.searchWanted = false
            query = query.orEmpty()
            searchFocus++
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), listState,
            // Room for the add button.
            contentPadding = PaddingValues(bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item("summary") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Tasks", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    if (query == null && sweepTasks(tasks, verdicts, now).isNotEmpty()) TextButton(onClick = { sweeping = true }) { Text("Sweep") }
                    val searched = query
                    if (searched == null) IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Search, contentDescription = "Search")
                    } else SearchField(searched, { query = it }, { query = null }, Modifier.width(320.dp), searchFocus)
                }
                if (query == null) {
                    WeekLine(Planned(tasks, hours, now, zone, busy), verdicts)
                    if (verdicts.isNotEmpty()) {
                        val short = verdicts.values.count { it.short }
                        Text(
                            if (short == 0) "Everything with a deadline fits." else "Not enough time for $short of ${verdicts.size}.",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (short == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                        )
                    }
                    if (tasks.isEmpty()) Text("No tasks yet.")
                    if (propose != null) ProposeOrder(listed, ask = propose, decide = { offered, accepted ->
                        if (accepted) offered.changes.forEach { (id, edit) -> commands?.change(id, edit) }
                        commands?.remember(offered.choices(accepted))
                    })
                    if (lists.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = inList == null, onClick = { list = null }, label = { Text("All") })
                            lists.forEach { name ->
                                FilterChip(selected = inList == name, onClick = { list = name }, label = { Text(name) })
                            }
                        }
                    }
                }
            } }
            val searched = query
            if (searched != null) {
                // Everything, whatever list is shown or when it opens: open ones first, then finished.
                val (unfinished, completed) = inTaskOrder(tasks, verdicts)
                    .filter { matchesSearch(searched, it.title, it.listName, it.notes) }
                    .partition { !it.completed }
                val later = upcoming.mapTo(mutableSetOf()) { it.id }
                items(unfinished, key = { it.id }) { row(it, later = it.id in later) }
                if (completed.isNotEmpty()) item("foundDone") {
                    Text("Completed", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                }
                items(completed, key = { it.id }) { row(it) }
                return@LazyColumn
            }
            movableRows(movable, heading = { heading ->
                Column {
                    Text(heading.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                    HorizontalDivider()
                }
            }) { id, handle -> listed.find { it.id == id }?.let { row(it, handle = handle) } }
            if (upcoming.isNotEmpty()) item("upcoming") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { showUpcoming = !showUpcoming }) { Text("Upcoming (${upcoming.size})") }
                if (showUpcoming) upcoming.sortedBy { it.earliestStartEpochMillis }.forEach { row(it, later = true) }
            } }
            if (finished.isNotEmpty()) item("completed") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { showDone = !showDone }) { Text("Completed (${finished.size})") }
                if (showDone) finished.forEach { row(it) }
            } }
        }
        FloatingActionButton(onClick = { adding = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
            Icon(Icons.Default.Add, contentDescription = "Add a task")
        }
    }

    val planned = Planned(tasks, hours, now, zone, busy)
    if (sweeping) SweepScreen(planned, verdicts, onWay = { way = it }, onClose = { sweeping = false })
    // After the sweep, so that it opens over it.
    way?.let { shownWay ->
        WayDialog(shownWay, planned, onClose = { way = null },
            onDeadline = { id, deadline -> commands?.change(id) { it.copy(deadlineEpochMillis = deadline) } },
            onDrop = { commands?.delete(it) },
            onOpenLimit = { sweeping = false; onOpenLimit(it) })
    }

    val edited = editing?.let { id -> tasks.find { it.id == id } }
    if (adding || edited != null) {
        val close = { adding = false; editing = null; after = null }
        Card(onDismiss = close) {
            // Files dropped anywhere on a task's screen are attached to it.
            val drop = edited?.let { task -> breakdowns?.let { attachmentDrop(task.id, it) } } ?: Modifier
            val panel: (@Composable () -> Unit)? = edited?.let { task -> @Composable {
                TaskPanel(
                    task, tasks, commands, now, verdicts[task.id], timers[task.id], breakdowns,
                    onSession = { running -> session = task to running },
                    onDelete = { deleting = task },
                    onAddNext = { after = task.id; editing = null; adding = true },
                )
            } }
            Box(drop) {
                val spark = edited?.takeIf { !it.completed }?.let { task -> breakdowns?.let { host -> { host.actions(task.id).askTotal() } } }
                // Keyed, so a form opened from a task does not keep that task's fields.
                key(edited?.id, after) { TaskForm(edited, past, hours.sets, lists, onClose = close, panel = panel, spark = spark,
                    canBreakDown = breakdowns != null, follows = tasks.find { it.id == after }) { saved ->
                    close()
                    if (edited == null) {
                        commands?.add(saved.title, saved.minutes, saved.due, saved.priority, saved.kind, saved.recurrenceJson,
                            saved.availableFrom.orEmpty(), saved.listName, saved.extras)
                    } else {
                        commands?.edit(edited.id, saved.title, saved.minutes, saved.due, saved.priority, saved.kind,
                            saved.availableFrom, saved.listName, saved.extras)
                    }
                } }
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
            confirmButton = { TextButton(onClick = { commands?.delete(task.id); deleting = null; editing = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep") } },
        )
    }
}

/** A task's form, over the list. */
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
    enabled: Boolean, onToggle: () -> Unit, onOpen: () -> Unit, ways: (@Composable () -> Unit)? = null,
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
            ways?.invoke()
        }
    }
}

/** Where a task stands and what can be done with it: the verdict, Done, Start and the steps. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskPanel(
    task: SyncTask, tasks: List<SyncTask>, commands: TaskCommands?, now: Instant,
    fit: Fit?, started: Long?, breakdowns: DesktopBreakdownHost?,
    /** Opens "Part done" when true, else "Fix time". */
    onSession: (Boolean) -> Unit,
    onDelete: () -> Unit,
    /** Adds a task that waits for this one. */
    onAddNext: () -> Unit = {},
    /** Ways to fix a task that does not fit, under its verdict. */
    waysOut: @Composable () -> Unit = {},
) {
    val zone = ZoneId.systemDefault()
    val stamp = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")
    val learning = remember(tasks) { Learning(tasks) }
    val waiting = waitingOn(tasks)
    val done = task.completed
    // Not yet available, or waiting for another task: it can be changed but not worked on.
    val later = !done && !task.isAvailable(now.toEpochMilli(), waiting)
    val opens = task.earliestStartEpochMillis.takeIf { it > now.toEpochMilli() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        fit?.let {
            Text(fitLabel(it, task.id, tasks), style = MaterialTheme.typography.titleMedium,
                color = if (it.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
        waysOut()
        Text(if (done) "Done" else leftLabel(task.estimatedDurationMillis, task.spentDurationMillis, task.remainingDurationMillis),
            style = MaterialTheme.typography.bodySmall)
        if (lingering(task, now)) Text("Lingering", style = MaterialTheme.typography.bodySmall)
        progressOf(task).let { (worked, total) ->
            if (shownMinutes(worked) > 0) Text(progressLabel(worked, total), style = MaterialTheme.typography.bodySmall)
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
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (later) {
                if (opens != null) OutlinedButton(onClick = {
                    commands?.edit(task.id, task.title, null, task.deadlineEpochMillis?.let { dueText(it) }.orEmpty(),
                        task.priority, task.kind.orEmpty(), "", task.listName.orEmpty())
                }) { Text("Available now") }
            } else {
                Button(onClick = { commands?.setCompleted(task.id, !done) }) { Text(if (done) "Undo done" else "Done") }
                if (started != null) {
                    OutlinedButton(onClick = { commands?.stopTimer(task.id, null, null) }) { Text("Stop") }
                    OutlinedButton(onClick = { onSession(true) }) { Text("Part done") }
                } else if (!done) {
                    OutlinedButton(onClick = { commands?.startTimer(task.id) }) { Text("Start") }
                }
            }
            MoreMenu(listOfNotNull(
                ("Log 15 min" to { commands?.logTime(task.id, 15); Unit }).takeIf { !later && !done },
                ("Fix time" to { onSession(false) }).takeIf { !later && started == null && lastSession(task.spentJson) != null },
                "Delete" to onDelete,
            ))
        }
        TaskCostRow(task)
        TaskBreakdown(task, learning.plan(task),
            change = { commands?.change(task.id, it) },
            finish = { commands?.finishItem(task.id, it) },
            unbreak = { commands?.undoBreakdown(task.id) })
        // Files and notes can be added before the task can be started.
        if (!done) {
            breakdowns?.let { DesktopBreakdown(task, it) }
        }
        if (!done) Row {
            WaitsFor(task, tasks) { ids -> commands?.change(task.id) { it.withDependencies(ids, tasks) } }
            TextButton(onClick = onAddNext) { Text("Add next") }
        }
    }
}
