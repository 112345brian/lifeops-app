package com.lifeops.desktop

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.font.FontWeight
import com.lifeops.briefing.ui.Signboard
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.selection.SelectionContainer
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.busySpans
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.ui.WorkHoursEditor
import com.lifeops.briefing.ui.HourSetsEditor
import com.lifeops.briefing.scheduling.daysOffChanges
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.scheduling.mergeTodayEvents
import com.lifeops.briefing.scheduling.todayEvents
import java.time.ZoneId
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.data.cadenceLabel
import com.lifeops.briefing.data.isoLocalDateTime
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import com.lifeops.briefing.withDue
import java.time.LocalDate
import com.lifeops.briefing.ui.RoutineCard
import com.lifeops.briefing.sync.RoutineEdit
import com.lifeops.briefing.ui.TodaySummary
import com.lifeops.briefing.ui.MissingSource
import com.lifeops.briefing.ui.RowActions
import com.lifeops.briefing.ui.reasonTaskId
import com.lifeops.briefing.scheduling.comingUp
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDateTime

enum class Page(val label: String, val icon: ImageVector) {
    TODAY("Today", Icons.Default.DateRange),
    TASKS("Tasks", Icons.Default.DateRange),
    ROUTINES("Routines", Icons.Default.Refresh),
    SETTINGS("Settings", Icons.Default.Settings),
}

