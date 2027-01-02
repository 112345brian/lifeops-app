package com.lifeops.desktop

import com.lifeops.briefing.ui.blockedWords
import com.lifeops.briefing.ui.rowDuration
import com.lifeops.briefing.ui.AssessmentNote
import com.lifeops.briefing.ui.PartsAsk
import com.lifeops.briefing.ui.PartsAskDialog
import com.lifeops.briefing.tasks.repeatsWaitFor
import com.lifeops.briefing.ui.FreshCard
import com.lifeops.briefing.tasks.completedFor
import com.lifeops.briefing.ui.ProgressCard
import com.lifeops.briefing.ui.DeleteOffer
import com.lifeops.briefing.ui.RiskBanner
import com.lifeops.briefing.ui.rowFix
import com.lifeops.briefing.ui.deletedWords
import com.lifeops.briefing.ui.rangePicked
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import com.lifeops.briefing.tasks.cleanTitle
import com.lifeops.briefing.tasks.SKIP_DAY
import com.lifeops.briefing.tasks.marked
import com.lifeops.briefing.tasks.routine
import com.lifeops.briefing.tasks.routineTaskId
import com.lifeops.briefing.tasks.skippedDays
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.doneDays
import com.lifeops.briefing.data.isRepeating
import com.lifeops.briefing.data.previousInstanceId
import com.lifeops.briefing.pins.chainOf
import androidx.compose.runtime.compositionLocalOf
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import com.lifeops.briefing.ui.LocalTags
import com.lifeops.briefing.ui.allTagNames
import com.lifeops.briefing.ui.colourOf
import com.lifeops.briefing.ui.LimitLine
import com.lifeops.briefing.ui.Crossing
import com.lifeops.briefing.ui.crossing
import com.lifeops.briefing.ui.setAside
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
import com.lifeops.briefing.Learning
import com.lifeops.briefing.toPastTask
import com.lifeops.briefing.ui.TaskBreakdown
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.availability.isAvailable
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.ui.EventSink
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.taskPace
import com.lifeops.briefing.scheduling.isLingering
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.views.PartTaskViews
import com.lifeops.briefing.views.SavedView
import com.lifeops.briefing.views.offeredViews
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
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the window can do to the shared tasks. */
interface TaskCommands {
    /** Null [minutes]: not given, so learned. Blank [kind]: none. */
    fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String, recurrenceJson: String?,
        availableFrom: String, tags: List<String>, extras: TaskExtras = TaskExtras())
    fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String,
        availableFrom: String?, tags: List<String>, extras: TaskExtras = TaskExtras())
    fun setCompleted(id: String, completed: Boolean)
    fun delete(id: String)
    fun logTime(id: String, minutes: Long)
    fun startTimer(id: String)
    fun stopTimer(id: String, part: String?, minutes: Long?)
    fun fixLast(id: String, minutes: Long)
    fun change(id: String, edit: (SyncTask) -> SyncTask)
    /** A change to where subtasks are, worked out from every task as it is saved. */
    /** A new task titled [title] as the last subtask of [parentId]. */
    fun addSubtask(parentId: String, title: String) {
        throw UnsupportedOperationException("This window cannot add subtasks")
    }
    fun editTree(edit: (List<SyncTask>) -> List<SyncTask>) {
        throw UnsupportedOperationException("This window cannot move subtasks")
    }
    /** [change], then mark it done. */
    fun finish(id: String, edit: (SyncTask) -> SyncTask) { change(id, edit); setCompleted(id, true) }
    fun finishItem(id: String, item: String)
    /** Keeps what the user put ahead of what. */
    fun remember(made: List<Choice>)
    fun undoBreakdown(id: String)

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
    /** Changes which list is shown; null where the page is held to one. */
    onView: ((TaskView) -> Unit)? = null,
    /** Where the calendar has a task now; read off the UI thread. */
    scheduled: (String) -> List<TimeSpan> = { emptyList() },
    shortcuts: Shortcuts? = null,
    /** Where the form can put an event. */
    events: EventSink? = null,
    /** The views the user saved, offered beside the built-in ones. */
    saved: List<SavedView> = emptyList(),
    /** Opens the table; null where there is none to open. */
    onBulkEdit: (() -> Unit)? = null,
) {
    var adding by remember { mutableStateOf(false) }
    // The built-in or saved view shown instead of the list, by id.
    var chosenView by remember(view) { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(open) }
    /** The task a new one is being added after. */
    var after by remember { mutableStateOf<String?>(null) }
    var showUpcoming by remember { mutableStateOf(false) }
    var showDone by remember { mutableStateOf(false) }
    var selecting by remember(view, chosenView) { mutableStateOf(false) }
    var picked by remember(view, chosenView) { mutableStateOf(emptySet<String>()) }
    // A drag waiting for the answer about the due date.
    var crossing by remember { mutableStateOf<Crossing?>(null) }
    var putBack by remember { mutableStateOf(0) }
    val latest by rememberUpdatedState(all)
    var way by remember { mutableStateOf<Way?>(null) }
    var sweeping by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(commands)
    val partsAsk = remember { PartsAsk() }
    PartsAskDialog(partsAsk)
    val deletion = remember {
        DeleteOffer(snackbar, scope, deleteAll = { current?.deleteAll(it) },
            ask = { ids, go -> partsAsk.before(ids, latest, "Delete", go) }) { current?.delete(it) }
    }
    // A new task can land off screen or in Upcoming, so it is announced once it is in the list.
    var awaited by remember { mutableStateOf<AwaitedTask?>(null) }
    val announcing = remember(commands) {
        commands?.let { to ->
            object : TaskCommands by to {
                override fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String,
                    recurrenceJson: String?, availableFrom: String, tags: List<String>, extras: TaskExtras) {
                    // A part shows under its whole as it is typed.
                    if (extras.partOf == null) awaited = AwaitedTask(title, latest.mapTo(HashSet()) { it.id })
                    to.add(title, minutes, due, priority, kind, recurrenceJson, availableFrom, tags, extras)
                }
            }
        }
    }
    // The rows as they are on screen, which a Shift click picks a run of.
    val order = remember { mutableListOf<String>() }
    var anchor by remember(view, chosenView) { mutableStateOf<String?>(null) }
    val zone = ZoneId.systemDefault()
    val today = now.atZone(zone).toLocalDate()
    // A task being deleted is gone from the page while Undo is offered.
    val present = all.filter { it.id !in deletion.hidden }
    // Switched-off routines and repeats skipped today are only under Repeats.
    val tasks = present.filterNot { it.setAside(today) }
    // Work not yet available or waiting is listed apart, but a deadline it cannot meet is still counted.
    val waiting = waitingOn(tasks)
    val verdicts by computed(tasks, hours, busy, now, initial = emptyMap()) { syncFits(tasks, hours, now, zone, busy) }
    val limits by computed(tasks, hours, busy, verdicts, initial = emptyMap()) {
        syncLimits(tasks, hours, now, zone, busy, verdicts)
    }
    val knownTags = LocalTags.current
    val tagNames = allTagNames(tasks)
    fun pick(id: String) {
        selecting = true
        picked = if (id in picked) picked - id else picked + id
        anchor = id
    }
    fun pickTo(id: String) {
        selecting = true
        picked = rangePicked(order, picked, anchor?.takeIf { it in picked }, id)
        if (anchor !in picked) anchor = id
    }
    val past = tasks.map { it.toPastTask() }
    /** Deleting is offered back; every other way out shows what it would do first. */
    fun choose(chosen: Way) {
        if (chosen !is Way.Delete) way = chosen
        else present.find { it.id == chosen.id }?.let { deletion.offer(it.id, deletedWords(it)) }
    }

    @Composable
    fun row(task: SyncTask, later: Boolean = false, handle: Modifier = Modifier, repeat: Boolean = false) = key(task.id) {
        val off = task.routine?.off == true
        val skipped = today in task.skippedDays()
        val fit = verdicts[task.id]
        val due = task.deadlineEpochMillis?.let(Instant::ofEpochMilli)
        val late = !task.completed && (fit?.short == true || due?.isBefore(now) == true)
        val opens = task.earliestStartEpochMillis.takeIf { later && !off && it > now.toEpochMilli() }
        val drop = breakdowns?.let { attachmentDrop(task.id, it) } ?: Modifier
        // Work that cannot be started yet cannot be finished either.
        val finish: (() -> Unit)? = if (task.completed || later) null else ({ commands?.setCompleted(task.id, true) })
        val status = fit?.takeIf { !task.completed && (it.short || it.tight) }?.let { fitLabel(it, task.id, tasks) }
        val blocked = remember(task.id, tasks) { if (task.completed) null else blockedWords(task, tasks) }
        SwipeRow(if (selecting) drop else handle.then(drop), onDone = finish.takeUnless { selecting }) {
            TaskLine(
                title = task.title,
                done = task.completed,
                due = due?.let { "Due " + shortStamp(it, zone) },
                tone = dueTone(task.completed, task.deadlineEpochMillis, now.toEpochMilli(), fit, hours.sets.bufferDays),
                duration = rowDuration(task),
                rest = listOfNotNull(
                    "Off".takeIf { repeat && off },
                    "Skipped today".takeIf { repeat && skipped },
                    repeatProgress(task, today).takeIf { repeat },
                    task.tags.filter { chosenView != null || it != (view as? TaskView.Named)?.name }
                        .joinToString(" ") { "#$it" }.takeIf { it.isNotEmpty() },
                    opens?.let { "Later: opens " + shortStamp(Instant.ofEpochMilli(it), zone) },
                    blocked,
                    "Timing".takeIf { task.id in timers },
                    "Lingering".takeIf { lingering(task, now) },
                ).joinToString(" · "),
                warning = status,
                enabled = !later,
                onToggle = { commands?.setCompleted(task.id, !task.completed) },
                onOpen = { editing = task.id },
                colour = knownTags.colourOf(task.tags) ?: colourArgb(task.colour),
                selecting = selecting,
                selected = task.id in picked,
                onSelect = { pick(task.id) },
                onRange = { pickTo(task.id) },
                fix = if (!repeat) rowFix(task, fit, limits[task.id], status, ::choose, { editing = task.id }, onOpenLimit)
                    else commands?.let { to -> repeatControl(task, off, skipped, later, today, to) },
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
    val offered = offeredViews(saved)
    val custom = offered.find { it.id == chosenView }
    val repeats = if (chosenView == REPEATS) repeatRows(present) else null
    // The view's own groups and order, the same here as on the phone and in MCP.
    val groups = custom?.let { PartTaskViews(DefaultPartRules, hours.sets.prefer).apply(it, tasks, now, zone) }
    val inCustom = repeats ?: groups?.flatMap { it.tasks }?.distinctBy { it.id }
    val onPage = inCustom ?: (listed.filter(::here) + upcomingHere + finished.takeIf { showDone || allDone }.orEmpty())
    val anyHere = inCustom?.isNotEmpty() ?: tasks.any(::here)
    // Tasks gone since they were picked are not counted.
    val chosen = picked.intersect(present.mapTo(HashSet()) { it.id })
    fun bulk(action: Bulk) {
        val ids = latest.map { it.id }.filter { it in picked }
        when (action) {
            Bulk.Complete -> commands?.completeAll(inFinishOrder(latest.filter { it.id in ids && !it.completed }.map { it.id }, latest))
            // Offered back, as deleting one row is.
            Bulk.Delete -> deletion.offerAll(ids, deletedWords(latest.filter { it.id in ids }))
            else -> action.edit(zone, System.currentTimeMillis())?.let { edit -> commands?.changeAll(ids.associateWith { edit }) }
        }
        selecting = false
        picked = emptySet()
    }

    LaunchedEffect(all, awaited) {
        val made = awaited?.findIn(all) ?: return@LaunchedEffect
        awaited = null
        scope.launch {
            // An offer to undo a delete is left to run out; this one waits behind it.
            if (snackbar.currentSnackbarData?.visuals is AddedVisuals) snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showSnackbar(AddedVisuals(made.id)) == SnackbarResult.ActionPerformed) current?.delete(made.id)
        }
    }
    LaunchedEffect(shortcuts?.newWanted) {
        if (shortcuts?.newWanted == true) {
            shortcuts.newWanted = false
            if (editing == null) adding = true
        }
    }
    val rowIds = (inCustom ?: (listed.filter(::here) + upcomingHere.takeIf { showUpcoming }.orEmpty() +
        finished.takeIf { showDone || allDone }.orEmpty())).map { it.id }
    order.clear()
    order.addAll(rowIds)
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
        if (selecting) SelectionBar(chosen.size, tagNames, commands != null,
            onSelectAll = { picked = onPage.mapTo(HashSet()) { it.id } }, onBulk = { bulk(it) },
            onClose = { selecting = false; picked = emptySet() })
        // The list ends above the add button, so the button never covers a row.
        LazyColumn(Modifier.fillMaxSize().padding(bottom = 72.dp), listState,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item("summary") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(custom?.name ?: if (view is TaskView.Named) view.title else "Tasks", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    if (sweepTasks(tasks, verdicts, now).isNotEmpty()) TextButton(onClick = { sweeping = true }) { Text("Sweep") }
                    if (!selecting && anyHere) TextButton(onClick = { selecting = true }) { Text("Select") }
                    if (!selecting) onBulkEdit?.let { TextButton(onClick = it) { Text("Bulk edit") } }
                }
                ViewChips(offered, custom?.id ?: chosenView.takeIf { repeats != null }, view.takeIf { onView != null && it !is TaskView.Named },
                    { chosenView = null; onView?.invoke(it) }) { chosenView = it }
                RiskBanner(Planned(tasks, hours, now, zone, busy), verdicts, null, onWay = ::choose,
                    onDone = { commands?.setCompleted(it, true) }, listed = rowIds.toSet())
                if (if (inCustom == null) tasks.none(::here) else !anyHere) Text(if (tasks.isEmpty()) "No tasks yet." else "Nothing here.")
                if (custom == null && repeats == null && propose != null) ProposeOrder(listed, ask = propose, decide = { offered, accepted ->
                    if (accepted) offered.changes.forEach { (id, edit) -> commands?.change(id, edit) }
                    commands?.remember(offered.choices(accepted))
                })
            } }
            if (repeats != null) {
                items(repeats, key = { it.id }) { task ->
                    val later = task.routine?.off == true || !task.isAvailable(now.toEpochMilli(), waiting)
                    row(task, later = later, repeat = true)
                }
            } else if (custom == null) {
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
            } else groups.orEmpty().forEachIndexed { index, group ->
                // Not movable: the view says the order. Keyed by place, as two wholes can share a title.
                item("view:$index") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (group.title.isNotEmpty()) {
                        Text(group.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                        HorizontalDivider()
                    }
                    group.tasks.forEach { row(it, later = !it.completed && !it.isAvailable(now.toEpochMilli(), waiting)) }
                } }
            }
        }
        }
        FloatingActionButton(onClick = { adding = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
            containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
            Icon(Icons.Default.Add, contentDescription = "Add a task")
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomStart).padding(end = 72.dp)) { data ->
            val added = data.visuals as? AddedVisuals
            // A click on "Added" opens the task.
            Snackbar(data, if (added == null) Modifier else Modifier.clickable {
                data.dismiss()
                editing = added.taskId
            })
        }
    }

    val planned = Planned(tasks, hours, now, zone, busy)
    if (sweeping) SweepScreen(planned, verdicts, onWay = ::choose, onClose = { sweeping = false }, host = snackbar)
    // After the sweep, so that it opens over it.
    way?.let { shownWay ->
        WayDialog(shownWay, planned, onClose = { way = null },
            onDeadline = { id, deadline -> commands?.change(id) { it.copy(deadlineEpochMillis = deadline) } },
            onOpenLimit = { sweeping = false; onOpenLimit(it) })
    }

    val edited = editing?.let { id -> present.find { it.id == id } }
    if (adding || edited != null) {
        TaskEditorHost(
            edited, if (edited?.setAside(today) == true) tasks + edited else tasks, announcing, hours, now, busy, timers, verdicts, limits, breakdowns, scheduled, events,
            follows = tasks.find { it.id == after }, inTag = view.newTag,
            // The next one waits for this one, so it lands in Upcoming.
            onAddNext = { after = it; editing = null; adding = true; showUpcoming = true },
            onDelete = ::choose,
            onOpenLimit = onOpenLimit,
            onClose = { adding = false; editing = null; after = null },
        )
    }
    crossing?.let { move ->
        val change = move.due ?: return@let
        CrossDueDialog(tasks.find { it.id == move.moved }?.title.orEmpty(), change,
            onChange = { move.apply(commands, move.withDue(zone)); crossing = null },
            onKeep = { move.apply(commands, move.changes); crossing = null },
            onCancel = { crossing = null; putBack++ })
    }
}

