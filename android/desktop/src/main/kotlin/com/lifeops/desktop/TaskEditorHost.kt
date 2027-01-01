package com.lifeops.desktop

import com.lifeops.briefing.ui.Way
import com.lifeops.briefing.ui.Planned
import com.lifeops.briefing.ui.allListNames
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
    /** The list a new task goes in when none is picked. */
    inList: String? = null,
    onAddNext: (String) -> Unit,
    onOpenLimit: (Limit) -> Unit,
    onClose: () -> Unit,
    /** Deleting, from the form or the ways out, for a page that offers Undo; null deletes at once. */
    onDelete: ((Way) -> Unit)? = null,
) {
    val zone = ZoneId.systemDefault()
    var session by remember { mutableStateOf<Pair<SyncTask, Boolean>?>(null) }
    var way by remember { mutableStateOf<Way?>(null) }
    val past = tasks.map { it.toPastTask() }
    FloatingPanel(onDismiss = onClose) {
        // Files dropped anywhere on a task's screen are attached to it.
        val drop = edited?.let { task -> breakdowns?.let { attachmentDrop(task.id, it) } } ?: Modifier
        val panel: (@Composable () -> Unit)? = edited?.let { task -> @Composable {
            TaskPanel(
                task, tasks, commands, now, verdicts[task.id], timers[task.id], breakdowns,
                onSession = { running -> session = task to running },
                onAddNext = { onAddNext(task.id) },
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
            key(edited?.id, follows?.id, at) {
                TaskForm(edited, past, hours.sets, allListNames(tasks), onClose = onClose, panel = panel, spark = spark,
                    scheduled = scheduled, canBreakDown = breakdowns != null, follows = follows,
                    tasks = tasks, events = events, at = at,
                    deleteLater = if (edited == null || onDelete == null) null else ({ onClose(); onDelete(Way.Delete(edited.id)) }),
                ) { saved ->
                    onClose()
                    if (edited == null) {
                        commands?.add(saved.title, saved.minutes, saved.due, saved.priority, saved.kind, saved.recurrenceJson,
                            saved.availableFrom.orEmpty(), saved.listName.ifBlank { inList.orEmpty() }, saved.extras)
                    } else {
                        commands?.edit(edited.id, saved.title, saved.minutes, saved.due, saved.priority, saved.kind,
                            saved.availableFrom, saved.listName, saved.extras)
                    }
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