@Composable
fun DesktopApp(
    state: DesktopState,
    page: Page,
    onPage: (Page) -> Unit,
    config: DesktopConfig,
    onSaveConfig: (DesktopConfig) -> Unit,
    onRefresh: () -> Unit,
    completingTaskId: String?,
    /** Null when FlowSavvy is not set up or not reachable. */
    onComplete: ((String) -> Unit)?,
    now: LocalDateTime = LocalDateTime.now(),
    nowEpochMillis: Long = System.currentTimeMillis(),
    shared: TaskList = TaskList(),
    /** Null only where nothing can be changed, as in a preview. */
    commands: TaskCommands? = null,
    /** How sync with the phone is going, and the key to paste there. */
    syncStatus: String = "Not synced yet",
    syncKey: String = "",
    onNewKey: () -> Unit = {},
    /** A change to the named scheduling hours or days off. */
    onHours: (Map<String, String>) -> Unit = {},
    /** The watcher's latest suggestion, the sign's first page on Today. Nothing acts on it. */
    suggestion: String? = null,
    /** The last request per task, null for the whole plan, as a line to show. */
    asks: Map<String?, String> = emptyMap(),
    /** Routine windows changed here, by routine; shown until the phone's data is newer. */
    routineEdits: Map<String, RoutineEdit> = emptyMap(),
    onRoutineEdit: ((String, String, String) -> Unit)? = null,
    breakdowns: DesktopBreakdownHost? = null,
) {
    val scope = rememberCoroutineScope()
    val ticks = remember { Ticks(scope) }
    // The task tapped on Today, shown when the Tasks page opens.
    var opened by remember { mutableStateOf<String?>(null) }
    Surface(modifier = Modifier.fillMaxSize()) {
        Row {
            Column(Modifier.width(150.dp).fillMaxHeight().background(Signboard.Charcoal).padding(top = 24.dp)) {
                Text("LifeOps", color = Signboard.Yellow, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))
                Page.entries.forEach { destination ->
                    Text(destination.label, color = if (page == destination) Signboard.Yellow else Signboard.BoardMuted,
                        fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth()
                            .clickable { opened = null; onPage(destination) }.padding(horizontal = 18.dp, vertical = 16.dp))
                }
            }
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp)) {
                Column(modifier = Modifier.widthIn(max = 1100.dp)) {
                    SyncLine(state, syncStatus, onRefresh, nowEpochMillis)
                    shared.problem?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(12.dp))
                    when (page) {
                        Page.TODAY -> TodayPage(state, shared.tasks, config.workHours.including(shared.hourSets), completingTaskId,
                            ticks, commands, onComplete, now, suggestion, asks[null],
                            onOpenTask = { opened = it; onPage(Page.TASKS) },
                            onOpenSettings = { onPage(Page.SETTINGS) }.takeUnless { config.canReachFlowSavvy })
                        Page.TASKS -> TasksPage(shared.tasks, commands, config.workHours.including(shared.hourSets),
                            { onSaveConfig(config.copy(hoursPerDay = it)) },
                            Instant.ofEpochMilli(nowEpochMillis),
                            busySpans(state.snapshot?.calendar.orEmpty()), shared.timers, asks = asks, breakdowns = breakdowns, open = opened)
                        Page.ROUTINES -> state.snapshot?.let { RoutinesPage(it, now, routineEdits, onRoutineEdit) } ?: NothingYet()
                        Page.SETTINGS -> SettingsPage(config, syncKey, onNewKey, onSaveConfig, shared, onHours)
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncLine(state: DesktopState, syncStatus: String, onRefresh: () -> Unit, nowEpochMillis: Long) {
    val phone = state.snapshot?.let { "Phone data ${ageText(it.exportedAtEpochMillis, nowEpochMillis)}" }
        ?: "No phone data yet"
    val tasks = if (state.live) "tasks live from FlowSavvy" else "tasks from the phone"
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "$syncStatus · $phone · $tasks",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRefresh) { Text("Refresh") }
    }
    listOfNotNull(state.snapshotProblem, state.tasksProblem).forEach {
        Text(text = it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun NothingYet() {
    Text("This comes from your phone. Nothing has been synced yet.")
}

@Composable
private fun TodayPage(
    state: DesktopState, shared: List<SyncTask>, hours: WorkHours, completingTaskId: String?, ticks: Ticks,
    commands: TaskCommands?, onComplete: ((String) -> Unit)?, now: LocalDateTime, update: String?, asking: String?,
    onOpenTask: (String) -> Unit,
    /** Null once FlowSavvy is set up. */
    onOpenSettings: (() -> Unit)?,
) {
    var note by remember { mutableStateOf<String?>(null) }
    // With shared tasks on the board every row has a live tick, so say why one did nothing.
    val remote = onComplete ?: if (shared.isEmpty()) null else { _: String -> note = "Connect FlowSavvy to tick that off." }
    val zone = ZoneId.systemDefault()
    val next = withPhoneEvents(
        withSharedTasks(state.tasks, shared, hours, now.atZone(zone).toInstant(), busySpans(state.snapshot?.calendar.orEmpty())),
        state.snapshot, now)
    val shown = next.copy(tasks = next.tasks.filterNot { it.id in ticks.sending })
    val open = shared.filterNot { it.completed }.map { it.id to it.title } + shown.tasks.map { it.id to it.title }
    val complete = completer(shared, commands, remote)
    fun tick(id: String) {
        val title = open.firstOrNull { it.first == id }?.second ?: return
        val finish = complete ?: return
        if (shared.any { it.id == id } && commands != null) {
            ticks.done(title, undo = { commands.setCompleted(id, false) }) { finish(id) }
        } else if (onComplete == null) {
            finish(id)
        } else {
            ticks.later(id, title) { finish(id) }
        }
    }
    fun openTask(id: String) {
        if (shared.any { it.id == id }) onOpenTask(id) else note = open.firstOrNull { it.first == id }?.let { "${it.second} \u00b7 FlowSavvy" }
    }
    val briefing = state.snapshot?.quietBriefing(now) ?: BriefingState.empty()
    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        ticks.title?.let { title ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Done: $title", Modifier.weight(1f))
                TextButton(onClick = ticks::undo) { Text("Undo") }
            }
        }
        TodaySummary(
            briefing = briefing.copy(notableEvents = state.snapshot?.let {
                comingUp(it.calendar, now.atZone(zone).toInstant(), zone)
            }.orEmpty()),
            nextTasks = shown,
            notice = "Waiting for the phone's first sync.".takeIf { state.snapshot == null },
            completingTaskId = completingTaskId,
            onComplete = complete?.let { ::tick },
            wide = true,
            reasonActions = { reason ->
                val id = reason.title?.takeIf { reason.domain == "coursework" }?.let { reasonTaskId(it, open) }
                if (id == null) RowActions()
                else RowActions(onDone = complete?.let { { tick(id) } }, onOpen = { openTask(id) })
            },
            onOpenTask = ::openTask,
            update = update,
            asking = asking,
            onAsk = commands?.let { { it.ask(null) } },
            missing = listOfNotNull(
                MissingSource("Allow calendar on your phone", null).takeIf { state.snapshot?.calendarOn == false },
                onOpenSettings?.let { MissingSource("Connect FlowSavvy", it) },
            ),
        )
    }
}

/**
 * The last tick and how to take it back. It outlives the Today page, so turning
 * the page does not drop a tick still waiting to be sent.
 */
internal class Ticks(private val scope: CoroutineScope, private val wait: Long = UNDO_MS) {
    var title by mutableStateOf<String?>(null)
        private set
    /** FlowSavvy tasks ticked and not yet sent; nothing can reopen one, so they wait. */
    var sending by mutableStateOf(emptySet<String>())
        private set
    private var send: (() -> Unit)? = null
    private var revert: (() -> Unit)? = null
    private var timer: Job? = null

    /** A change already made, which [undo] reverses. */
    fun done(title: String, undo: () -> Unit, change: () -> Unit) {
        settle()
        change()
        show(title, undo, null)
    }

    /** A change that cannot be reversed: made once the chance to undo has passed. */
    fun later(id: String, title: String, change: () -> Unit) {
        if (id in sending) return
        settle()
        sending = sending + id
        show(title, { sending = sending - id }) {
            change()
            sending = sending - id
        }
    }

    fun undo() {
        val back = revert
        clear()
        back?.invoke()
    }

    private fun show(of: String, back: () -> Unit, after: (() -> Unit)?) {
        title = of
        revert = back
        send = after
        timer = scope.launch { delay(wait); settle() }
    }

    private fun settle() {
        val due = send
        clear()
        due?.invoke()
    }

    private fun clear() {
        timer?.cancel()
        title = null
        send = null
        revert = null
    }
}

private const val UNDO_MS = 8_000L

/** [next] with today's events from the phone's calendar added. */
internal fun withPhoneEvents(next: NextTasksState, snapshot: PhoneSnapshot?, now: LocalDateTime): NextTasksState {
    val zone = ZoneId.systemDefault()
    val phone = todayEvents(snapshot?.calendar.orEmpty(), now.atZone(zone).toInstant(), zone)
    return next.copy(events = mergeTodayEvents(next.events, phone))
}

/** A tick on a shared task is recorded here; any other goes to FlowSavvy. */
internal fun completer(
    shared: List<SyncTask>,
    commands: TaskCommands?,
    remote: ((String) -> Unit)?,
): ((String) -> Unit)? {
    if (commands == null || shared.isEmpty()) return remote
    return { id ->
        if (shared.any { it.id == id }) commands.setCompleted(id, true) else remote?.invoke(id)
    }
}

@Composable
private fun RoutinesPage(
    snapshot: PhoneSnapshot, now: LocalDateTime,
    edits: Map<String, RoutineEdit>, onEdit: ((String, String, String) -> Unit)?,
) {
    // The rule script runs on the phone; its answer only holds for the day it was given.
    val rules = snapshot.rules.takeIf {
        isoLocalDateTime(snapshot.exportedAtEpochMillis).take(10) == now.toLocalDate().toString()
    }.orEmpty()
    LazyColumn {
        items(snapshot.openRoutines(now).sortedByDescending { rules[it.id]?.priority ?: 0 }, key = { it.id }) { routine ->
            val rule = rules[routine.id]
            val day = snapshot.routineDay(routine, now)
            RoutineCard(
                title = routine.title,
                cadence = cadenceLabel(routine.anchor, routine.timesPerWindow, routine.perDays),
                timesPerWindow = routine.timesPerWindow,
                perDays = routine.perDays,
                status = if (rule == null) day.status else day.status.withDue(rule.due || (rule.skipped && day.status.due)),
                skipped = rule?.skipped ?: (day.skippedOn != null),
                doneDays = day.doneDays,
                skippedOn = day.skippedOn.takeIf { rule?.skipped != false },
                today = now.toLocalDate(),
                label = rule?.label,
                next = rule?.next?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            )
        }
        if (onEdit != null && snapshot.routines.isNotEmpty()) {
            item { Text("Windows", style = MaterialTheme.typography.titleMedium) }
            // Every routine, closed ones included.
            items(snapshot.routines, key = { "window:${it.id}" }) { routine ->
                val edit = edits[routine.id]?.takeIf { it.at > snapshot.exportedAtEpochMillis }
                RoutineWindowRow(
                    routine.title,
                    edit?.window ?: routine.window.orEmpty(),
                    edit?.notBefore ?: routine.notBefore.orEmpty(),
                ) { window, notBefore -> onEdit(routine.id, window, notBefore) }
            }
        }
    }
}

@Composable
private fun DayOffField(label: String = "Day off", onPick: (LocalDate) -> Unit) {
    var text by remember { mutableStateOf("") }
    val date = runCatching { LocalDate.parse(text.trim()) }.getOrNull()
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { text = it }, label = { Text("$label (2027-01-04)") }, singleLine = true,
            modifier = Modifier.weight(1f))
        TextButton(enabled = date != null, onClick = { date?.let(onPick); text = "" }) { Text("Add") }
    }
}

