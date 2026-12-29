package com.lifeops.briefing.ui

import com.lifeops.briefing.calendar.DAY_FROM
import com.lifeops.briefing.calendar.DAY_UNTIL
import com.lifeops.briefing.calendar.todayPlan
import com.lifeops.briefing.data.ownedLimits
import com.lifeops.briefing.scheduling.Limit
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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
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
import com.lifeops.briefing.taste.choiceFrom
import com.lifeops.briefing.taste.Decided
import com.lifeops.briefing.ai.provider
import com.lifeops.briefing.ai.proposeOrder
import com.lifeops.briefing.ai.orderPrompt

/** Local task commands are deliberately separate from the connected calendar until migration is reviewed. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LocalTasksScreen(open: String? = null, onOpenLimit: (Limit) -> Unit = {}) {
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
    var shownList by remember { mutableStateOf<String?>(null) }
    var way by remember { mutableStateOf<Way?>(null) }
    var sweeping by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    // Null while not searching.
    var query by rememberSaveable { mutableStateOf<String?>(null) }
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
        if (!showSchedule || (!hasHours && from >= until)) null else todayPlan(
            tasks.map { it.toSync() }, busyTime, hours, now, zone,
            if (hasHours) DAY_FROM else from, if (hasHours) DAY_UNTIL else until,
        )
    }

    BackHandler(enabled = query != null) { query = null }

    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = {
                val searched = query
                if (searched == null) Text("Tasks")
                else SearchField(searched, { query = it }, { query = null }, Modifier.fillMaxWidth().padding(end = 8.dp))
            }, actions = {
                if (query == null && sweepTasks(tasks.map { it.toSync() }, verdicts, now).isNotEmpty()) {
                    TextButton(onClick = { sweeping = true }) { Text("Sweep") }
                }
                if (query == null) IconButton(onClick = { query = "" }) {
                    Icon(Icons.Default.Search, contentDescription = "Search")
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
        val (available, upcoming) = tasks.partition { it.completed || it.isAvailable(now.toEpochMilli(), waiting) }
        val (open, done) = ownedInOrder(tasks, verdicts).filter { task -> available.any { it.id == task.id } }
            .partition { !it.completed }
        val lists = tasks.mapNotNull { it.listName }.distinct().sorted()
        val inList = shownList?.takeIf { it in lists }
        fun lingering(task: OwnedTaskEntity) = isLingering(task.deadlineEpochMillis,
            task.earliestStartEpochMillis, task.completed, now.toEpochMilli())
        fun here(task: OwnedTaskEntity) = inList == null || task.listName == inList
        val headings = listOf(2 to "Do ASAP", 1 to "High priority", 0 to "Normal")
        // Every open task, headed by priority, whatever list is shown: moves are worked out over all.
        val listed = headings.flatMap { (group, _) -> open.filter { listGroup(it.priority) == group } }
        val rows = headings.flatMap { (group, title) ->
            val under = listed.filter { listGroup(it.priority) == group && here(it) }
            if (under.isEmpty()) emptyList()
            else listOf(ListRow.Heading(group, title)) + under.map { ListRow.Open(it.id) }
        }
        val finished = done.filter(::here)
        val movable = rememberMovableRows(rows, listState) { drop ->
            val changes = moveChanges(listed.map { it.toSync() }, drop.moved, drop.above, drop.below, drop.group)
            val choice = choiceFrom(Decided.MOVED, drop.moved, listed.map { it.toSync() },
                reordered(listed.map { it.id }, drop.moved, drop.above, drop.below), System.currentTimeMillis())
            command {
                changes.forEach { (id, edit) -> repository.change(id, edit) }
                db.remember(listOfNotNull(choice))
            }
        }
        @Composable
        fun row(task: OwnedTaskEntity, handle: Modifier = Modifier, later: Boolean = false) = key(task.id) {
            val fit = verdicts[task.id]
            val due = task.deadlineEpochMillis?.let(Instant::ofEpochMilli)
            val late = !task.completed && (fit?.short == true || due?.isBefore(now) == true)
            SwipeRow(handle, onDone = if (task.completed || later) null else ({ setDone(task.id, true) })) {
                TaskRow(
                    title = task.title,
                    done = task.completed,
                    due = due?.let { "Due " + shortStamp(it, zone) },
                    late = late,
                    rest = listOfNotNull(
                        durationWords(task.remainingDurationMillis).takeIf { !task.completed },
                        task.listName.takeIf { inList == null },
                        "Timing".takeIf { task.id in timers },
                        "Lingering".takeIf { lingering(task) },
                    ).joinToString(" · "),
                    warning = fit?.takeIf { !task.completed && (it.short || it.tight) }
                        ?.label(task.id) { id -> tasks.find { it.id == id }?.title },
                    ways = fit?.takeIf { !task.completed && it.short }?.let { {
                        WaysOutButtons(task.id, limits[task.id], onWay = { way = it }, onBreakDown = { editing = task })
                    } },
                    // Work that cannot be started yet cannot be finished either.
                    enabled = !busy && !later,
                    onToggle = { setDone(task.id, !task.completed) },
                    onOpen = { editing = task },
                )
            }
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp), listState,
            // Room for the add button.
            contentPadding = PaddingValues(bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val searched = query
            if (searched != null) {
                // Everything, whatever list is shown or when it opens: open ones first, then finished.
                val (unfinished, completed) = ownedInOrder(tasks, verdicts)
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
            item("summary") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                WeekLine(Planned(synced, hours, now, zone, busyTime), verdicts)
                if (verdicts.isNotEmpty()) {
                    val short = verdicts.values.count { it.short }
                    Text(
                        if (short == 0) "Everything with a deadline fits." else "Not enough time for $short of ${verdicts.size}.",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (short == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    )
                    if (!PhoneCalendar.isOn(context) || !PhoneCalendar.hasPermission(context)) {
                        Text("Calendar not counted", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (tasks.isEmpty()) Text("No tasks yet.")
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
                if (lists.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = inList == null, onClick = { shownList = null }, label = { Text("All") })
                        lists.forEach { name ->
                            FilterChip(selected = inList == name, onClick = { shownList = name }, label = { Text(name) })
                        }
                    }
                }
            } }
            movableRows(movable, heading = { heading ->
                Column {
                    Text(heading.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                    HorizontalDivider()
                }
            }) { id, handle -> listed.find { it.id == id }?.let { row(it, handle) } }
            if (upcoming.isNotEmpty()) item("upcoming") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { showUpcoming = !showUpcoming }) { Text("Upcoming (${upcoming.size})") }
                if (showUpcoming) {
                    upcoming.sortedBy { it.earliestStartEpochMillis }.forEach { task ->
                        val opens = stamp.format(Instant.ofEpochMilli(task.earliestStartEpochMillis).atZone(zone))
                            .takeIf { task.earliestStartEpochMillis > now.toEpochMilli() }
                        val waits = waiting[task.id]?.let { ids -> waitingWords(ids) { id -> tasks.find { it.id == id }?.title } }
                        Text(listOfNotNull(task.title, opens, waits).joinToString(" · "),
                            Modifier.fillMaxWidth().clickable { editing = task })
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
                TextButton(onClick = { showDone = !showDone }) { Text("Completed (${finished.size})") }
                if (showDone) finished.forEach { row(it) }
            } }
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
        Dialog(onDismissRequest = close,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Surface(Modifier.fillMaxSize()) {
                // Above the keyboard, so the form's button stays in reach.
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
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
                                override fun setDone(done: Boolean) = setDone(current.id, done)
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
                                override fun delete() { deleting = current }
                                override fun nextBlock() = command { Pomodoro.next(context, repository) }
                                override fun setDependencies(ids: List<String>) = command {
                                    repository.setDependencies(current.id, ids)
                                }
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
                    } }, follows = follows) { draft ->
                    // The form stays, with what was typed, until the save has worked.
                    command {
                        if (task == null) {
                            val made = repository.create(draft.title, draft.minutes * 60_000, System.currentTimeMillis(),
                                draft.deadlineEpochMillis, draft.priority, draft.recurrence, draft.kind, draft.estimateGuessed,
                                draft.options)
                            // It may have been deleted while the form was open.
                            after?.takeIf { repository.exists(it) }?.let { repository.setDependencies(made.id, listOf(it)) }
                            if (draft.breakDown) PhoneAsks.send(context, made.id, breakdown = true)
                        } else {
                            repository.edit(task.id, draft.title, draft.minutes * 60_000, draft.deadlineEpochMillis,
                                draft.priority, draft.recurrence, draft.kind, draft.estimateGuessed, draft.options,
                                opened = openedForm(task, zone))
                        }
                        close()
                    }
                }
                }
            }
        }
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
                    TaskTimers.discard(context, task.id)
                    Pomodoro.stopped(context, task.id)
                    repository.delete(task.id)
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

/** The part of the day the Tasks screen's schedule and the calendar plan in
 * when no scheduling hours say otherwise. */
internal fun dayFrom(context: Context): LocalTime = dayTime(context, "dayFrom", DAY_FROM)

internal fun dayUntil(context: Context): LocalTime = dayTime(context, "dayUntil", DAY_UNTIL)

private fun dayTime(context: Context, key: String, default: LocalTime): LocalTime = LocalTime.ofSecondOfDay(
    context.getSharedPreferences("planning", Context.MODE_PRIVATE).getInt(key, default.toSecondOfDay()).toLong(),
)
