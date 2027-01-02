package com.lifeops.desktop

import com.lifeops.briefing.availability.dependencyIds
import androidx.compose.runtime.mutableIntStateOf
import com.lifeops.briefing.ui.Way
import com.lifeops.briefing.ui.Planned
import com.lifeops.briefing.ui.allTagNames
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.EventRequest
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.PartsActions
import com.lifeops.briefing.ui.PartsSection
import com.lifeops.briefing.ui.SubtaskCard
import com.lifeops.briefing.toPastTask
import com.lifeops.briefing.ui.EventSink
import com.lifeops.briefing.ui.FloatingPanel
import com.lifeops.briefing.ui.WayDialog
import com.lifeops.briefing.ui.WaysOutButtons
import java.time.Instant
import java.time.ZoneId

/** Events are written by the phone, once it has named calendars to add to. */
internal fun eventSink(snapshot: PhoneSnapshot?, ask: ((EventRequest) -> Unit)?): EventSink? {
    val calendars = snapshot?.calendars.orEmpty()
    if (ask == null || calendars.isEmpty()) return null
    return EventSink(calendars) { calendar, event -> ask(EventRequest.add(calendar, event)); true }
}

/** The computer's one task editor, for a new item or an existing one, wherever it is opened from. */
@Composable
internal fun TaskEditorHost(
    edited: SyncTask?,
    tasks: List<SyncTask>,
    commands: TaskCommands?,
    hours: WorkHours,
    now: Instant,
    busy: List<TimeSpan>,
    timers: Map<String, Long>,
    verdicts: Map<String, Fit>,
    limits: Map<String, Limit>,
    breakdowns: DesktopBreakdownHost?,
    scheduled: (String) -> List<TimeSpan>,
    events: EventSink?,
    follows: SyncTask? = null,
    at: TimeSpan? = null,
    inTag: String? = null,
    onAddNext: (String) -> Unit,
    onOpenLimit: (Limit) -> Unit,
    onClose: () -> Unit,
    onDelete: ((Way) -> Unit)? = null,
) {
    // Another task opened from this one's parts, shown in its place.
    var opened by remember(edited?.id) { mutableStateOf<String?>(null) }
    val other = opened?.let { id -> tasks.find { it.id == id } }
    key(other?.id) {
        HostedTask(other ?: edited, tasks, commands, hours, now, busy, timers, verdicts, limits, breakdowns, scheduled,
            events, follows.takeIf { other == null }, at.takeIf { other == null }, inTag, onAddNext, onOpenLimit,
            onClose, onDelete) { opened = it }
    }
}