/** The built-in and saved views; pressing the chosen one goes back to the list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ViewChips(
    views: List<SavedView>, chosen: String?,
    /** The list shown, when it is one of the three chosen here. */
    list: TaskView?, onList: (TaskView) -> Unit, onChoose: (String?) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (list != null) {
            listOf(TaskView.All to "Open", TaskView.Inbox to "Inbox", TaskView.Completed to "Done").forEach { (of, name) ->
                FilterChip(selected = chosen == null && list == of, onClick = { onList(of) }, label = { Text(name) })
            }
            FilterChip(selected = chosen == REPEATS, onClick = { onChoose(REPEATS.takeIf { it != chosen }) },
                label = { Text("Repeats") })
        }
        views.forEach { view ->
            FilterChip(selected = view.id == chosen, onClick = { onChoose(view.id.takeIf { it != chosen }) },
                label = { Text(view.name) })
        }
    }
}

/** The Repeats chip, kept where a view's id is. */
private const val REPEATS = "repeats"

/** One row per repeating series, its unfinished instance; switched-off ones last. */
internal fun repeatRows(tasks: List<SyncTask>): List<SyncTask> {
    fun number(id: String) = if (previousInstanceId(id) == null) 0 else id.substringAfterLast('~').toInt()
    fun series(task: SyncTask) = task.routine?.let { routineTaskId(it.id) }
        ?: if (previousInstanceId(task.id) == null) task.id else task.id.substringBeforeLast('~')
    return tasks.filter { !it.completed && it.isRepeating }.groupBy(::series).values
        .map { open -> open.maxBy { number(it.id) } }
        .sortedWith(compareBy<SyncTask> { it.routine?.off == true }.thenBy { it.title.lowercase() })
}

