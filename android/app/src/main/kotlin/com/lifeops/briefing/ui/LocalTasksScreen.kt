package com.lifeops.briefing.ui

import com.lifeops.briefing.ui.setAside
import java.time.LocalDate
import androidx.compose.ui.text.style.TextOverflow
import com.lifeops.briefing.pins.tagShown
import com.lifeops.briefing.pins.pinnedTasks
import com.lifeops.briefing.phonePerson
import com.lifeops.briefing.ui.PartsAsk
import com.lifeops.briefing.ui.PartsAskDialog
import androidx.compose.runtime.rememberUpdatedState
import com.lifeops.briefing.ui.LocalTags
import com.lifeops.briefing.ui.allTagNames
import com.lifeops.briefing.ui.colourOf
import java.time.temporal.ChronoUnit
import com.lifeops.briefing.calendar.CalEvent
import android.content.Intent
import com.lifeops.briefing.dayFrom
import com.lifeops.briefing.dayUntil
import com.lifeops.briefing.calendar.StandingPlan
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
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
import com.lifeops.briefing.TimerNotice
import com.lifeops.briefing.MAX_LOG_MILLIS
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.toSync
import com.lifeops.briefing.availability.isAvailable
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
import androidx.compose.material.icons.filled.Search
import com.lifeops.briefing.ai.provider
import com.lifeops.briefing.ai.proposeOrder
import com.lifeops.briefing.ai.orderPrompt
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.views.PartTaskViews
import com.lifeops.briefing.views.SavedView
import com.lifeops.briefing.views.offeredViews
import com.lifeops.briefing.views.savedViews
import kotlinx.coroutines.flow.map

