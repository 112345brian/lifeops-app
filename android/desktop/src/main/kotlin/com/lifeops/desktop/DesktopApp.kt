package com.lifeops.desktop

import androidx.compose.foundation.layout.Arrangement
import com.lifeops.briefing.ui.markdownText
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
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
import com.lifeops.briefing.ui.AttentionScreen
import com.lifeops.briefing.ui.RoutineCard
import com.lifeops.briefing.sync.RoutineEdit
import com.lifeops.briefing.ui.TodaySummary
import java.time.LocalDateTime

enum class Page(val label: String, val icon: ImageVector) {
    TODAY("Today", Icons.Default.DateRange),
    TASKS("Tasks", Icons.Default.DateRange),
    ATTENTION("Attention", Icons.Default.Warning),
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
    /** The watcher's latest suggestion, shown on Today. Plain text, nothing acts on it. */
    suggestion: String? = null,
    /** The last request per task, null for the whole plan, as a line to show. */
    asks: Map<String?, String> = emptyMap(),
    /** Routine windows changed here, by routine; shown until the phone's data is newer. */
    routineEdits: Map<String, RoutineEdit> = emptyMap(),
    onRoutineEdit: ((String, String, String) -> Unit)? = null,
    breakdowns: DesktopBreakdownHost? = null,
) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Row {
            Column(Modifier.width(150.dp).fillMaxHeight().background(Signboard.Charcoal).padding(top = 24.dp)) {
                Text("LifeOps", color = Signboard.Yellow, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))
                Page.entries.forEach { destination ->
                    Text(destination.label, color = if (page == destination) Signboard.Yellow else Signboard.BoardMuted,
                        fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth()
                            .clickable { onPage(destination) }.padding(horizontal = 18.dp, vertical = 16.dp))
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
                        Page.TODAY -> Column {
                            if (commands != null) {
                                TextButton(onClick = { commands.ask(null) }) { Text("Ask Claude") }
                                asks[null]?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                            }
                            suggestion?.let {
                                Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer,
                                    shape = MaterialTheme.shapes.medium) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("Suggestion", style = MaterialTheme.typography.titleSmall)
                                        SelectionContainer { Text(markdownText(it), style = MaterialTheme.typography.bodyMedium) }
                                    }
                                }
                                Spacer(Modifier.height(12.dp))
                            }
                            TodayPage(state, shared.tasks, config.workHours.including(shared.hourSets), completingTaskId, commands, onComplete, now)
                        }
                        Page.TASKS -> TasksPage(shared.tasks, commands, config.workHours.including(shared.hourSets),
                            { onSaveConfig(config.copy(hoursPerDay = it)) },
                            Instant.ofEpochMilli(nowEpochMillis),
                            busySpans(state.snapshot?.calendar.orEmpty()), shared.timers, asks = asks, breakdowns = breakdowns)
                        Page.ATTENTION -> state.snapshot?.let { AttentionScreen(it.quietBriefing(now)) } ?: NothingYet()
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
private fun TodayPage(state: DesktopState, shared: List<SyncTask>, hours: WorkHours, completingTaskId: String?, commands: TaskCommands?, onComplete: ((String) -> Unit)?, now: LocalDateTime) {
    var note by remember { mutableStateOf<String?>(null) }
    // With shared tasks on the board every row has a live tick, so say why one did nothing.
    val remote = onComplete ?: if (shared.isEmpty()) null else { _: String -> note = "Connect FlowSavvy to tick that off." }
    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        TodaySummary(
            briefing = state.snapshot?.quietBriefing(now) ?: BriefingState.empty(),
            nextTasks = withPhoneEvents(
                withSharedTasks(state.tasks, shared, hours, now.atZone(ZoneId.systemDefault()).toInstant(),
                    busySpans(state.snapshot?.calendar.orEmpty())),
                state.snapshot, now),
            notice = "Waiting for the phone's first sync.".takeIf { state.snapshot == null },
            completingTaskId = completingTaskId,
            onComplete = completer(shared, commands, remote),
            wide = true,
        )
    }
}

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
            val clipboard = LocalClipboardManager.current
            var shown by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Phone sync key", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide" else "Show") }
                TextButton(onClick = { clipboard.setText(AnnotatedString(syncKey)) }) { Text("Copy") }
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