/** "3 of 4 in 7 days", counting today. Null where the days done are not kept, as
 * for a fixed schedule, or the period is not a count of days. */
internal fun repeatProgress(task: SyncTask, today: LocalDate): String? {
    val rule = Recurrence.parse(task.recurrenceJson) ?: return null
    if (!rule.afterDone && rule.times == 1) return null
    val days = when {
        rule.unit == Recurrence.Unit.DAY && !rule.weekdays -> rule.every
        rule.unit == Recurrence.Unit.WEEK && rule.days.isEmpty() -> rule.every * 7
        else -> return null
    }
    val done = task.doneDays().count { it > today.minusDays(days.toLong()) && it <= today }
    return "$done of ${rule.times} in $days ${if (days == 1) "day" else "days"}"
}

/** The one control of a row under Repeats; none where there is nothing to do. */
private fun repeatControl(
    task: SyncTask, off: Boolean, skipped: Boolean, later: Boolean, today: LocalDate, commands: TaskCommands,
): (@Composable () -> Unit)? {
    val (label, edit) = when {
        off -> "Switch on" to { it: SyncTask -> it.copy(routineJson = it.routine?.copy(off = false)?.toJson()) }
        skipped -> "Undo skip" to { it: SyncTask -> it.marked(today, "") }
        !later -> "Skip today" to { it: SyncTask -> it.marked(today, SKIP_DAY) }
        else -> return null
    }
    return { TextButton(onClick = { commands.change(task.id, edit) }) { Text(label) } }
}

