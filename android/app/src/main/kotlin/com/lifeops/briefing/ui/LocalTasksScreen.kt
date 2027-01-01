package com.lifeops.briefing.ui

import com.lifeops.briefing.dayFrom
import com.lifeops.briefing.dayUntil
import com.lifeops.briefing.calendar.StandingPlan
import com.lifeops.briefing.data.ownedLimits
import com.lifeops.briefing.scheduling.Limit
import androidx.room.withTransaction
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.decodeTask
import com.lifeops.briefing.sync.encode
import com.lifeops.briefing.toEntity
import com.lifeops.briefing.TaskSync
import com.lifeops.briefing.PhoneAsks
import com.lifeops.briefing.PhoneCloud
import java.time.LocalTime
import com.lifeops.briefing.scheduling.TimeSpan
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.scheduling.Due
import android.content.Context
import java.time.ZoneOffset
import androidx.compose.ui.Alignment
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.TimePicker
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.*
import com.lifeops.briefing.FlowSavvyClient
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.TaskCompletion
import com.lifeops.briefing.TaskDeletion
import com.lifeops.briefing.TaskTimers
import com.lifeops.briefing.Pomodoro
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.TimerNotice
import com.lifeops.briefing.MAX_LOG_MILLIS
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.toSync
import com.lifeops.briefing.availability.isAvailable
import com.lifeops.briefing.availability.waitingWords
import com.lifeops.briefing.withItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.lifeops.briefing.scheduling.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import com.lifeops.briefing.taste.tasteNote
import com.lifeops.briefing.colourArgb
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import com.lifeops.briefing.ai.provider
import com.lifeops.briefing.ai.proposeOrder
import com.lifeops.briefing.ai.orderPrompt

