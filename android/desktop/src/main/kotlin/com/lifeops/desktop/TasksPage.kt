package com.lifeops.desktop

import com.lifeops.briefing.progressLabel
import com.lifeops.briefing.progressOf
import com.lifeops.briefing.ui.computed
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.scheduling.syncLimits
import com.lifeops.briefing.ui.LimitLine
import com.lifeops.briefing.scheduling.Limit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import com.lifeops.briefing.ui.DueChange
import com.lifeops.briefing.ui.SelectionBar
import com.lifeops.briefing.ui.TaskLine
import com.lifeops.briefing.ui.TaskView
import com.lifeops.briefing.ui.crossedDue
import com.lifeops.briefing.ui.dueTone
import com.lifeops.briefing.ui.inFinishOrder
import com.lifeops.briefing.ui.listNames
import com.lifeops.briefing.ui.withDueChange
import com.lifeops.briefing.colourArgb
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

    /* Several at once. The window overrides these to make each one save and one sync. */

    fun changeAll(edits: Map<String, (SyncTask) -> SyncTask>) = edits.forEach { (id, edit) -> change(id, edit) }
    /** In the order given: what is waited for comes first. */
    fun completeAll(ids: List<String>) = ids.forEach { setCompleted(it, true) }
    fun deleteAll(ids: List<String>) = ids.forEach { delete(it) }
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
    view: TaskView = TaskView.All,
) {
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(open) }
    var deleting by remember { mutableStateOf<SyncTask?>(null) }
    var showUpcoming by remember { mutableStateOf(false) }
    var showDone by remember { mutableStateOf(false) }
    var selecting by remember(view) { mutableStateOf(false) }
    var picked by remember(view) { mutableStateOf(emptySet<String>()) }
    // A drag waiting for the answer about the due date.
    var crossing by remember { mutableStateOf<Crossing?>(null) }
    var putBack by remember { mutableStateOf(0) }
    val latest by rememberUpdatedState(tasks)
    var session by remember { mutableStateOf<Pair<SyncTask, Boolean>?>(null) }
    val zone = ZoneId.systemDefault()
    // Work not yet available or waiting is listed apart, but a deadline it cannot meet is still counted.
    val waiting = waitingOn(tasks)
    val (available, upcoming) = tasks.partition { it.completed || it.isAvailable(now.toEpochMilli(), waiting) }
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

    @Composable
    fun row(task: SyncTask, later: Boolean = false, handle: Modifier = Modifier) = key(task.id) {
        val fit = verdicts[task.id]
        val due = task.deadlineEpochMillis?.let(Instant::ofEpochMilli)
        val late = !task.completed && (fit?.short == true || due?.isBefore(now) == true)
        val opens = task.earliestStartEpochMillis.takeIf { later && it > now.toEpochMilli() }
        val drop = breakdowns?.let { attachmentDrop(task.id, it) } ?: Modifier
        // Work that cannot be started yet cannot be finished either.
        val finish: (() -> Unit)? = if (task.completed || later) null else ({ commands?.setCompleted(task.id, true) })
        SwipeRow(if (selecting) drop else handle.then(drop), onDone = finish.takeUnless { selecting }) {
            TaskLine(
                title = task.title,
                done = task.completed,
                due = due?.let { "Due " + shortStamp(it, zone) },
                tone = dueTone(task.completed, task.deadlineEpochMillis, now.toEpochMilli(), fit?.short, fit?.tight == true),
                duration = durationWords(task.remainingDurationMillis).takeIf { !task.completed },
                rest = listOfNotNull(
                    task.listName.takeIf { view !is TaskView.Named },
                    opens?.let { "Opens " + shortStamp(Instant.ofEpochMilli(it), zone) },
                    waiting[task.id]?.takeIf { later }?.let { ids -> waitingWords(ids) { id -> tasks.find { it.id == id }?.title } },
                    "Timing".takeIf { task.id in timers },
                    "Lingering".takeIf { lingering(task, now) },
                ).joinToString(" · "),
                warning = fit?.takeIf { !task.completed && (it.short || it.tight) }?.let { fitLabel(it, task.id, tasks) },
                enabled = !later,
                onToggle = { commands?.setCompleted(task.id, !task.completed) },
                onOpen = { editing = task.id },
                colour = colourArgb(task.colour),
                selecting = selecting,
                selected = task.id in picked,
                onSelect = { pick(task.id) },
                extra = { limits[task.id]?.takeIf { !task.completed }?.let { LimitLine(it, onOpenLimit) } },
            )
        }
    }

    val (open, done) = inTaskOrder(tasks, hours.sets.prefer).filter { task -> available.any { it.id == task.id } }
        .partition { !it.completed }
    fun here(task: SyncTask) = view.holds(task)
    val headings = listOf(2 to "Do ASAP", 1 to "High priority", 0 to "Normal", -1 to "Low priority")
    // Every open task, headed by priority, whatever list is shown: moves are worked out over all.
    val listed = headings.flatMap { (group, _) -> open.filter { listGroup(it.priority) == group } }
    val rows = headings.flatMap { (group, title) ->
        val under = listed.filter { listGroup(it.priority) == group && here(it) }
        if (under.isEmpty()) emptyList()
        else listOf(ListRow.Heading(group, title)) + under.map { ListRow.Open(it.id) }
    }
    val finished = done.filter(::here)
    val listState = rememberLazyListState()
    val upcomingHere = upcoming.filter(::here).sortedBy { it.earliestStartEpochMillis }
    val allDone = view == TaskView.Completed
    val movable = rememberMovableRows(rows, listState, putBack) { drop ->
        val move = Crossing(
            drop.moved,
            moveChanges(listed, drop.moved, drop.above, drop.below, drop.group),
            choiceFrom(Decided.MOVED, drop.moved, listed, reordered(listed.map { it.id }, drop.moved, drop.above, drop.below),
                System.currentTimeMillis()),
            crossedDue(listed, drop),
        )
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

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
        if (selecting) SelectionBar(chosen.size, lists, commands != null,
            onSelectAll = { picked = onPage.mapTo(HashSet()) { it.id } }, onBulk = { bulk(it) },
            onClose = { selecting = false; picked = emptySet() })
        LazyColumn(Modifier.fillMaxSize(), listState,
            // Room for the add button.
            contentPadding = PaddingValues(bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item("summary") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(view.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    if (!selecting && tasks.any(::here)) TextButton(onClick = { selecting = true }) { Text("Select") }
                }
                if (verdicts.isNotEmpty()) {
                    val short = verdicts.values.count { it.short }
                    Text(
                        if (short == 0) "Everything with a deadline fits." else "Not enough time for $short of ${verdicts.size}.",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (short == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    )
                }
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
        FloatingActionButton(onClick = { adding = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
            Icon(Icons.Default.Add, contentDescription = "Add a task")
        }
    }

    val edited = editing?.let { id -> tasks.find { it.id == id } }
    if (adding || edited != null) {
        val close = { adding = false; editing = null }
        Card(onDismiss = close) {
            // Files dropped anywhere on a task's screen are attached to it.
            val drop = edited?.let { task -> breakdowns?.let { attachmentDrop(task.id, it) } } ?: Modifier
            val panel: (@Composable () -> Unit)? = edited?.let { task -> @Composable {
                TaskPanel(
                    task, tasks, commands, now, verdicts[task.id], timers[task.id], breakdowns,
                    onSession = { running -> session = task to running },
                    onDelete = { deleting = task },
                )
            } }
            Box(drop) {
                val spark = edited?.takeIf { !it.completed }?.let { task -> breakdowns?.let { host -> { host.actions(task.id).askTotal() } } }
                TaskForm(edited, past, hours.sets, lists, onClose = close, panel = panel, spark = spark) { saved ->
                    close()
                    if (edited == null) {
                        commands?.add(saved.title, saved.minutes, saved.due, saved.priority, saved.kind, saved.recurrenceJson,
                            saved.availableFrom.orEmpty(), saved.listName.ifBlank { view.newList.orEmpty() }, saved.extras)
                    } else {
                        commands?.edit(edited.id, saved.title, saved.minutes, saved.due, saved.priority, saved.kind,
                            saved.availableFrom, saved.listName, saved.extras)
                    }
                }
            }
        }
    }
    crossing?.let { move ->
        val change = move.due ?: return@let
        CrossDueDialog(tasks.find { it.id == move.moved }?.title.orEmpty(), change,
            onChange = { move.apply(commands, withDueChange(move.changes, move.moved, change, zone)); crossing = null },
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

/** What a drag changes, and the due date it would change if agreed. */
private class Crossing(
    val moved: String,
    val changes: Map<String, (SyncTask) -> SyncTask>,
    private val choice: Choice?,
    val due: DueChange?,
) {
    fun apply(commands: TaskCommands?, changes: Map<String, (SyncTask) -> SyncTask>) {
        commands?.changeAll(changes)
        choice?.let { commands?.remember(listOf(it)) }
    }
}

/** Where a task stands and what can be done with it, above its form. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskPanel(
    task: SyncTask, tasks: List<SyncTask>, commands: TaskCommands?, now: Instant,
    fit: Fit?, started: Long?, breakdowns: DesktopBreakdownHost?,
    /** Opens "Part done" when true, else "Fix time". */
    onSession: (Boolean) -> Unit,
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
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        fit?.let {
            Text(fitLabel(it, task.id, tasks), style = MaterialTheme.typography.titleSmall,
                color = if (it.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
        TaskBreakdown(task, learning.plan(task),
            change = { commands?.change(task.id, it) },
            finish = { commands?.finishItem(task.id, it) },
            unbreak = { commands?.undoBreakdown(task.id) })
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
            if (!done) WaitsFor(task, tasks) { ids -> commands?.change(task.id) { it.withDependencies(ids, tasks) } }
            TextButton(onClick = onDelete) { Text("Delete") }
        }
        // Files and notes can be added before the task can be started.
        if (!done) {
            breakdowns?.let { DesktopBreakdown(task, it) }
        }
    }
}
