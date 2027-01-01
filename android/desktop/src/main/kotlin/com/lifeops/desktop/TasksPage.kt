package com.lifeops.desktop

import com.lifeops.briefing.ui.DeleteOffer
import com.lifeops.briefing.ui.RiskBanner
import com.lifeops.briefing.ui.rowFix
import com.lifeops.briefing.ui.deletedWords
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.rememberCoroutineScope
import com.lifeops.briefing.ui.TaskCostRow
import com.lifeops.briefing.progressLabel
import com.lifeops.briefing.progressOf
import com.lifeops.briefing.ui.Crossing
import com.lifeops.briefing.ui.crossing
import com.lifeops.briefing.ui.taskSections
import com.lifeops.briefing.ui.FloatingPanel
import com.lifeops.briefing.ui.computed
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.scheduling.syncLimits
import com.lifeops.briefing.ui.Planned
import com.lifeops.briefing.ui.SweepScreen
import com.lifeops.briefing.ui.Way
import com.lifeops.briefing.ui.WayDialog
import com.lifeops.briefing.ui.WaysOutButtons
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
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.ui.SwipeRow
import com.lifeops.briefing.ui.Bulk
import com.lifeops.briefing.ui.CrossDueDialog
import com.lifeops.briefing.ui.SelectionBar
import com.lifeops.briefing.ui.TaskLine
import com.lifeops.briefing.ui.TaskView
import com.lifeops.briefing.ui.dueTone
import com.lifeops.briefing.ui.inFinishOrder
import com.lifeops.briefing.ui.listNames
import com.lifeops.briefing.colourArgb
import com.lifeops.briefing.ui.ProposeOrder
import com.lifeops.briefing.taste.Choice
import com.lifeops.briefing.ai.OrderProposal
import com.lifeops.briefing.ui.rememberMovableRows
import com.lifeops.briefing.ui.movableRows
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

    /* Several at once. The window overrides these to make each one save and one sync. */

    fun changeAll(edits: Map<String, (SyncTask) -> SyncTask>) = edits.forEach { (id, edit) -> change(id, edit) }
    /** In the order given: what is waited for comes first. */
    fun completeAll(ids: List<String>) = ids.forEach { setCompleted(it, true) }
    fun deleteAll(ids: List<String>) = ids.forEach { delete(it) }
}

