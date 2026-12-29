package com.lifeops.desktop

import com.lifeops.briefing.ui.TodayCosts
import com.lifeops.briefing.ui.TonightBudget
import com.lifeops.briefing.ai.orderPrompt
import com.lifeops.briefing.ai.proposeOrder
import com.lifeops.briefing.ai.provider
import com.lifeops.briefing.taste.tasteNote
import com.lifeops.briefing.ui.computed
import com.lifeops.briefing.tasks.todayTasks
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.ai.RefreshState
import com.lifeops.briefing.ui.RefreshControl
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
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.daysOffChanges
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.scheduling.mergeTodayEvents
import com.lifeops.briefing.scheduling.todayEvents
import java.time.ZoneId
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.sync.CompletionMove
import com.lifeops.briefing.sync.EventRequest
import com.lifeops.briefing.sync.withEventRequests
import com.lifeops.briefing.sync.withMoves
import com.lifeops.briefing.data.cadenceLabel
import com.lifeops.briefing.data.isoLocalDateTime
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import com.lifeops.briefing.withDue
import java.time.LocalDate
import com.lifeops.briefing.ui.RoutineCard
import com.lifeops.briefing.sync.RoutineEdit
import com.lifeops.briefing.sync.RoutineDef
import com.lifeops.briefing.sync.RoutineShape
import com.lifeops.briefing.sync.shape
import com.lifeops.briefing.sync.withRoutineDefs
import com.lifeops.briefing.data.SnapshotRoutine
import androidx.compose.runtime.LaunchedEffect
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.ui.TodaySummary
import com.lifeops.briefing.ui.MissingSource
import com.lifeops.briefing.ui.RowActions
import com.lifeops.briefing.ui.reasonTaskId
import com.lifeops.briefing.ui.rankSign
import com.lifeops.briefing.ui.taskNotes
import com.lifeops.briefing.scheduling.syncFits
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
    CALENDAR("Calendar", Icons.Default.DateRange),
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
    /** Routine windows changed here, by routine; shown until the phone's data is newer. */
    routineEdits: Map<String, RoutineEdit> = emptyMap(),
    onRoutineEdit: ((String, String, String) -> Unit)? = null,
    /** Completions moved to another day here; shown until the phone's data is newer. */
    completionMoves: List<CompletionMove> = emptyList(),
    onMoveDone: ((routine: String, from: LocalDate, to: LocalDate) -> Unit)? = null,
    breakdowns: DesktopBreakdownHost? = null,
    refreshState: RefreshState = RefreshState.Idle,
    shortcuts: Shortcuts? = null,
    /** Routines added or changed here; shown until the phone's data is newer. */
    routineDefs: List<RoutineDef> = emptyList(),
    /** A null routine is a new one. */
    onRoutineDef: ((routine: String?, was: RoutineShape?, shape: RoutineShape) -> Unit)? = null,
    /** Calendar changes asked for here; shown until the phone's data is newer. */
    eventRequests: List<EventRequest> = emptyList(),
    /** Null when the phone cannot be asked, as in a preview. */
    onEventRequest: ((EventRequest) -> Unit)? = null,
) {
    // Everything below counts an event asked for here as taken time.
    val state = remember(state, eventRequests) {
        state.copy(snapshot = state.snapshot?.withEventRequests(eventRequests))
    }
    val scope = rememberCoroutineScope()
    val ticks = remember { Ticks(scope) }
    val phone = state.snapshot?.withMoves(completionMoves)?.withRoutineDefs(routineDefs)
    // The task tapped on Today, shown when the Tasks page opens.
    var opened by remember { mutableStateOf<String?>(null) }
    // The set being edited in Settings, and the limit a "short" verdict sent there.
    var openHours by remember { mutableStateOf<String?>(null) }
    var showLimit by remember { mutableStateOf<Limit?>(null) }
    Surface(modifier = Modifier.fillMaxSize()) {
        Row {
            Column(Modifier.width(150.dp).fillMaxHeight().background(Signboard.Charcoal).padding(top = 24.dp)) {
                Text("LifeOps", color = Signboard.Yellow, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))
                Page.entries.forEach { destination ->
                    Text(destination.label, color = if (page == destination) Signboard.Yellow else Signboard.BoardMuted,
                        fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth()
                            .clickable { opened = null; openHours = null; showLimit = null; onPage(destination) }.padding(horizontal = 18.dp, vertical = 16.dp))
                }
            }
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp)) {
                // The calendar takes the whole window, as a week needs the width.
                Column(modifier = if (page == Page.CALENDAR) Modifier else Modifier.widthIn(max = 1100.dp)) {
                    SyncLine(state, syncStatus, onRefresh, refreshState.takeIf { config.ai.ready }, nowEpochMillis)
                    shared.problem?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(12.dp))
                    // Tasks and Calendar offer the same Undo as Today, which draws its own.
                    val undoable = commands?.let { undoable(it, shared.tasks, ticks) }
                    if (page == Page.TASKS || page == Page.CALENDAR) UndoLine(ticks)
                    when (page) {
                        Page.TODAY -> TodayPage(state.copy(snapshot = phone), shared.tasks, config.workHours.including(shared.hourSets), completingTaskId,
                            ticks, commands, onComplete, now, suggestion,
                            onOpenTask = { opened = it; onPage(Page.TASKS) }, flowSavvy = config.canReachFlowSavvy)
                        Page.TASKS -> TasksPage(shared.tasks, undoable, config.workHours.including(shared.hourSets),
                            Instant.ofEpochMilli(nowEpochMillis),
                            state.snapshot?.busyTime().orEmpty(), shared.timers, breakdowns = breakdowns, shortcuts = shortcuts,
                            // A key asking for something else must not reopen the last task from Today.
                            open = opened.takeUnless { shortcuts?.newWanted == true || shortcuts?.searchWanted == true },
                            propose = if (!config.ai.ready) null else ({ listed ->
                                val at = Instant.now()
                                val zone = java.time.ZoneId.systemDefault()
                                val note = tasteNote(shared.stored)
                                val answer = config.ai.provider().complete(orderPrompt(listed,
                                    state.snapshot?.calendar.orEmpty(), at, zone, note), 400)
                                proposeOrder(answer, shared.tasks, listed, state.snapshot?.busyTime().orEmpty(),
                                    config.workHours.including(shared.hourSets), at, zone, note.isNotEmpty())
                            }),
                            onOpenLimit = { limit ->
                                if (limit == Limit.Events) onPage(Page.CALENDAR) else {
                                    openHours = (limit as? Limit.Hours)?.ids?.firstOrNull()
                                    showLimit = limit
                                    onPage(Page.SETTINGS)
                                }
                            })
                        Page.CALENDAR -> CalendarPage(shared.tasks, state.snapshot, config.workHours.including(shared.hourSets),
                            undoable, onOpenTask = { opened = it; onPage(Page.TASKS) }, onEventRequest = onEventRequest)
                        Page.ROUTINES -> phone?.let { RoutinesPage(it, now, shared.hourSets, routineEdits, onRoutineEdit, onMoveDone, onRoutineDef, shortcuts) } ?: NothingYet()
                        Page.SETTINGS -> SettingsPage(config, syncKey, onNewKey, onSaveConfig, shared, onHours,
                            routines = state.snapshot?.routines.orEmpty().map { it.title to it.window },
                            openHours = openHours, onOpenHours = { openHours = it }, show = showLimit)
                    }
                }
            }
        }
    }
}

