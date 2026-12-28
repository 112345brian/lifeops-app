package com.lifeops.briefing.ui

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.sync.decodeTask
import com.lifeops.briefing.sync.encode
import com.lifeops.briefing.toEntity
import com.lifeops.briefing.TaskSync
import java.time.LocalTime
import com.lifeops.briefing.scheduling.dayPlan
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
import com.lifeops.briefing.leftLabel
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.shownMinutes
import com.lifeops.briefing.TimerNotice
import com.lifeops.briefing.MAX_LOG_MILLIS
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.Learning
import com.lifeops.briefing.toSync
import com.lifeops.briefing.availability.isAvailable
import com.lifeops.briefing.availability.waitingWords
import com.lifeops.briefing.withItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.lifeops.briefing.scheduling.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

/** Local task commands are deliberately separate from the connected calendar until migration is reviewed. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LocalTasksScreen(open: String? = null) {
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
    var hoursPerDay by remember { mutableStateOf(prefs.getInt("hoursPerDay", 3)) }
    var showSchedule by remember { mutableStateOf(prefs.getBoolean("daySchedule", false)) }
    var from by remember { mutableStateOf(LocalTime.ofSecondOfDay(prefs.getInt("dayFrom", 9 * 3600).toLong())) }
    var until by remember { mutableStateOf(LocalTime.ofSecondOfDay(prefs.getInt("dayUntil", 17 * 3600).toLong())) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    var openId by remember { mutableStateOf(open) }
    var showDone by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var shownList by remember { mutableStateOf<String?>(null) }
    var showUpcoming by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val tick = rememberTimerTick(context)
    val timers = remember(tick, busy) { TaskTimers.all(context) }
    val block = remember(tick, busy) { Pomodoro.current(context) }
    LaunchedEffect(timers) { TimerNotice.sync(context) }
    val past = remember(tasks) { tasks.map { it.toPast() } }
    var portion by remember { mutableStateOf<OwnedTaskEntity?>(null) }
    var fixing by remember { mutableStateOf<OwnedTaskEntity?>(null) }
    val learning = remember(tasks) { Learning(tasks.map { it.toSync() }) }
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

    // One set of verdicts, so the list and a task's sheet cannot disagree.
    val now = Instant.now()
    val lastDeadline = tasks.filter { !it.completed }.mapNotNull { it.deadlineEpochMillis }.maxOrNull()
    // Up to a year of calendar: read off the main thread.
    val busyTime by produceState(emptyList<TimeSpan>(), lastDeadline, showSchedule) {
        value = withContext(Dispatchers.IO) {
            val endOfToday = LocalDate.now().plusDays(1).atStartOfDay(zone).toInstant()
            PhoneCalendar.busy(context, now, maxOf(endOfToday, lastDeadline?.let(Instant::ofEpochMilli) ?: endOfToday))
        }
    }
    val hours = rememberPlanningHours().copy(perDay = Duration.ofHours(hoursPerDay.toLong()))
    val verdicts = ownedFits(tasks, hours, now, zone, busyTime)

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(title = { Text("Tasks") }, actions = {
                IconButton(onClick = { options = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Options") }
            })
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { adding = true }, containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary) { Icon(Icons.Default.Add, contentDescription = "Add a task") }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Work not yet available or waiting is listed apart, but a deadline it cannot meet is still counted.
            val waiting = ownedWaiting(tasks)
            val synced = tasks.map { it.toSync() }
            val (available, upcoming) = tasks.partition { it.completed || it.isAvailable(now.toEpochMilli(), waiting) }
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
            val ordered = available.sortedWith(ownedTaskOrder(verdicts))
            val lists = tasks.mapNotNull { it.listName }.distinct().sorted()
            val inList = shownList?.takeIf { it in lists }
            fun lingering(task: OwnedTaskEntity) = isLingering(task.deadlineEpochMillis,
                task.earliestStartEpochMillis, task.completed, now.toEpochMilli())
            if (showSchedule) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TimeButton(from) { from = it; prefs.edit().putInt("dayFrom", it.toSecondOfDay()).apply() }
                    TimeButton(until) { until = it; prefs.edit().putInt("dayUntil", it.toSecondOfDay()).apply() }
                }
                if (from >= until) {
                    Text("The end of the day must be after its start.", color = MaterialTheme.colorScheme.error)
                } else {
                    val today = LocalDate.now()
                    // Waiting work is included: it can follow what it waits for the same day.
                    val blocks = dayPlan(
                        tasks.filter { isAvailable(it.earliestStartEpochMillis, now.toEpochMilli()) }
                            .sortedWith(ownedTaskOrder(verdicts))
                            .filter { !it.completed && it.remainingDurationMillis > 0 && (!lingering(it) || it.id in verdicts) }
                            .map { it.toDue(Instant.MAX, waiting[it.id].orEmpty()) },
                        TimeSpan(today.atTime(from).atZone(zone).toInstant(), today.atTime(until).atZone(zone).toInstant()),
                        now,
                        busyTime,
                        zone,
                        hours.sets,
                    )
                    if (blocks.isEmpty()) Text("Nothing to schedule in the rest of today.")
                    val names = tasks.associate { it.id to it.title }
                    val clock = DateTimeFormatter.ofPattern("h:mm a")
                    blocks.forEach { (id, span) ->
                        Text("${clock.format(span.start.atZone(zone))} – ${clock.format(span.end.atZone(zone))}  ${names[id]}")
                    }
                }
                HorizontalDivider()
            }
            if (lists.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = inList == null, onClick = { shownList = null }, label = { Text("All") })
                    lists.forEach { name ->
                        FilterChip(selected = inList == name, onClick = { shownList = name }, label = { Text(name) })
                    }
                }
            }
            val shown = ordered.filter { inList == null || it.listName == inList }
            @Composable
            fun row(task: OwnedTaskEntity) = key(task.id) {
                val fit = verdicts[task.id]
                val due = task.deadlineEpochMillis?.let(Instant::ofEpochMilli)
                val late = !task.completed && (fit?.short == true || due?.isBefore(now) == true)
                SwipeRow(onDone = if (task.completed) null else ({ command { TaskCompletion.set(context, db, task.id, true) } })) {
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
                        enabled = !busy,
                        onToggle = { command { TaskCompletion.set(context, db, task.id, !task.completed) } },
                        onOpen = { openId = task.id },
                    )
                }
            }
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
                if (showUpcoming) {
                    upcoming.sortedBy { it.earliestStartEpochMillis }.forEach { task ->
                        val opens = stamp.format(Instant.ofEpochMilli(task.earliestStartEpochMillis).atZone(zone))
                            .takeIf { task.earliestStartEpochMillis > now.toEpochMilli() }
                        val waits = waiting[task.id]?.let { ids -> waitingWords(ids) { id -> tasks.find { it.id == id }?.title } }
                        Text(listOfNotNull(task.title, opens, waits).joinToString(" · "))
                        verdicts[task.id]?.takeIf { it.short || it.tight }?.let { fit ->
                            Text(fit.label(task.id) { id -> tasks.find { it.id == id }?.title },
                                color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                        Row {
                            TextButton(enabled = !busy, onClick = { editing = task }) { Text("Edit") }
                            WaitsFor(task.toSync(), synced) { ids -> command { repository.setDependencies(task.id, ids) } }
                            TextButton(enabled = !busy, onClick = { deleting = task }) { Text("Delete") }
                        }
                    }
                }
            }
            val finished = shown.filter { it.completed }
            if (finished.isNotEmpty()) {
                TextButton(onClick = { showDone = !showDone }) { Text("Completed (${finished.size})") }
                if (showDone) finished.forEach { row(it) }
            }
            // Room for the add button.
            Spacer(Modifier.height(88.dp))
        }
        if (options) ModalBottomSheet(onDismissRequest = { options = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Hours a day you can give these", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 2, 3, 4, 6).forEach { hours ->
                    FilterChip(selected = hoursPerDay == hours, label = { Text("$hours h") }, onClick = {
                        hoursPerDay = hours
                        prefs.edit().putInt("hoursPerDay", hours).apply()
                        // Alarms, reminders and the calendar all count these hours.
                        scope.launch { localTasksChanged(context) }
                    })
                }
            }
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
        tasks.find { it.id == openId }?.let { task ->
            val synced = tasks.map { it.toSync() }
            fun lingering(task: OwnedTaskEntity) = isLingering(task.deadlineEpochMillis,
                task.earliestStartEpochMillis, task.completed, now.toEpochMilli())
            ModalBottomSheet(onDismissRequest = { openId = null }) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(task.title, style = MaterialTheme.typography.titleMedium)
                        Text(if (task.completed) "Done" else leftLabel(task.estimatedDurationMillis, task.spentDurationMillis, task.remainingDurationMillis),
                            style = MaterialTheme.typography.bodySmall)
                        if (lingering(task)) Text("Lingering", style = MaterialTheme.typography.bodySmall)
                        if (shownMinutes(task.spentDurationMillis) > 0) {
                            Text("${durationWords(task.spentDurationMillis)} spent", style = MaterialTheme.typography.bodySmall)
                        }
                        val started = timers[task.id]
                        block?.takeIf { it.task == task.id }?.let {
                            val until = DateTimeFormatter.ofPattern("h:mm a").format(Instant.ofEpochMilli(it.endsAt).atZone(zone))
                            val over = !it.working && now.toEpochMilli() >= it.endsAt
                            Text(if (over) "Break over" else "${if (it.working) "Break at" else "Break until"} $until",
                                style = MaterialTheme.typography.bodySmall)
                            if (!it.working) {
                                TextButton(enabled = !busy, onClick = { command { Pomodoro.next(context, repository) } }) {
                                    Text(if (over) "Start" else "Start now")
                                }
                            }
                        }
                        started?.let {
                            Text("Timing since ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall)
                        }
                        listOfNotNull(task.listName, task.kind).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                        TaskDetailsSummary(task.colour, task.location, task.notes)
                        repeatLabel(task.recurrenceJson)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        verdicts[task.id]?.let { fit ->
                            Text(fit.label(task.id) { id -> tasks.find { it.id == id }?.title }, style = MaterialTheme.typography.titleSmall,
                                color = if (fit.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                        val shared = task.toSync()
                        TaskBreakdown(shared, learning.plan(shared),
                            change = { edit -> command { repository.change(task.id, edit) } },
                            finish = { item ->
                                command {
                                    // A running timer closes on this item and carries on with the next.
                                    if (task.id in TaskTimers.all(context)) {
                                        TaskTimers.stop(context, repository, task.id, part = "#$item")
                                        TaskTimers.start(context, task.id)
                                    } else {
                                        repository.change(task.id) { it.withItem(item, "done" to true) }
                                    }
                                }
                            })
                        task.deadlineEpochMillis?.let { Text("Due ${stamp.format(Instant.ofEpochMilli(it).atZone(zone))}", style = MaterialTheme.typography.bodySmall) }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(enabled = !busy, onClick = { command {
                                TaskCompletion.set(context, db, task.id, !task.completed)
                            } }) {
                                Text(if (task.completed) "Undo done" else "Mark done")
                            }
                            if (started != null) {
                                TextButton(enabled = !busy, onClick = { command {
                                    TaskTimers.stop(context, repository, task.id)
                                    Pomodoro.stopped(context, task.id)
                                } }) { Text("Stop") }
                                TextButton(enabled = !busy, onClick = { portion = task }) { Text("Part done") }
                            } else if (!task.completed) {
                                TextButton(enabled = !busy, onClick = { command {
                                    TaskTimers.start(context, task.id)
                                    Pomodoro.started(context, repository, task.id)
                                } }) { Text("Start") }
                            }
                            if (started == null && lastSession(task.spentJson) != null) {
                                TextButton(enabled = !busy, onClick = { fixing = task }) { Text("Fix time") }
                            }
                            TextButton(enabled = !busy, onClick = { editing = task; openId = null }) { Text("Edit") }
                            if (!task.completed) WaitsFor(shared, synced) { ids ->
                                command { repository.setDependencies(task.id, ids) }
                            }
                            TextButton(enabled = !busy, onClick = { deleting = task; openId = null }) { Text("Delete") }
                            if (!task.completed) TextButton(enabled = !busy, onClick = { command { repository.recordProgress(task.id, Duration.ofMinutes(15).toMillis()) } }) { Text("Log 15 min") }
                        }
                        if (!task.completed) AskClaude(task.id)
                        if (!task.completed) PhoneBreakdown(task.id, repository)
                }
            }
        }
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
    if (adding || editing != null) {
        val task = editing
        val close = { adding = false; editing = null }
        Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                TaskEditor(task, busy, past = past, onBadInput = {}, onClose = close,
                    lists = tasks.mapNotNull { it.listName }.distinct().sorted()) { draft ->
                    // The form stays, with what was typed, until the save has worked.
                    command {
                        if (task == null) {
                            repository.create(draft.title, draft.minutes * 60_000, System.currentTimeMillis(),
                                draft.deadlineEpochMillis, draft.priority, draft.recurrence, draft.kind, draft.estimateGuessed,
                                draft.options)
                        } else {
                            repository.edit(task.id, draft.title, draft.minutes * 60_000, draft.deadlineEpochMillis,
                                draft.priority, draft.recurrence, draft.kind, draft.estimateGuessed, draft.options,
                                opened = openedForm(task, hours.sets, zone))
                        }
                        close()
                    }
                }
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
                    db.ownedTaskDao().deleteById(task.id)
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