/** A task the form has asked for: its [title], and the ids there were before it. */
internal class AwaitedTask(private val title: String, private val before: Set<String>) {
    fun findIn(tasks: List<SyncTask>): SyncTask? {
        val name = runCatching { cleanTitle(title) }.getOrNull() ?: return null
        return tasks.firstOrNull { it.id !in before && it.title == name }
    }
}

private class AddedVisuals(val taskId: String) : SnackbarVisuals {
    override val message = "Added"
    override val actionLabel = "Undo"
    override val duration = SnackbarDuration.Long
    override val withDismissAction = false
}

private fun lingering(task: SyncTask, now: Instant) =
    isLingering(task.deadlineEpochMillis, task.earliestStartEpochMillis, task.completed, now.toEpochMilli())

private fun fitLabel(fit: Fit, id: String, tasks: List<SyncTask>) =
    fit.label(id) { other -> tasks.find { it.id == other }?.title }

/** "Dec 17, 10:00 PM". */
private fun shortStamp(at: Instant, zone: ZoneId): String =
    stampLabel(at.atZone(zone).toLocalDateTime(), LocalDate.now(zone))

private fun Crossing.apply(commands: TaskCommands?, changes: Map<String, (SyncTask) -> SyncTask>) {
    commands?.changeAll(changes)
    choice?.let { commands?.remember(listOf(it)) }
}