/** Local task commands are deliberately separate from the connected calendar until migration is reviewed. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LocalTasksScreen(
    open: String? = null,
    onOpenLimit: (Limit) -> Unit = {},
    view: TaskView = TaskView.All,
    /** Shows another view: the tags and filters are chosen here. */
    onView: (TaskView) -> Unit = {},
    onEditTags: () -> Unit = {},
    onOpenGoal: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val knownTags = LocalTags.current
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val repository = remember(db) { OwnedTaskRepository(db) }
    val stored by db.ownedTaskDao().observeAll().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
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
    // The built-in or saved view shown instead of the list, by id.
    var chosenView by rememberSaveable(view.key) { mutableStateOf<String?>(null) }
    var selecting by remember(view, chosenView) { mutableStateOf(false) }
    var picked by remember(view, chosenView) { mutableStateOf(emptySet<String>()) }
    var searching by remember { mutableStateOf(false) }
    // A drag waiting for the answer about the due date.
    var crossing by remember { mutableStateOf<Crossing?>(null) }
    var putBack by remember { mutableStateOf(0) }
    var way by remember { mutableStateOf<Way?>(null) }
    var sweeping by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    var message by remember { mutableStateOf<String?>(null) }
    // The rows as they are on screen, which a Shift click picks a run of.
    val order = remember { mutableListOf<String>() }
    var anchor by remember(view, chosenView) { mutableStateOf<String?>(null) }
    val partsAsk = remember { PartsAsk() }
    val everyTask by rememberUpdatedState(stored)
    val deletion = remember {
        DeleteOffer(snackbar, scope, ask = { ids, go ->
            partsAsk.before(ids, everyTask.map { it.toSync() }, "Delete", go)
        }) { id ->
            try {
                TaskDeletion.delete(context, db, id)
                localTasksChanged(context)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "Couldn't delete the task." }
        }
    }
    // A task being deleted is gone from the screen while Undo is offered.
    val present = stored.filter { it.id !in deletion.hidden }
    // A switched-off routine, or one skipped today, is not listed.
    val tasks = present.filterNot { it.toSync().setAside(LocalDate.now()) }
    LaunchedEffect(present, toOpen) {
        present.firstOrNull { it.id == toOpen }?.let {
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

    fun here(task: OwnedTaskEntity) = view.holds(task.tags, task.completed)

    /** Deleting is offered back; every other way out shows what it would do first. */
    fun choose(chosen: Way) {
        if (chosen !is Way.Delete) way = chosen
        else tasks.find { it.id == chosen.id }?.let { deletion.offer(it.id, deletedWords(it.toSync())) }
    }

    fun move(change: Crossing, changes: Map<String, (SyncTask) -> SyncTask>) = command {
        changes.forEach { (id, edit) -> repository.change(id, edit) }
        db.remember(listOfNotNull(change.choice))
    }

    fun bulk(action: Bulk) {
        if (busy) return
        val all = tasks.map { it.toSync() }
        val ids = tasks.map { it.id }.filter { it in picked }
        // Offered back, as deleting one row is.
        if (action == Bulk.Delete) {
            deletion.offerAll(ids, deletedWords(all.filter { it.id in ids }))
            selecting = false
            picked = emptySet()
            return
        }
        fun run() = command {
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
        if (action == Bulk.Complete) partsAsk.before(ids, all, "Finish") { run() } else run()
        selecting = false
        picked = emptySet()
    }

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

    /** Ticking offers to take it back. */
    fun markDone(id: String, done: Boolean) = command {
        TaskCompletion.set(context, db, id, done)
        val title = tasks.find { it.id == id }?.title
        if (done && title != null) scope.launch {
            snackbar.offerUndo(title) {
                TaskCompletion.set(context, db, id, false)
                localTasksChanged(context)
            }
        }
    }
    fun setDone(id: String, done: Boolean) {
        if (!done) markDone(id, false)
        else partsAsk.before(listOf(id), stored.map { it.toSync() }, "Finish") { markDone(id, true) }
    }
    PartsAskDialog(partsAsk)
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

    val settings by remember(db) { db.hourSettingDao().observeAll().map { rows -> rows.associate { it.key to it.value } } }
        .collectAsState(initial = emptyMap<String, String>())
    val offered = remember(settings) { offeredViews(savedViews(settings)) }
    val custom = offered.find { it.id == chosenView }
    // The view's own groups and order, the same here as on the computer and in MCP.
    val groups = custom?.let {
        PartTaskViews(DefaultPartRules, hours.sets.prefer).apply(it, tasks.map { task -> task.toSync() }, now, zone)
    }
    val inCustom = groups?.flatMap { it.tasks }?.distinctBy { it.id }
    val anyHere = inCustom?.isNotEmpty() ?: tasks.any(::here)

    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = { Text(custom?.name ?: view.title) }, actions = {
                IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, contentDescription = "Search") }
                if (!selecting && anyHere) TextButton(onClick = { selecting = true }) { Text("Select") }
                if (!selecting && sweepTasks(tasks.map { it.toSync() }, verdicts, now).isNotEmpty()) {
                    TextButton(onClick = { sweeping = true }) { Text("Sweep") }
                }
                IconButton(onClick = { options = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Options") }
            })
        },
        floatingActionButton = {
            AddFab("Add a task", { adding = true })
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
        val viewed = inCustom?.let { list -> owned(list) }
        val onPage = viewed ?: (listed.filter(::here) + upcomingHere + finished.takeIf { showDone || allDone }.orEmpty())
        val movable = rememberMovableRows(sections.rows, listState, putBack) { drop ->
            val change = crossing(sections.listed, drop, System.currentTimeMillis())
            if (change.due == null) move(change, change.changes) else crossing = change
        }
        @Composable
        fun row(task: OwnedTaskEntity, handle: Modifier = Modifier, later: Boolean = false) = key(task.id) {
            val fit = verdicts[task.id]
            val due = task.deadlineEpochMillis?.let(Instant::ofEpochMilli)
            val opens = task.earliestStartEpochMillis.takeIf { later && it > now.toEpochMilli() }
            val status = fit?.takeIf { !task.completed && (it.short || it.tight) }
                ?.label(task.id) { id -> tasks.find { it.id == id }?.title }
            SwipeRow(handle, onDone = if (task.completed || later || selecting) null else ({ setDone(task.id, true) })) {
                TaskLine(
                    title = task.title,
                    done = task.completed,
                    due = due?.let { "Due " + shortStamp(it, zone) },
                    tone = dueTone(task.completed, task.deadlineEpochMillis, now.toEpochMilli(), fit, hours.sets.bufferDays),
                    duration = rowDuration(task.toSync()),
                    rest = listOfNotNull(
                        // First, next to the dot of their colour.
                        task.tags.filter { chosenView != null || it != (view as? TaskView.Named)?.name }
                            .joinToString(" ") { "#$it" }.takeIf { it.isNotEmpty() },
                        // Why it is listed apart: not yet, or not until something else.
                        opens?.let { "Later: opens " + shortStamp(Instant.ofEpochMilli(it), zone) },
                        blockedWords(task.toSync(), synced),
                        "Timing".takeIf { task.id in timers },
                        "Lingering".takeIf { lingering(task) },
                    ).joinToString(" · "),
                    warning = status,
                    // Work that cannot be started yet cannot be finished either.
                    enabled = !busy && !later,
                    onToggle = { setDone(task.id, !task.completed) },
                    onOpen = { editing = task },
                    colour = knownTags.colourOf(task.tags) ?: colourArgb(task.colour),
                    selecting = selecting,
                    selected = task.id in picked,
                    onSelect = { pick(task.id) },
                    onRange = { pickTo(task.id) },
                    fix = rowFix(task.toSync(), fit, limits[task.id], status, ::choose, { editing = task }, onOpenLimit),
                )
            }
        }
        val rowIds = (viewed ?: (listed.filter(::here) + upcomingHere.takeIf { showUpcoming }.orEmpty() +
            finished.takeIf { showDone || allDone }.orEmpty())).map { it.id }
        order.clear()
        order.addAll(rowIds)
        Column(Modifier.fillMaxSize().padding(padding)) {
        ViewChips(view, allTagNames(synced).filter { tagShown(settings, it) }, { chosenView = null; onView(it) }, onEditTags,
            offered, custom?.id, pinnedTasks(settings, synced), synced, onOpenGoal) { chosenView = it }
        if (selecting) SelectionBar(picked.count { id -> tasks.any { it.id == id } }, allTagNames(synced), !busy,
            onSelectAll = { picked = onPage.mapTo(HashSet()) { it.id } }, onBulk = { bulk(it) },
            onClose = { selecting = false; picked = emptySet() })
        // The list ends above the add button, so the button never covers a row.
        LazyColumn(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, bottom = 88.dp), listState,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item("summary") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RiskBanner(Planned(synced, hours, now, zone, busyTime), verdicts,
                    "Calendar not counted".takeIf { !PhoneCalendar.isOn(context) || !PhoneCalendar.hasPermission(context) },
                    onWay = ::choose, onDone = { setDone(it, true) }, listed = rowIds.toSet())
                if (if (custom == null) tasks.none(::here) else !anyHere) Text(if (tasks.isEmpty()) "No tasks yet." else "Nothing here.")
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
                if (custom == null && ai.ready) ProposeOrder(listed.map { it.toSync() }, ask = { shownTasks ->
                    val at = Instant.now()
                    val events = runCatching { PhoneCalendar.events(context, at, at.plus(Duration.ofDays(7)), zone) }
                        .getOrDefault(emptyList())
                    val person = runBlocking { phonePerson(context, db) }
                    val answer = ai.provider().complete(
                        orderPrompt(shownTasks, tasks.map { it.toSync() }, events, hours, at, zone, person), 400)
                    proposeOrder(answer, tasks.map { it.toSync() }, shownTasks, busyTime, hours, at, zone, tasteNote(person.settings).isNotEmpty())
                }, decide = { offered, accepted ->
                    command {
                        if (accepted) offered.changes.forEach { (id, edit) -> repository.change(id, edit) }
                        db.remember(offered.choices(accepted))
                    }
                })
            } }
            if (custom == null) {
                movableRows(movable, heading = { heading ->
                    Column {
                        Text(heading.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                        HorizontalDivider()
                    }
                }) { id, handle -> listed.find { it.id == id }?.let { row(it, if (selecting) Modifier else handle) } }
                if (upcomingHere.isNotEmpty()) item("upcoming") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { showUpcoming = !showUpcoming }) { Text("Upcoming (${upcomingHere.size})") }
                    if (showUpcoming) {
                        upcomingHere.forEach { row(it, later = true) }
                    }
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
                    owned(group.tasks).forEach {
                        row(it, later = !it.completed && !it.isAvailable(now.toEpochMilli(), waiting))
                    }
                } }
            }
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
                            // Without lists (tags here) or hours the tasks still come over.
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
        TaskEditorHost(editing, tasks, now, verdicts, limits,
            onDelete = { deletion.offer(it.id, deletedWords(it.toSync())) },
            follows = tasks.find { it.id == after }, inTag = view.newTag,
            // The next one waits for this one, so it lands in Upcoming.
            onAddNext = { after = it; editing = null; adding = true; showUpcoming = true },
            onOpenLimit = { adding = false; editing = null; onOpenLimit(it) },
            onClose = { adding = false; editing = null; after = null })
    }
    if (searching) {
        // A month back and a year ahead of the phone's calendars; empty until they are shown.
        val events by produceState(emptyList<CalEvent>()) {
            value = withContext(Dispatchers.IO) {
                val today = Instant.now()
                PhoneCalendar.occurrences(context, today.minus(30, ChronoUnit.DAYS), today.plus(365, ChronoUnit.DAYS))
            }
        }
        // Every tag, the hidden ones too.
        val places = allTagNames(tasks.map { it.toSync() }).map { name ->
            name to { searching = false; chosenView = null; onView(TaskView.Named(name)) }
        }
        SearchDialog(tasks.map { it.toSync() }, onDismiss = { searching = false }, places = places, events = events, onEvent = { event ->
            searching = false
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, PhoneCalendar.viewUri(event))) }
                .onFailure { message = "No app to open the event." }
        }, onPick = { id ->
            searching = false
            editing = tasks.find { it.id == id }
        })
    }
    crossing?.let { change ->
        val due = change.due ?: return@let
        CrossDueDialog(tasks.find { it.id == change.moved }?.title.orEmpty(), due,
            onChange = { move(change, change.withDue(zone)); crossing = null },
            onKeep = { move(change, change.changes); crossing = null },
            onCancel = { crossing = null; putBack++ })
    }
    val planned = Planned(tasks.map { it.toSync() }, hours, now, zone, busyTime)
    if (sweeping) SweepScreen(planned, verdicts, onWay = ::choose, onClose = { sweeping = false }, host = snackbar)
    // After the sweep, so that it opens over it.
    way?.let { shownWay ->
        WayDialog(shownWay, planned, onClose = { way = null },
            onDeadline = { id, deadline -> command { repository.change(id) { it.copy(deadlineEpochMillis = deadline) } } },
            onOpenLimit = { sweeping = false; onOpenLimit(it) })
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

/** The task views, the pinned tasks with their steps done, one chip for each tag, and the
 * built-in and saved views. */
@Composable
private fun ViewChips(
    view: TaskView, tags: List<String>, onView: (TaskView) -> Unit, onEditTags: () -> Unit,
    offered: List<SavedView>, chosen: String?, pinned: List<SyncTask>, tasks: List<SyncTask>,
    onOpenGoal: (String) -> Unit, onChoose: (String?) -> Unit,
) {
    val colours = LocalTags.current
    // The tag being shown stays, even once nothing carries it.
    val named = (tags + listOfNotNull((view as? TaskView.Named)?.name)).distinct()
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val views = listOf(TaskView.All, TaskView.Inbox) + named.map { TaskView.Named(it) } + TaskView.Completed
        views.forEachIndexed { index, shown ->
            if (index == 2) PinnedChips(pinned, tasks, onOpenGoal)
            FilterChip(selected = chosen == null && view == shown, onClick = { onView(shown) }, label = { Text(shown.title) },
                leadingIcon = (shown as? TaskView.Named)?.let { tag ->
                    { Box(Modifier.size(10.dp).background(androidx.compose.ui.graphics.Color(colours.colourOf(listOf(tag.name)) ?: 0xFF9E9E9EL), CircleShape)) }
                })
        }
        offered.forEach { saved ->
            // Pressing the chosen one goes back to the list.
            FilterChip(selected = saved.id == chosen, onClick = { onChoose(saved.id.takeIf { it != chosen }) },
                label = { Text(saved.name) })
        }
        FilterChip(selected = false, onClick = onEditTags, label = { Text("Edit tags") })
    }
}