@Composable
private fun SettingsPage(
    config: DesktopConfig, syncKey: String, onNewKey: () -> Unit, onSave: (DesktopConfig) -> Unit,
    shared: TaskList, onHours: (Map<String, String>) -> Unit,
) {
    var url by remember(config) { mutableStateOf(config.flowSavvyUrl) }
    var token by remember(config) { mutableStateOf(config.flowSavvyToken) }
    var saved by remember { mutableStateOf(false) }
    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        if (syncKey.isNotEmpty()) {
            var shown by remember { mutableStateOf(false) }
            var copyFailed by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Phone sync key", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide" else "Show") }
                TextButton(onClick = { copyFailed = !copySecret(syncKey) }) { Text(if (copyFailed) "Copy failed" else "Copy") }
                var replacing by remember(syncKey) { mutableStateOf(false) }
                TextButton(onClick = {
                    if (replacing) onNewKey()
                    replacing = !replacing
                }) { Text(if (replacing) "Revoke old key?" else "New key") }
            }
            if (shown) SelectionContainer { Text(syncKey, style = MaterialTheme.typography.bodyLarge) }
            Spacer(Modifier.height(12.dp))
        }
        OutlinedTextField(url, { url = it }, label = { Text("FlowSavvy base URL") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(token, { token = it }, label = { Text("FlowSavvy token") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        Text(
            text = "The same two values as in the phone's Settings. Without them you can look but not tick tasks off. " +
                "The token is stored encrypted for your Windows account.",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            onSave(config.copy(flowSavvyUrl = url.trim(), flowSavvyToken = token.trim()))
            saved = true
        }) { Text("Save") }
        if (saved) Text("Saved.", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(24.dp))
        Text("Hours", style = MaterialTheme.typography.titleMedium)
        Column(Modifier.widthIn(max = 420.dp)) {
            val hours = config.workHours.including(shared.hourSets)
            WorkHoursEditor(hours, LocalDate.now(), { changed ->
                onHours(daysOffChanges(hours.daysOff, changed.daysOff))
                onSave(config.copy(hoursByDay = changed.copy(daysOff = emptySet()).encode()))
            }) { pick -> DayOffField(onPick = pick) }
            HourSetsEditor(shared.hourSets, shared.tasks.mapNotNull { it.listName }.distinct().sorted(), LocalDate.now(),
                onHours) { pick -> DayOffField("Date", pick) }
        }
    }
}