/** [refresh] is null without a model key: the data reloads by itself, and there is no button. */
@Composable
private fun SyncLine(state: DesktopState, syncStatus: String, onRefresh: () -> Unit, refresh: RefreshState?, nowEpochMillis: Long) {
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
        refresh?.let { RefreshControl(it, onRefresh) }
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
    commands: TaskCommands?, onComplete: ((String) -> Unit)?, now: LocalDateTime, update: String?,
    onOpenTask: (String) -> Unit,
    flowSavvy: Boolean,
) {
    var note by remember { mutableStateOf<String?>(null) }
    // With shared tasks on the board every row has a live tick, so say why one did nothing.
    val remote = onComplete ?: if (shared.isEmpty()) null else { _: String -> note = "Connect FlowSavvy to tick that off." }
    val zone = ZoneId.systemDefault()
    val merged by computed(state.tasks, shared, hours, now, state.snapshot, initial = state.tasks) {
        todayTasks(state.tasks, shared, hours, now.atZone(zone).toInstant(), zone, state.snapshot?.busyTime().orEmpty())
    }
    val next = withPhoneEvents(merged, state.snapshot, now)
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
    val summary = state.snapshot?.quietBriefing(now, hours.sets) ?: BriefingState.empty()
    // The same verdicts the Tasks page works out, so the two cannot disagree.
    val at = now.atZone(zone).toInstant()
    val verdicts by computed(shared, hours, state.snapshot, at, initial = null) {
        syncFits(shared, hours, at, zone, state.snapshot?.busyTime().orEmpty())
    }
    val remoteTasks = flowSavvy || state.tasks.tasks.isNotEmpty()
    val ranked = rankSign(summary.reasons, shared, verdicts.orEmpty(), next.events, remoteTasks, at, zone)
    val theirs = state.tasks.tasks.map { it.id to it.title }
    val briefing = summary.copy(reasons = ranked.items
        .filterNot { reason -> reason.title?.let { reasonTaskId(it, theirs) } in ticks.sending })
    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        UndoLine(ticks)
        TonightBudget(Modifier.padding(vertical = 4.dp))
        TodaySummary(
            briefing = briefing.copy(notableEvents = state.snapshot?.let {
                comingUp(it.calendar, now.atZone(zone).toInstant(), zone)
            }.orEmpty()),
            nextTasks = shown,
            notice = "Waiting for the phone's first sync.".takeIf { state.snapshot == null },
            loading = verdicts == null,
            oldOverdue = ranked.oldOverdue,
            notes = taskNotes(shared, verdicts.orEmpty(), now.toLocalDate(), zone),
            completingTaskId = completingTaskId,
            onComplete = complete?.let { ::tick },
            wide = true,
            reasonActions = { reason ->
                val id = reason.taskId ?: reason.title?.takeIf { reason.domain == "coursework" }?.let { reasonTaskId(it, open) }
                if (id == null) RowActions()
                else RowActions(onDone = complete?.let { { tick(id) } }, onOpen = { openTask(id) })
            },
            onOpenTask = ::openTask,
            update = update,
            missing = listOfNotNull(
                MissingSource("Allow calendar on your phone", null).takeIf { state.snapshot?.calendarOn == false },
            ),
        )
        TodayCosts(Modifier.padding(vertical = 4.dp))
    }
}