@Composable
private fun PinnedChips(pinned: List<SyncTask>, tasks: List<SyncTask>, onOpenGoal: (String) -> Unit) =
    pinned.forEach { task ->
        val goal = goalOf(task.id, tasks, System.currentTimeMillis())
        val progress = goal?.takeIf { it.steps > 0 }?.let { " ${it.done.size}/${it.steps}" }.orEmpty()
        FilterChip(selected = false, onClick = { onOpenGoal(task.id) }, label = {
            Row {
                Text(task.title, Modifier.widthIn(max = 180.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(progress)
            }
        })
    }

internal val TaskSaver = Saver<OwnedTaskEntity?, String>(
    save = { it?.toSync()?.encode().orEmpty() },
    restore = { decodeTask(it)?.toEntity() },
)

/** "Dec 17, 10 PM". */
private fun shortStamp(at: Instant, zone: ZoneId): String {
    val local = at.atZone(zone)
    return DateTimeFormatter.ofPattern(if (local.minute == 0) "MMM d, h a" else "MMM d, h:mm a").format(local)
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
internal fun TimeButton(value: LocalTime?, plain: Boolean = false, onPick: (LocalTime) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = @Composable { Text(value?.format(DateTimeFormatter.ofPattern("h:mm a")) ?: "Time") }
    if (plain) TextButton(onClick = { open = true }) { label() } else OutlinedButton(onClick = { open = true }) { label() }
    if (open) {
        val state = rememberTimePickerState((value?.hour ?: 17), (value?.minute ?: 0))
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