/** Pinning a task and opening its goal page, as the window does them. */
internal class PinActions(
    val isPinned: (String) -> Boolean,
    val setPinned: (String, Boolean) -> Unit,
    val openGoal: (String) -> Unit,
)

/** Null where nothing can be pinned. */
internal val LocalPins = compositionLocalOf<PinActions?> { null }

/** Pin and Open goal, kept at the top of the task window so that neither needs scrolling to. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PinButtons(task: SyncTask, tasks: List<SyncTask>) {
    val pins = LocalPins.current ?: return
    val pinned = pins.isPinned(task.id)
    // A finished task drops off the sidebar, so it is only unpinned.
    val canPin = !task.completed || pinned
    val goal = chainOf(task.id, tasks).size > 1
    if (!canPin && !goal) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canPin) OutlinedButton(onClick = { pins.setPinned(task.id, !pinned) }) { Text(if (pinned) "Unpin" else "Pin") }
        if (goal) OutlinedButton(onClick = { pins.openGoal(task.id) }) { Text("Open goal") }
    }
}

/** What of an unfinished task is done; filling it finishes the task. */
@Composable
internal fun TaskProgress(task: SyncTask, tasks: List<SyncTask>, commands: TaskCommands?, now: Instant, hours: WorkHours) {
    // With no work of its own there is no total to measure against.
    if (task.completed || task.noOwnWork && task.spentDurationMillis <= 0) return
    // One that still waits for something cannot be finished: only its time is kept.
    val later = !task.isAvailable(now.toEpochMilli(), waitingOn(tasks))
    val pace = taskPace(task, hours, now.atZone(ZoneId.systemDefault()).toLocalDate(), tasks = tasks)
    ProgressCard(task.spentDurationMillis, task.estimatedDurationMillis, pace) { millis, full ->
        val edit = { it: SyncTask -> it.completedFor(millis, System.currentTimeMillis()) }
        if (full && !later) commands?.finish(task.id, edit) else commands?.change(task.id, edit)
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
    /** Adds a task that waits for this one. */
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
        if (repeatsWaitFor(task.id, tasks)) FreshCard(task.freshEachRepeat) { fresh ->
            commands?.change(task.id) { it.copy(freshEachRepeat = fresh) }
        }
        if (done) Text("Done", style = MaterialTheme.typography.bodySmall)
        if (lingering(task, now)) Text("Lingering", style = MaterialTheme.typography.bodySmall)
        started?.let {
            Text("Timing since ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall)
        }
        if (later) {
            opens?.let { Text("Opens ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (later) {
                if (opens != null) OutlinedButton(onClick = {
                    commands?.edit(task.id, task.title, null, task.deadlineEpochMillis?.let { dueText(it) }.orEmpty(),
                        task.priority, task.kind.orEmpty(), "", task.tags)
                }) { Text("Available now") }
            } else if (started != null) {
                // Timing starts from the menu; while it runs, this is where it ends.
                OutlinedButton(onClick = { commands?.stopTimer(task.id, null, null) }) { Text("Stop") }
                OutlinedButton(onClick = { onSession(true) }) { Text("Part done") }
            }
        }
        TaskBreakdown(task, learning.plan(task),
            change = { commands?.change(task.id, it) },
            finish = { commands?.finishItem(task.id, it) },
            unbreak = { commands?.undoBreakdown(task.id) },
            ask = breakdowns?.takeIf { !done }?.let { host -> { host.actions(task.id).breakDown() } })
        AssessmentNote(task, tasks) { id, edit -> commands?.change(id, edit) }
        // Files and notes can be added before the task can be started.
        if (!done) {
            breakdowns?.let { DesktopBreakdown(task, it) }
        }
    }
}