@Composable
private fun UndoLine(ticks: Ticks) {
    ticks.title?.let { title ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Done: $title", Modifier.weight(1f))
            TextButton(onClick = ticks::undo) { Text("Undo") }
        }
    }
}

/** [commands] with finishing a task offering to take it back. */
internal fun undoable(commands: TaskCommands, tasks: List<SyncTask>, ticks: Ticks): TaskCommands =
    object : TaskCommands by commands {
        override fun setCompleted(id: String, completed: Boolean) {
            val title = tasks.find { it.id == id }?.title
            if (!completed || title == null) return commands.setCompleted(id, completed)
            ticks.done(title, undo = { commands.setCompleted(id, false) }) { commands.setCompleted(id, true) }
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
    snapshot: PhoneSnapshot, now: LocalDateTime, hours: HourSets,
    edits: Map<String, RoutineEdit>, onEdit: ((String, String, String) -> Unit)?,
    onMove: ((String, LocalDate, LocalDate) -> Unit)?,
    onDefine: ((String?, RoutineShape?, RoutineShape) -> Unit)?, shortcuts: Shortcuts?,
) {
    // The routine in the form; a null one inside is a new routine.
    var form by remember { mutableStateOf<Pair<String?, RoutineShape?>?>(null) }
    fun edit(routine: SnapshotRoutine) { form = routine.id to routine.shape() }
    LaunchedEffect(shortcuts?.newWanted) {
        if (shortcuts?.newWanted == true) {
            shortcuts.newWanted = false
            if (onDefine != null && form == null) form = null to null
        }
    }
    form?.let { (id, was) ->
        RoutineForm(was, onDismiss = { form = null }) { shape ->
            form = null
            if (shape != was) onDefine?.invoke(id, was, shape)
        }
    }
    // The rule script runs on the phone; its answer only holds for the day it was given.
    val rules = snapshot.rules.takeIf {
        isoLocalDateTime(snapshot.exportedAtEpochMillis).take(10) == now.toLocalDate().toString()
    }.orEmpty()
    LazyColumn {
        if (onDefine != null) item("add") {
            Row(Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                Button(onClick = { form = null to null }) { Text("New routine") }
            }
        }
        items(snapshot.openRoutines(now, hours).sortedByDescending { rules[it.id]?.priority ?: 0 }, key = { it.id }) { routine ->
            val rule = rules[routine.id]
            val day = snapshot.routineDay(routine, now, hours)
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
                onEdit = if (onDefine == null) null else ({ edit(routine) }),
                onMove = onMove?.let { move -> { from, to -> move(routine.id, from, to) } },
            )
        }
        if (onEdit != null && snapshot.routines.isNotEmpty()) {
            item { Text("Windows", style = MaterialTheme.typography.titleMedium) }
            // Every routine, closed ones included.
            items(snapshot.routines, key = { "window:${it.id}" }) { routine ->
                val edit = edits[routine.id]?.takeIf { it.at > snapshot.exportedAtEpochMillis }
                RoutineWindowRow(
                    routine.title, hours,
                    edit?.window ?: routine.window.orEmpty(),
                    edit?.notBefore ?: routine.notBefore.orEmpty(),
                    // Also the way to one whose window is shut.
                    onOpen = if (onDefine == null) null else ({ edit(routine) }),
                ) { window, notBefore -> onEdit(routine.id, window, notBefore) }
            }
        }
    }
}