/** Local task commands are deliberately separate from the connected calendar until migration is reviewed. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LocalTasksScreen(
    open: String? = null,
    onOpenLimit: (Limit) -> Unit = {},
    view: TaskView = TaskView.All,
    /** Opens the navigation drawer. */
    onMenu: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val repository = remember(db) { OwnedTaskRepository(db) }
    val tasks by db.ownedTaskDao().observeAll().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf<OwnedTaskEntity?>(null) }
    // The task as the form opened it; kept across a rotation with what was typed.
    var editing by rememberSaveable(stateSaver = TaskSaver) { mutableStateOf<OwnedTaskEntity?>(null) }
    var imported by remember { mutableStateOf<String?>(null) }
    val prefs = remember(context) { context.getSharedPreferences("planning", Context.MODE_PRIVATE) }
    var showSchedule by remember { mutableStateOf(prefs.getBoolean("daySchedule", false)) }
    var from by remember { mutableStateOf(dayFrom(context)) }
    var until by remember { mutableStateOf(dayUntil(context)) }
    var adding by rememberSaveable { mutableStateOf(false) }
    // The task a new one is being added after.
    var after by rememberSaveable { mutableStateOf<String?>(null) }
    var options by remember { mutableStateOf(false) }
    // The task tapped on Today, opened once the list has loaded.
    var toOpen by rememberSaveable { mutableStateOf(open) }
    var showDone by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var selecting by remember(view) { mutableStateOf(false) }
    var picked by remember(view) { mutableStateOf(emptySet<String>()) }
    var searching by remember { mutableStateOf(false) }
    // A drag waiting for the answer about the due date.
    var crossing by remember { mutableStateOf<Crossing?>(null) }
    var putBack by remember { mutableStateOf(0) }
    var way by remember { mutableStateOf<Way?>(null) }
    var sweeping by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(tasks, toOpen) {
        tasks.firstOrNull { it.id == toOpen }?.let {
            editing = it
            toOpen = null
        }
    }
    var showUpcoming by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val tick = rememberTimerTick(context)
    val timers = remember(tick, busy) { TaskTimers.all(context) }
    val block = remember(tick, busy) { Pomodoro.current(context) }
    LaunchedEffect(timers) { TimerNotice.sync(context) }
    val past = remember(tasks) { tasks.map { it.toPast() } }
    var portion by remember { mutableStateOf<OwnedTaskEntity?>(null) }
    var fixing by remember { mutableStateOf<OwnedTaskEntity?>(null) }
    val zone = ZoneId.systemDefault()
    val stamp = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")

    fun command(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block(); message = null; localTasksChanged(context) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "Couldn't save the task." }
            finally { busy = false }
        }
    }

    fun here(task: OwnedTaskEntity) = view.holds(task.listName, task.completed)

    fun move(change: Crossing, changes: Map<String, (SyncTask) -> SyncTask>) = command {
        changes.forEach { (id, edit) -> repository.change(id, edit) }
        db.remember(listOfNotNull(change.choice))
    }

    fun bulk(action: Bulk) {
        if (busy) return
        val all = tasks.map { it.toSync() }
        val ids = tasks.map { it.id }.filter { it in picked }
        command {
            val failures = mutableListOf<String>()
            suspend fun each(which: List<String>, change: suspend (String) -> Unit) = which.forEach { id ->
                try { change(id) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { failures += e.message ?: "Couldn't save the task." }
            }
            when (action) {
                Bulk.Complete -> each(inFinishOrder(all.filter { it.id in ids && !it.completed }.map { it.id }, all)) {
                    TaskCompletion.set(context, db, it, true)
                }
                Bulk.Delete -> each(ids) { TaskDeletion.delete(context, db, it) }
                else -> action.edit(zone, System.currentTimeMillis())?.let { edit ->
                    each(ids) { repository.change(it, edit) }
                }
            }
            if (failures.isNotEmpty()) {
                // The rest were saved.
                localTasksChanged(context)
                error("${failures.size} of ${ids.size}: ${failures.first()}")
            }
        }
        selecting = false
        picked = emptySet()
    }

    fun pick(id: String) {
        selecting = true
        picked = if (id in picked) picked - id else picked + id
    }

    /** Ticking offers to take it back. */
    fun setDone(id: String, done: Boolean) = command {
        TaskCompletion.set(context, db, id, done)
        val title = tasks.find { it.id == id }?.title
        if (done && title != null) scope.launch {
            snackbar.offerUndo(title) {
                TaskCompletion.set(context, db, id, false)
                localTasksChanged(context)
            }
        }
    }
    // One set of verdicts, so the list and a task's screen cannot disagree.
    val now = Instant.now()
    val lastDeadline = tasks.filter { !it.completed }.mapNotNull { it.deadlineEpochMillis }.maxOrNull()
    // Up to a year of calendar: read off the main thread.
    val busyTime by produceState(emptyList<TimeSpan>(), lastDeadline, showSchedule) {
        value = withContext(Dispatchers.IO) {
            val endOfToday = LocalDate.now().plusDays(1).atStartOfDay(zone).toInstant()
            PhoneCalendar.busy(context, now, maxOf(endOfToday, lastDeadline?.let(Instant::ofEpochMilli) ?: endOfToday))
        }
    }
    val hours = rememberPlanningHours()
    // Planned off the main thread: it runs the scripts behind the hours.
    val minute = now.epochSecond / 60
    val verdicts by computed(tasks, hours, busyTime, minute, initial = emptyMap()) {
        ownedFits(tasks, hours, now, zone, busyTime)
    }
    val limits by computed(tasks, hours, busyTime, verdicts, initial = emptyMap()) {
        ownedLimits(tasks, hours, now, zone, busyTime, verdicts)
    }
    // Set hours say when; the from and until here are for when there are none.
    val hasHours = hours.sets.byId(hours.sets.defaultId) != null
    val daySchedule by computed(tasks, hours, busyTime, minute, from, until, showSchedule, initial = null) {
        if (!showSchedule || (!hasHours && from >= until)) null else StandingPlan.shared.today(
            tasks.map { it.toSync() }, busyTime, hours, now, zone,
        )
    }

    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = { Text(view.title) }, navigationIcon = {
                onMenu?.let { IconButton(onClick = it) { Icon(Icons.Default.Menu, contentDescription = "Navigation") } }
            }, actions = {
                IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, contentDescription = "Search") }
                if (!selecting && tasks.any(::here)) TextButton(onClick = { selecting = true }) { Text("Select") }
                if (!selecting && sweepTasks(tasks.map { it.toSync() }, verdicts, now).isNotEmpty()) {
                    TextButton(onClick = { sweeping = true }) { Text("Sweep") }
                }
                IconButton(onClick = { options = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Options") }
            })
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { adding = true }, containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary) { Icon(Icons.Default.Add, contentDescription = "Add a task") }
        },
    ) { padding ->
        val listState = rememberLazyListState()
        // Work not yet available or waiting is listed apart, but a deadline it cannot meet is still counted.
        val waiting = ownedWaiting(tasks)
        val synced = tasks.map { it.toSync() }
        val byId = tasks.associateBy { it.id }
        val sections = taskSections(ownedInOrder(tasks, hours.sets.prefer).map { it.toSync() }, view) {
            byId.getValue(it.id).isAvailable(now.toEpochMilli(), waiting)
        }
        fun owned(list: List<SyncTask>) = list.map { byId.getValue(it.id) }
        val listed = owned(sections.listed)
        fun lingering(task: OwnedTaskEntity) = isLingering(task.deadlineEpochMillis,
            task.earliestStartEpochMillis, task.completed, now.toEpochMilli())
        val finished = owned(sections.finished)
        val upcomingHere = owned(sections.upcoming)
        val allDone = view == TaskView.Completed
        val onPage = listed.filter(::here) + upcomingHere + finished.takeIf { showDone || allDone }.orEmpty()
        val movable = rememberMovableRows(sections.rows, listState, putBack) { drop ->
            val change = crossing(sections.listed, drop, System.currentTimeMillis())
            if (change.due == null) move(change, change.changes) else crossing = change
        }
        @Composable
        fun row(task: OwnedTaskEntity, handle: Modifier = Modifier, later: Boolean = false) = key(task.id) {
            val fit = verdicts[task.id]
            val due = task.deadlineEpochMillis?.let(Instant::ofEpochMilli)
            val late = !task.completed && (fit?.short == true || due?.isBefore(now) == true)
            SwipeRow(handle, onDone = if (task.completed || later || selecting) null else ({ setDone(task.id, true) })) {
                TaskLine(
                    title = task.title,
                    done = task.completed,
                    due = due?.let { "Due " + shortStamp(it, zone) },
                    tone = dueTone(task.completed, task.deadlineEpochMillis, now.toEpochMilli(), fit, hours.sets.bufferDays),
                    duration = durationWords(task.remainingDurationMillis).takeIf { !task.completed },
                    rest = listOfNotNull(
                        task.listName.takeIf { view !is TaskView.Named },
                        "Timing".takeIf { task.id in timers },
                        "Lingering".takeIf { lingering(task) },
                    ).joinToString(" · "),
                    warning = fit?.takeIf { !task.completed && (it.short || it.tight) }
                        ?.label(task.id) { id -> tasks.find { it.id == id }?.title },
                    // Work that cannot be started yet cannot be finished either.
                    enabled = !busy && !later,
                    onToggle = { setDone(task.id, !task.completed) },
                    onOpen = { editing = task },
                    colour = colourArgb(task.colour),
                    selecting = selecting,
                    selected = task.id in picked,
                    onSelect = { pick(task.id) },
                    extra = {
                        if (!task.completed && fit?.short == true) {
                            WaysOutButtons(task.id, limits[task.id], onWay = { way = it }, onBreakDown = { editing = task })
                        } else limits[task.id]?.takeIf { !task.completed }?.let { LimitLine(it, onOpenLimit) }
                    },
                )
            }
        }
        Column(Modifier.fillMaxSize().padding(padding)) {
        if (selecting) SelectionBar(picked.count { id -> tasks.any { it.id == id } }, listNames(synced), !busy,
            onSelectAll = { picked = onPage.mapTo(HashSet()) { it.id } }, onBulk = { bulk(it) },
            onClose = { selecting = false; picked = emptySet() })
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), listState,
            // Room for the add button.
            contentPadding = PaddingValues(bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item("summary") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MissedCard(Planned(synced, hours, now, zone, busyTime), onWay = { way = it }) { setDone(it, true) }
                WeekLine(Planned(synced, hours, now, zone, busyTime), verdicts)
                if (verdicts.isNotEmpty()) {
                    val counted = verdicts.values.filterNot { it.released }
                    val short = counted.count { it.short }
                    Text(
                        if (short == 0) "Everything with a deadline fits." else "Not enough time for $short of ${counted.size}.",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (short == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    )
                    if (!PhoneCalendar.isOn(context) || !PhoneCalendar.hasPermission(context)) {
                        Text("Calendar not counted", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (tasks.none(::here)) Text(if (tasks.isEmpty()) "No tasks yet." else "Nothing here.")
                if (showSchedule) {
                    if (!hasHours) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TimeButton(from) { from = it; prefs.edit().putInt("dayFrom", it.toSecondOfDay()).apply() }
                        TimeButton(until) { until = it; prefs.edit().putInt("dayUntil", it.toSecondOfDay()).apply() }
                    }
                    if (!hasHours && from >= until) {
                        Text("The end of the day must be after its start.", color = MaterialTheme.colorScheme.error)
                    } else daySchedule?.let { blocks ->
                        if (blocks.isEmpty()) Text("Nothing to schedule in the rest of today.")
                        val names = tasks.associate { it.id to it.title }
                        val clock = DateTimeFormatter.ofPattern("h:mm a")
                        blocks.forEach { (id, span) ->
                            Text("${clock.format(span.start.atZone(zone))} – ${clock.format(span.end.atZone(zone))}  ${names[id].orEmpty()}")
                        }
                    }
                    HorizontalDivider()
                }
                val ai = remember { WidgetConfigStore.getAiSettings(context) }
                if (ai.ready) ProposeOrder(listed.map { it.toSync() }, ask = { shownTasks ->
                    val at = Instant.now()
                    val events = runCatching { PhoneCalendar.events(context, at, at.plus(Duration.ofDays(7)), zone) }
                        .getOrDefault(emptyList())
                    val saved = runBlocking { db.tasteSettings() }
                    val note = tasteNote(saved)
                    val answer = ai.provider().complete(orderPrompt(shownTasks, events, at, zone, note), 400)
                    proposeOrder(answer, tasks.map { it.toSync() }, shownTasks, busyTime, hours, at, zone, note.isNotEmpty())
                }, decide = { offered, accepted ->
                    command {
                        if (accepted) offered.changes.forEach { (id, edit) -> repository.change(id, edit) }
                        db.remember(offered.choices(accepted))
                    }
                })
            } }
            movableRows(movable, heading = { heading ->
                Column {
                    Text(heading.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                    HorizontalDivider()
                }
            }) { id, handle -> listed.find { it.id == id }?.let { row(it, if (selecting) Modifier else handle) } }
            if (upcomingHere.isNotEmpty()) item("upcoming") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { showUpcoming = !showUpcoming }) { Text("Upcoming (${upcomingHere.size})") }
                if (showUpcoming) {
                    upcomingHere.forEach { task ->
                        val opens = stamp.format(Instant.ofEpochMilli(task.earliestStartEpochMillis).atZone(zone))
                            .takeIf { task.earliestStartEpochMillis > now.toEpochMilli() }
                        val waits = waiting[task.id]?.let { ids -> waitingWords(ids) { id -> tasks.find { it.id == id }?.title } }
                        val tap = if (selecting) Modifier.clickable { pick(task.id) } else Modifier.clickable { editing = task }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (selecting) PickBox(task.id in picked, "Select ${task.title}") { pick(task.id) }
                            Text(listOfNotNull(task.title, opens, waits).joinToString(" · "), Modifier.weight(1f).then(tap))
                        }
                        verdicts[task.id]?.takeIf { it.short || it.tight }?.let { fit ->
                            Text(fit.label(task.id) { id -> tasks.find { it.id == id }?.title },
                                color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                        if (verdicts[task.id]?.short == true) {
                            WaysOutButtons(task.id, limits[task.id], onWay = { way = it }, onBreakDown = { editing = task })
                        }
                        Row {
                            WaitsFor(task.toSync(), synced) { ids -> command { repository.setDependencies(task.id, ids) } }
                            TextButton(enabled = !busy, onClick = { deleting = task }) { Text("Delete") }
                        }
                    }
                }
            } }
            if (finished.isNotEmpty()) item("completed") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!allDone) TextButton(onClick = { showDone = !showDone }) { Text("Completed (${finished.size})") }
                if (showDone || allDone) finished.forEach { row(it) }
            } }
        }
        }
        if (options) ModalBottomSheet(onDismissRequest = { options = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PomodoroRow()
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(value = showSchedule, role = Role.Switch) {
                    showSchedule = it
                    prefs.edit().putBoolean("daySchedule", it).apply()
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Schedule for the day", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(checked = showSchedule, onCheckedChange = null)
            }
            val url = WidgetConfigStore.getFlowSavvyBaseUrl(context)
            val token = WidgetConfigStore.getFlowSavvyToken(context)
            if (url != null && token != null) {
                TextButton(enabled = !busy, onClick = {
                    imported = null
                    command {
                        val result = withContext(Dispatchers.IO) {
                            val client = FlowSavvyClient(url, token)
                            // Without lists or hours the tasks still come over.
                            val lists = runCatching { client.listLists() }.getOrDefault(org.json.JSONObject())
                            val hoursAnswer = runCatching { client.listSchedulingHours() }.getOrDefault(org.json.JSONObject())
                            val hourSets = runCatching { flowSavvyHours(hoursAnswer) }.getOrDefault(emptyMap())
                            importFromFlowSavvy(db, flowSavvyList(client), deleted = TaskSync.deletedIds(context, db), listNames = flowSavvyListNames(lists),
                                hoursById = hourSets, listHours = flowSavvyListHours(lists),
                                hourNames = flowSavvyHourNames(hoursAnswer))
                        }
                        imported = "Imported ${result.added}" +
                            (if (result.finished > 0) ", ${result.finished} done" else "") +
                            (if (result.filled > 0) ", ${result.filled} updated" else "") +
                            (if (result.unreadRepeats > 0) ", ${result.unreadRepeats} repeats not read" else "")
                    }
                }) { Text("Import from FlowSavvy") }
                imported?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            }
        }
    }
    if (adding || editing != null) {
        val task = editing
        val close = { adding = false; editing = null; after = null }
        val follows = tasks.find { it.id == after }
        // The panel shows the task as it is now; the form keeps it as opened.
        val live = tasks.find { it.id == task?.id }
        TaskDrawer(close) {
                TaskEditor(task, busy, past = past, onBadInput = {}, onClose = close,
                    spark = live?.takeIf { !it.completed && PhoneCloud.isOn(context) }?.let { current ->
                        { scope.launch { PhoneAsks.send(context, current.id, breakdown = true, estimate = true) }; Unit }
                    },
                    lists = tasks.mapNotNull { it.listName }.distinct().sorted(),
                    canBreakDown = PhoneCloud.isOn(context),
                    panel = live?.let { current -> @Composable {
                        TaskPanel(current, tasks, now, verdicts[current.id], timers[current.id], block, busy,
                            limit = limits[current.id], onLimit = { adding = false; editing = null; onOpenLimit(it) },
                            actions = object : TaskPanelActions {
                                override fun start() = command {
                                    TaskTimers.start(context, current.id)
                                    Pomodoro.started(context, repository, current.id)
                                }
                                override fun stop() = command {
                                    TaskTimers.stop(context, repository, current.id)
                                    Pomodoro.stopped(context, current.id)
                                }
                                override fun partDone() { portion = current }
                                override fun fixTime() { fixing = current }
                                override fun log15() = command {
                                    repository.recordProgress(current.id, Duration.ofMinutes(15).toMillis())
                                }
                                override fun nextBlock() = command { Pomodoro.next(context, repository) }
                                override fun addNext() { after = current.id; editing = null; adding = true }
                                override fun change(edit: (SyncTask) -> SyncTask) = command {
                                    repository.change(current.id, edit)
                                }
                                override fun undoBreakdown() = command {
                                    repository.unbreak(current.id, TaskSync.estimateBeforeBreakdown(context, current.id))
                                }
                                override fun finishItem(item: String) = command {
                                    // A running timer closes on this item and carries on with the next.
                                    if (current.id in TaskTimers.all(context)) {
                                        TaskTimers.stop(context, repository, current.id, part = "#$item")
                                        TaskTimers.start(context, current.id)
                                    }
                                    // Said outright: an undone or remade item carries "not done".
                                    repository.change(current.id) { it.withItem(item, "done" to true) }
                                }
                            },
                            extras = {
                                PhoneBreakdown(current.toSync(), repository)
                            })
                    } }, follows = follows, tasks = tasks) { draft ->
                    // The form stays, with what was typed, until the save has worked.
                    command {
                        val inView = view.newList
                        val options = if (task != null || inView == null) draft.options else {
                            val given = draft.options ?: TaskOptions()
                            given.copy(listName = given.listName?.takeIf(String::isNotBlank) ?: inView)
                        }
                        if (task == null) {
                            val made = repository.create(draft.title, draft.minutes * 60_000, System.currentTimeMillis(),
                                draft.deadlineEpochMillis, draft.priority, draft.recurrence, draft.kind, draft.estimateGuessed,
                                options)
                            // It may have been deleted while the form was open.
                            setWaits(repository, made.id, draft)
                            if (draft.breakDown) PhoneAsks.send(context, made.id, breakdown = true)
                        } else {
                            saveEdit(db, repository, task, draft, zone)
                        }
                        close()
                    }
                }
}
    }
    if (searching) SearchDialog(tasks.map { it.toSync() }, onDismiss = { searching = false }, onPick = { id ->
        searching = false
        editing = tasks.find { it.id == id }
    })
    crossing?.let { change ->
        val due = change.due ?: return@let
        CrossDueDialog(tasks.find { it.id == change.moved }?.title.orEmpty(), due,
            onChange = { move(change, change.withDue(zone)); crossing = null },
            onKeep = { move(change, change.changes); crossing = null },
            onCancel = { crossing = null; putBack++ })
    }
    val planned = Planned(tasks.map { it.toSync() }, hours, now, zone, busyTime)
    if (sweeping) SweepScreen(planned, verdicts, onWay = { way = it }, onClose = { sweeping = false })
    // After the sweep, so that it opens over it.
    way?.let { shownWay ->
        WayDialog(shownWay, planned, onClose = { way = null },
            onDeadline = { id, deadline -> command { repository.change(id) { it.copy(deadlineEpochMillis = deadline) } } },
            onDrop = { id -> command {
                TaskTimers.discard(context, id)
                Pomodoro.stopped(context, id)
                repository.delete(id)
            } },
            onOpenLimit = { sweeping = false; onOpenLimit(it) })
    }
    portion?.let { task ->
        val started = timers[task.id]
        SessionDialog("Part done", started?.let { (System.currentTimeMillis() - it) / 60_000 } ?: 0, askName = true,
            onDismiss = { portion = null }) { name, minutes ->
            portion = null
            command {
                TaskTimers.stop(context, repository, task.id, part = name, millis = minutes?.let { it * 60_000 })
                Pomodoro.stopped(context, task.id)
            }
        }
    }
    fixing?.let { task ->
        lastSession(task.spentJson)?.let { (entry, millis) ->
            SessionDialog("Last session", millis / 60_000, askName = false, onDismiss = { fixing = null }) { _, minutes ->
                fixing = null
                if (minutes != null) command { repository.fixSession(task.id, entry, minutes * 60_000) }
            }
        }
    }
    deleting?.let { task ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this task?") },
            text = { Text("\"${task.title}\" and its logged progress will be removed from this phone.") },
            confirmButton = {
                TextButton(onClick = { deleting = null; command {
                    TaskDeletion.delete(context, db, task.id)
                    if (editing?.id == task.id) editing = null
                } }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep") } },
        )
    }
    // Last, and a window of its own: an error cannot end up behind a sheet or the form.
    message?.let { text ->
        AlertDialog(
            onDismissRequest = { message = null },
            text = { Text(text, color = MaterialTheme.colorScheme.error) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
        )
    }
}

private val TaskSaver = Saver<OwnedTaskEntity?, String>(
    save = { it?.toSync()?.encode().orEmpty() },
    restore = { decodeTask(it)?.toEntity() },
)

/** "Dec 17, 10 PM". */
/** What a new task waits for; one deleted while the form was open is left out. */
private suspend fun setWaits(repository: OwnedTaskRepository, id: String, draft: TaskDraft) {
    val waits = draft.waitsFor.orEmpty().filter { repository.exists(it) }
    if (waits.isNotEmpty()) repository.setDependencies(id, waits)
}

/** Together, so a refused dependency leaves nothing half saved. */
private suspend fun saveEdit(
    db: LifeOpsDatabase, repository: OwnedTaskRepository, task: OwnedTaskEntity, draft: TaskDraft, zone: ZoneId,
) {
    db.withTransaction {
        repository.edit(task.id, draft.title, draft.minutes * 60_000, draft.deadlineEpochMillis,
            draft.priority, draft.recurrence, draft.kind, draft.estimateGuessed, draft.options,
            opened = openedForm(task, zone))
        val waits = draft.waitsFor
        if (waits != null) repository.setDependencies(task.id, waits)
    }
}

private fun shortStamp(at: Instant, zone: ZoneId): String {
    val local = at.atZone(zone)
    return DateTimeFormatter.ofPattern(if (local.minute == 0) "MMM d, h a" else "MMM d, h:mm a").format(local)
}

/** Minutes start as what the clock says; change them if the timer was left running.
 * [onSave] gets null minutes when they were not changed. */
@Composable
private fun SessionDialog(title: String, initial: Long, askName: Boolean, onDismiss: () -> Unit, onSave: (String, Long?) -> Unit) {
    var name by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("$initial") }
    val value = minutes.trim().toLongOrNull()?.takeIf { it in 0..MAX_LOG_MILLIS / 60_000 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (askName) OutlinedTextField(name, { name = it }, label = { Text("Part") }, singleLine = true)
                OutlinedTextField(minutes, { minutes = it }, label = { Text("Minutes") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(enabled = value != null, onClick = { onSave(name, value.takeIf { minutes != "$initial" }) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateButton(value: LocalDate?, empty: String, plain: Boolean = false, onPick: (LocalDate) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = @Composable { Text(value?.format(DateTimeFormatter.ofPattern("EEE MMM d")) ?: empty) }
    if (plain) TextButton(onClick = { open = true }) { label() } else OutlinedButton(onClick = { open = true }) { label() }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimeButton(value: LocalTime, plain: Boolean = false, onPick: (LocalTime) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = @Composable { Text(value.format(DateTimeFormatter.ofPattern("h:mm a"))) }
    if (plain) TextButton(onClick = { open = true }) { label() } else OutlinedButton(onClick = { open = true }) { label() }
    if (open) {
        val state = rememberTimePickerState(value.hour, value.minute)
        AlertDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = { onPick(LocalTime.of(state.hour, state.minute)); open = false }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
            text = { TimePicker(state) },
        )
    }
}