@Composable
private fun HostedTask(
    /** Null for a new item. */
    edited: SyncTask?,
    tasks: List<SyncTask>,
    commands: TaskCommands?,
    hours: WorkHours,
    now: Instant,
    busy: List<TimeSpan>,
    timers: Map<String, Long>,
    verdicts: Map<String, Fit>,
    limits: Map<String, Limit>,
    breakdowns: DesktopBreakdownHost?,
    scheduled: (String) -> List<TimeSpan>,
    events: EventSink?,
    /** For a new task: the one it waits for. */
    follows: SyncTask? = null,
    /** For a new item: the time picked on the calendar. */
    at: TimeSpan? = null,
    /** The tag a new task gets when none is picked. */
    inTag: String? = null,
    onAddNext: (String) -> Unit,
    onOpenLimit: (Limit) -> Unit,
    onClose: () -> Unit,
    /** Deleting, from the form or the ways out, for a page that offers Undo; null deletes at once. */
    onDelete: ((Way) -> Unit)?,
    onOpenTask: (String) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    var session by remember { mutableStateOf<Pair<SyncTask, Boolean>?>(null) }
    var way by remember { mutableStateOf<Way?>(null) }
    val past = tasks.map { it.toPastTask() }
    // Set by the round button: after the save, start another instead of closing.
    var again by remember { mutableStateOf(false) }
    var round by remember { mutableIntStateOf(0) }
    fun finish() {
        if (!again) return onClose()
        again = false
        // After a saved task comes one that waits for it; after a new one, a blank form.
        if (edited != null) onAddNext(edited.id) else round++
    }
    FloatingPanel(onDismiss = onClose) {
        // Files dropped anywhere on a task's screen are attached to it.
        val drop = edited?.let { task -> breakdowns?.let { attachmentDrop(task.id, it) } } ?: Modifier
        val waitsList: (@Composable () -> Unit)? = edited?.let { task -> commands?.let { to -> @Composable {
            PartsSection(task, tasks, partsActions(to, onOpenTask))
        } } }
        val subtasks: (@Composable () -> Unit)? = edited?.let { task -> commands?.let { to -> @Composable {
            SubtaskCard(task, tasks, partsActions(to, onOpenTask))
        } } }
        val panel: (@Composable () -> Unit)? = edited?.let { task -> @Composable {
            TaskPanel(
                task, tasks, commands, now, verdicts[task.id], timers[task.id], breakdowns,
                onSession = { running -> session = task to running },
                waysOut = {
                    verdicts[task.id]?.takeIf { !task.completed && it.short }?.let {
                        WaysOutButtons(task.id, limits[task.id], onWay = { if (it is Way.Delete) { onClose(); if (onDelete == null) commands?.delete(it.id) else onDelete(it) } else way = it }, onBreakDown = {})
                    }
                },
            )
        } }
        Box(drop) {
            val spark = edited?.takeIf { !it.completed }?.let { task -> breakdowns?.let { host -> { host.actions(task.id).askTotal() } } }
            // Keyed, so a form opened from a task does not keep that task's fields.
            key(edited?.id, follows?.id, at, round) {
                // Timing is offered for a task that can be worked on now.
                val timing = edited?.takeIf { task ->
                    !task.completed && task.earliestStartEpochMillis <= now.toEpochMilli() &&
                        dependencyIds(task.dependenciesJson).none { id -> tasks.any { it.id == id && !it.completed } }
                }?.let { task ->
                    listOfNotNull(
                        ("Start timer" to { commands?.startTimer(task.id); Unit }).takeIf { timers[task.id] == null },
                    )
                }.orEmpty()
                TaskForm(edited, past, hours.sets, allTagNames(tasks), onClose = onClose, panel = panel, waitsList = waitsList, subtasks = subtasks,
                    progress = edited?.takeIf { !it.completed }?.let { task -> @Composable { TaskProgress(task, tasks, commands, now, hours) } }, spark = spark,
                    pinned = edited?.let { task -> @Composable { PinButtons(task, tasks) } },
                    scheduled = scheduled, canBreakDown = breakdowns != null, follows = follows.takeIf { round == 0 }, inTag = inTag,
                    tasks = tasks, events = events, at = at.takeIf { round == 0 },
                    another = { again = it }, menu = timing, onEventAdded = ::finish,
                    deleteLater = if (edited == null || onDelete == null) null else ({ onClose(); onDelete(Way.Delete(edited.id)) }),
                ) { saved ->
                    if (edited == null) {
                        commands?.add(saved.title, saved.minutes, saved.due, saved.priority, saved.kind, saved.recurrenceJson,
                            saved.availableFrom.orEmpty(), saved.tags, saved.extras)
                    } else {
                        commands?.edit(edited.id, saved.title, saved.minutes, saved.due, saved.priority, saved.kind,
                            saved.availableFrom, saved.tags, saved.extras)
                    }
                    // A menu action is not the form's Save, so nothing follows it.
                    if (saved.extras.action != null) onClose() else finish()
                }
            }
        }
    }
    way?.let { shownWay ->
        WayDialog(shownWay, Planned(tasks, hours, now, zone, busy), onClose = { way = null },
            onDeadline = { id, deadline -> commands?.change(id) { it.copy(deadlineEpochMillis = deadline) } },
            onOpenLimit = onOpenLimit)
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

/** What the form can do to waits and subtasks. */
private fun partsActions(to: TaskCommands, onOpenTask: (String) -> Unit) = object : PartsActions {
    override fun change(id: String, edit: (SyncTask) -> SyncTask) { to.change(id, edit) }
    // One change, so the parent's figures and the new subtask are saved together.
    override fun add(parentId: String, title: String) = to.addSubtask(parentId, title)
    override fun tree(edit: (List<SyncTask>) -> List<SyncTask>) = to.editTree(edit)
    override fun setDone(id: String, done: Boolean) = to.setCompleted(id, done)
    override fun open(id: String) = onOpenTask(id)
}