@Composable
fun TasksPage(
    all: List<SyncTask>,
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
    view: TaskView = TaskView.All,
    /** Where the calendar has a task now; read off the UI thread. */
    scheduled: (String) -> List<TimeSpan> = { emptyList() },
    shortcuts: Shortcuts? = null,
) {
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(open) }
    /** The task a new one is being added after. */
    var after by remember { mutableStateOf<String?>(null) }
    var showUpcoming by remember { mutableStateOf(false) }
    var showDone by remember { mutableStateOf(false) }
    var selecting by remember(view) { mutableStateOf(false) }
    var picked by remember(view) { mutableStateOf(emptySet<String>()) }
    // A drag waiting for the answer about the due date.
    var crossing by remember { mutableStateOf<Crossing?>(null) }
    var putBack by remember { mutableStateOf(0) }
    val latest by rememberUpdatedState(all)
    var session by remember { mutableStateOf<Pair<SyncTask, Boolean>?>(null) }
    var way by remember { mutableStateOf<Way?>(null) }
    var sweeping by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(commands)
    val deletion = remember { DeleteOffer(snackbar, scope) { current?.delete(it) } }
    val zone = ZoneId.systemDefault()
    // A task being deleted is gone from the page while Undo is offered.
    val tasks = all.filter { it.id !in deletion.hidden }
    // Work not yet available or waiting is listed apart, but a deadline it cannot meet is still counted.
    val waiting = waitingOn(tasks)
    val verdicts by computed(tasks, hours, busy, now, initial = emptyMap()) { syncFits(tasks, hours, now, zone, busy) }
    val limits by computed(tasks, hours, busy, verdicts, initial = emptyMap()) {
        syncLimits(tasks, hours, now, zone, busy, verdicts)
    }
    val lists = listNames(tasks)
    fun pick(id: String) {
        selecting = true
        picked = if (id in picked) picked - id else picked + id
    }
    val past = tasks.map { it.toPastTask() }
    /** Deleting is offered back; every other way out shows what it would do first. */
    fun choose(chosen: Way) {
        if (chosen !is Way.Delete) way = chosen
        else tasks.find { it.id == chosen.id }?.let { deletion.offer(it.id, deletedWords(it)) }
    }

    @Composable
    fun row(task: SyncTask, later: Boolean = false, handle: Modifier = Modifier) = key(task.id) {
        val fit = verdicts[task.id]
        val due = task.deadlineEpochMillis?.let(Instant::ofEpochMilli)
        val late = !task.completed && (fit?.short == true || due?.isBefore(now) == true)
        val opens = task.earliestStartEpochMillis.takeIf { later && it > now.toEpochMilli() }
        val drop = breakdowns?.let { attachmentDrop(task.id, it) } ?: Modifier
        // Work that cannot be started yet cannot be finished either.
        val finish: (() -> Unit)? = if (task.completed || later) null else ({ commands?.setCompleted(task.id, true) })
        val status = fit?.takeIf { !task.completed && (it.short || it.tight) }?.let { fitLabel(it, task.id, tasks) }
        SwipeRow(if (selecting) drop else handle.then(drop), onDone = finish.takeUnless { selecting }) {
            TaskLine(
                title = task.title,
                done = task.completed,
                due = due?.let { "Due " + shortStamp(it, zone) },
                tone = dueTone(task.completed, task.deadlineEpochMillis, now.toEpochMilli(), fit, hours.sets.bufferDays),
                duration = durationWords(task.remainingDurationMillis).takeIf { !task.completed },
                rest = listOfNotNull(
                    task.listName.takeIf { view !is TaskView.Named },
                    opens?.let { "Later: opens " + shortStamp(Instant.ofEpochMilli(it), zone) },
                    waiting[task.id]?.takeIf { later }
                        ?.let { ids -> "Blocked: " + waitingWords(ids) { id -> tasks.find { it.id == id }?.title }.replaceFirstChar(Char::lowercase) },
                    "Timing".takeIf { task.id in timers },
                    "Lingering".takeIf { lingering(task, now) },
                ).joinToString(" · "),
                warning = status,
                enabled = !later,
                onToggle = { commands?.setCompleted(task.id, !task.completed) },
                onOpen = { editing = task.id },
                colour = colourArgb(task.colour),
                selecting = selecting,
                selected = task.id in picked,
                onSelect = { pick(task.id) },
                fix = rowFix(task, fit, limits[task.id], status, ::choose, { editing = task.id }, onOpenLimit),
            )
        }
    }

    val sections = taskSections(inTaskOrder(tasks, hours.sets.prefer), view) {
        it.isAvailable(now.toEpochMilli(), waiting)
    }
    val listed = sections.listed
    fun here(task: SyncTask) = view.holds(task)
    val finished = sections.finished
    val listState = rememberLazyListState()
    val upcomingHere = sections.upcoming
    val allDone = view == TaskView.Completed
    val movable = rememberMovableRows(sections.rows, listState, putBack) { drop ->
        val move = crossing(listed, drop, System.currentTimeMillis())
        if (move.due == null) move.apply(commands, move.changes) else crossing = move
    }
    val onPage = listed.filter(::here) + upcomingHere + finished.takeIf { showDone || allDone }.orEmpty()
    // Tasks gone since they were picked are not counted.
    val chosen = picked.intersect(tasks.mapTo(HashSet()) { it.id })
    fun bulk(action: Bulk) {
        val ids = latest.map { it.id }.filter { it in picked }
        when (action) {
            Bulk.Complete -> commands?.completeAll(inFinishOrder(latest.filter { it.id in ids && !it.completed }.map { it.id }, latest))
            Bulk.Delete -> commands?.deleteAll(ids)
            else -> action.edit(zone, System.currentTimeMillis())?.let { edit -> commands?.changeAll(ids.associateWith { edit }) }
        }
        selecting = false
        picked = emptySet()
    }

    LaunchedEffect(shortcuts?.newWanted) {
        if (shortcuts?.newWanted == true) {
            shortcuts.newWanted = false
            if (editing == null) adding = true
        }
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
        if (selecting) SelectionBar(chosen.size, lists, commands != null,
            onSelectAll = { picked = onPage.mapTo(HashSet()) { it.id } }, onBulk = { bulk(it) },
            onClose = { selecting = false; picked = emptySet() })
        // The list ends above the add button, so the button never covers a row.
        LazyColumn(Modifier.fillMaxSize().padding(bottom = 72.dp), listState,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item("summary") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(view.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    if (sweepTasks(tasks, verdicts, now).isNotEmpty()) TextButton(onClick = { sweeping = true }) { Text("Sweep") }
                    if (!selecting && tasks.any(::here)) TextButton(onClick = { selecting = true }) { Text("Select") }
                }
                RiskBanner(Planned(tasks, hours, now, zone, busy), verdicts, null, onWay = ::choose) { commands?.setCompleted(it, true) }
                if (tasks.none(::here)) Text(if (tasks.isEmpty()) "No tasks yet." else "Nothing here.")
                if (propose != null) ProposeOrder(listed, ask = propose, decide = { offered, accepted ->
                    if (accepted) offered.changes.forEach { (id, edit) -> commands?.change(id, edit) }
                    commands?.remember(offered.choices(accepted))
                })
            } }
            movableRows(movable, heading = { heading ->
                Column {
                    Text(heading.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                    HorizontalDivider()
                }
            }) { id, handle -> listed.find { it.id == id }?.let { row(it, handle = handle) } }
            if (upcomingHere.isNotEmpty()) item("upcoming") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { showUpcoming = !showUpcoming }) { Text("Upcoming (${upcomingHere.size})") }
                if (showUpcoming) upcomingHere.forEach { row(it, later = true) }
            } }
            if (finished.isNotEmpty()) item("completed") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!allDone) TextButton(onClick = { showDone = !showDone }) { Text("Completed (${finished.size})") }
                if (showDone || allDone) finished.forEach { row(it) }
            } }
        }
        }
        FloatingActionButton(onClick = { adding = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
            containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
            Icon(Icons.Default.Add, contentDescription = "Add a task")
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomStart).padding(end = 72.dp))
    }

    val planned = Planned(tasks, hours, now, zone, busy)
    if (sweeping) SweepScreen(planned, verdicts, onWay = ::choose, onClose = { sweeping = false }, host = snackbar)
    // After the sweep, so that it opens over it.
    way?.let { shownWay ->
        WayDialog(shownWay, planned, onClose = { way = null },
            onDeadline = { id, deadline -> commands?.change(id) { it.copy(deadlineEpochMillis = deadline) } },
            onOpenLimit = { sweeping = false; onOpenLimit(it) })
    }

    val edited = editing?.let { id -> tasks.find { it.id == id } }
    if (adding || edited != null) {
        val close = { adding = false; editing = null; after = null }
        FloatingPanel(onDismiss = close) {
            // Files dropped anywhere on a task's screen are attached to it.
            val drop = edited?.let { task -> breakdowns?.let { attachmentDrop(task.id, it) } } ?: Modifier
            val panel: (@Composable () -> Unit)? = edited?.let { task -> @Composable {
                TaskPanel(
                    task, tasks, commands, now, verdicts[task.id], timers[task.id], breakdowns,
                    onSession = { running -> session = task to running },
                    onAddNext = { after = task.id; editing = null; adding = true },
                    waysOut = {
                        verdicts[task.id]?.takeIf { !task.completed && it.short }?.let {
                            // The panel closes, so that Undo is in sight.
                            WaysOutButtons(task.id, limits[task.id], onWay = { if (it is Way.Delete) editing = null; choose(it) },
                                onBreakDown = { editing = task.id })
                        }
                    },
                )
            } }
            Box(drop) {
                val spark = edited?.takeIf { !it.completed }?.let { task -> breakdowns?.let { host -> { host.actions(task.id).askTotal() } } }
                // Keyed, so a form opened from a task does not keep that task's fields.
                key(edited?.id, after) { TaskForm(edited, past, hours.sets, lists, onClose = close, panel = panel, spark = spark,
                    scheduled = scheduled, canBreakDown = breakdowns != null, follows = tasks.find { it.id == after }) { saved ->
                    close()
                    if (edited == null) {
                        commands?.add(saved.title, saved.minutes, saved.due, saved.priority, saved.kind, saved.recurrenceJson,
                            saved.availableFrom.orEmpty(), saved.listName.ifBlank { view.newList.orEmpty() }, saved.extras)
                    } else {
                        commands?.edit(edited.id, saved.title, saved.minutes, saved.due, saved.priority, saved.kind,
                            saved.availableFrom, saved.listName, saved.extras)
                    }
                } }
            }
        }
    }
    crossing?.let { move ->
        val change = move.due ?: return@let
        CrossDueDialog(tasks.find { it.id == move.moved }?.title.orEmpty(), change,
            onChange = { move.apply(commands, move.withDue(zone)); crossing = null },
            onKeep = { move.apply(commands, move.changes); crossing = null },
            onCancel = { crossing = null; putBack++ })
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

private fun Crossing.apply(commands: TaskCommands?, changes: Map<String, (SyncTask) -> SyncTask>) {
    commands?.changeAll(changes)
    choice?.let { commands?.remember(listOf(it)) }
}

/** Where a task stands and what can be done with it: the verdict, Done, Start and the steps. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskPanel(
    task: SyncTask, tasks: List<SyncTask>, commands: TaskCommands?, now: Instant,
    fit: Fit?, started: Long?, breakdowns: DesktopBreakdownHost?,
    /** Opens "Part done" when true, else "Fix time". */
    onSession: (Boolean) -> Unit,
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
                if (started != null) {
                    OutlinedButton(onClick = { commands?.stopTimer(task.id, null, null) }) { Text("Stop") }
                    OutlinedButton(onClick = { onSession(true) }) { Text("Part done") }
                } else if (!done) {
                    OutlinedButton(onClick = { commands?.startTimer(task.id) }) { Text("Start") }
                }
                if (started == null && lastSession(task.spentJson) != null) {
                    TextButton(onClick = { onSession(false) }) { Text("Fix time") }
                }
                if (!done) TextButton(onClick = { commands?.logTime(task.id, 15) }) { Text("Log 15 min") }
            }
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
