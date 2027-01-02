package com.lifeops.briefing.ui

import kotlinx.coroutines.flow.map
import com.lifeops.briefing.data.setHourSettings
import com.lifeops.briefing.pins.pinTask
import com.lifeops.briefing.pins.isPinned
import com.lifeops.briefing.pins.chainOf
import com.lifeops.briefing.ui.PartsAsk
import com.lifeops.briefing.ui.PartsAskDialog
import androidx.compose.runtime.saveable.rememberSaveable
import com.lifeops.briefing.data.isAvailable
import com.lifeops.briefing.data.ownedWaiting
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.room.withTransaction
import com.lifeops.briefing.MAX_LOG_MILLIS
import com.lifeops.briefing.PhoneAsks
import com.lifeops.briefing.PhoneCloud
import com.lifeops.briefing.Pomodoro
import com.lifeops.briefing.TaskCompletion
import com.lifeops.briefing.TaskSync
import com.lifeops.briefing.TaskTimers
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.TaskOptions
import com.lifeops.briefing.data.toPast
import com.lifeops.briefing.data.hourSets
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.toSync
import com.lifeops.briefing.withItem
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The phone's one task editor, for a new item or an existing one, wherever it is opened from. */
@Composable
internal fun TaskEditorHost(
    task: OwnedTaskEntity?,
    tasks: List<OwnedTaskEntity>,
    now: Instant,
    verdicts: Map<String, Fit>,
    limits: Map<String, Limit>,
    follows: OwnedTaskEntity? = null,
    at: TimeSpan? = null,
    inTag: String? = null,
    onAddNext: (String) -> Unit,
    onOpenLimit: (Limit) -> Unit,
    onClose: () -> Unit,
    onDelete: ((OwnedTaskEntity) -> Unit)? = null,
) {
    // Another task opened from this one's parts, shown in its place.
    var opened by remember(task?.id) { mutableStateOf<String?>(null) }
    val other = opened?.let { id -> tasks.find { it.id == id } }
    key(other?.id) {
        HostedTask(other ?: task, tasks, now, verdicts, limits, follows.takeIf { other == null },
            at.takeIf { other == null }, inTag, onAddNext, onOpenLimit, onClose, onDelete) { opened = it }
    }
}

@Composable
private fun HostedTask(
    /** The task as it was opened; null for a new item. */
    task: OwnedTaskEntity?,
    tasks: List<OwnedTaskEntity>,
    now: Instant,
    verdicts: Map<String, Fit>,
    limits: Map<String, Limit>,
    /** For a new task: the one it waits for. */
    follows: OwnedTaskEntity? = null,
    /** For a new item: the time picked on the calendar. */
    at: TimeSpan? = null,
    /** The tag a new task gets when none is picked. */
    inTag: String? = null,
    onAddNext: (String) -> Unit,
    onOpenLimit: (Limit) -> Unit,
    onClose: () -> Unit,
    /** Deleting from the form, once it has closed, for a screen that offers Undo; null deletes at once. */
    onDelete: ((OwnedTaskEntity) -> Unit)?,
    onOpenTask: (String) -> Unit,
) {
    val context = LocalContext.current
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val repository = remember(db) { OwnedTaskRepository(db) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var portion by remember { mutableStateOf<OwnedTaskEntity?>(null) }
    val tick = rememberTimerTick(context)
    val timers = remember(tick, busy) { TaskTimers.all(context) }
    val block = remember(tick, busy) { Pomodoro.current(context) }
    val zone = ZoneId.systemDefault()
    val past = remember(tasks) { tasks.map { it.toPast() } }
    // The panel shows the task as it is now; the form keeps it as opened.
    val live = tasks.find { it.id == task?.id }

    fun command(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { work(); message = null; localTasksChanged(context) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "Couldn't save the task." }
            finally { busy = false }
        }
    }

    val partsAsk = remember { PartsAsk() }
    PartsAskDialog(partsAsk)

    fun actions(current: OwnedTaskEntity) = object : TaskPanelActions {
        override fun start() = command {
            TaskTimers.start(context, current.id)
            Pomodoro.started(context, repository, current.id)
        }
        override fun stop() = command {
            TaskTimers.stop(context, repository, current.id)
            Pomodoro.stopped(context, current.id)
        }
        override fun partDone() { portion = current }
        override fun nextBlock() = command { Pomodoro.next(context, repository) }
        override fun change(edit: (SyncTask) -> SyncTask) = command { repository.change(current.id, edit) }
        override fun changeOther(id: String, edit: (SyncTask) -> SyncTask) = command { repository.change(id, edit) }
        override fun finish(edit: (SyncTask) -> SyncTask) {
            partsAsk.before(listOf(current.id), tasks.map { it.toSync() }, "Finish") {
                command {
                    repository.change(current.id, edit)
                    TaskCompletion.set(context, db, current.id, true)
                }
            }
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
    }

    val parts = object : PartsActions {
        override fun change(id: String, edit: (SyncTask) -> SyncTask) = command { repository.change(id, edit) }
        override fun add(parentId: String, title: String) = command { repository.addSubtask(parentId, title) }
        override fun tree(edit: (List<SyncTask>) -> List<SyncTask>) = command { repository.changeTree(edit) }
        override fun setDone(id: String, done: Boolean) {
            val go = { command { TaskCompletion.set(context, db, id, done) } }
            if (done) partsAsk.before(listOf(id), tasks.map { it.toSync() }, "Finish", go) else go()
        }
        override fun open(id: String) = onOpenTask(id)
    }

    // Set by the round button: after the save, start another instead of closing.
    var again by remember { mutableStateOf(false) }
    var round by rememberSaveable { mutableIntStateOf(0) }
    fun saved() {
        if (!again) return onClose()
        again = false
        // After a saved task comes one that waits for it; after a new one, a blank form.
        if (task != null) onAddNext(task.id) else round++
    }

    val openGoal = LocalOpenGoal.current
    val settings by remember(db) { db.hourSettingDao().observeAll().map { rows -> rows.associate { it.key to it.value } } }
        .collectAsState(initial = emptyMap<String, String>())
    // The goal to open once the form has closed, which may first ask about what was typed.
    var goal by remember { mutableStateOf<String?>(null) }

    TaskDrawer({
        onClose()
        goal?.let { openGoal?.invoke(it) }
    }) {
        val guard = LocalCloseGuard.current
        // Keeping the edit means not going there after all.
        LaunchedEffect(guard?.asking) { if (guard?.asking == false) goal = null }
        fun goalMenu(current: OwnedTaskEntity): List<Pair<String, () -> Unit>> {
            val pinned = isPinned(settings, current.id)
            val pin = (if (pinned) "Unpin" else "Pin") to {
                command { db.setHourSettings(pinTask(current.id, !pinned, System.currentTimeMillis())) }
            }
            val steps = ("Steps" to {
                goal = current.id
                guard?.request() ?: onClose()
            }).takeIf { openGoal != null && (pinned || chainOf(current.id, tasks.map { it.toSync() }).size > 1) }
            return listOfNotNull(pin.takeIf { pinned || !current.completed }, steps)
        }
        key(round) {
        TaskEditor(task, busy, past = past, onBadInput = {}, onClose = onClose, another = { again = it },
            menu = live?.let { current ->
                val later = !current.isAvailable(now.toEpochMilli(), ownedWaiting(tasks))
                timingMenu(current, later, timers[current.id], actions(current)) + goalMenu(current)
            }.orEmpty(),
            spark = live?.takeIf { !it.completed && PhoneCloud.isOn(context) }?.let { current ->
                { scope.launch { PhoneAsks.send(context, current.id, breakdown = true, estimate = true) }; Unit }
            },
            tagNames = allTagNames(tasks.map { it.toSync() }),
            canBreakDown = PhoneCloud.isOn(context),
            panel = live?.let { current -> @Composable {
                TaskPanel(current, tasks, now, verdicts[current.id], timers[current.id], block, busy,
                    limit = limits[current.id], onLimit = onOpenLimit, actions = actions(current), showProgress = false,
                    askSteps = if (!PhoneCloud.isOn(context)) null else ({
                        scope.launch { PhoneAsks.send(context, current.id, breakdown = true) }
                        Unit
                    }),
                    extras = { PhoneBreakdown(current.toSync(), repository) })
            } }, progress = live?.takeIf { !it.completed }?.let { current ->
                @Composable { TaskProgress(current, tasks, now, actions(current)) }
            }, waitsList = live?.let { current -> parts.let { to -> @Composable { PartsSection(current.toSync(), tasks.map { it.toSync() }, to) } } },
            subtasks = live?.let { current -> @Composable { SubtaskCard(current.toSync(), tasks.map { it.toSync() }, parts) } },
            follows = follows.takeIf { round == 0 }, inTag = inTag, tasks = tasks, at = at.takeIf { round == 0 },
            deleteLater = if (task == null || onDelete == null) null else ({ onDelete(task) }),
            onEventAdded = {
                Toast.makeText(context, "Added", Toast.LENGTH_SHORT).show()
                saved()
            }) { draft ->
            // The form stays, with what was typed, until the save has worked.
            command {
                if (task == null) announceAdded(context, createTask(context, repository, draft).id)
                else saveEdit(db, repository, task, draft, zone)
                saved()
            }
        }
        }
    }
    portion?.let { shown ->
        val started = timers[shown.id]
        SessionDialog("Part done", started?.let { (System.currentTimeMillis() - it) / 60_000 } ?: 0, askName = true,
            onDismiss = { portion = null }) { name, minutes ->
            portion = null
            command {
                TaskTimers.stop(context, repository, shown.id, part = name, millis = minutes?.let { it * 60_000 })
                Pomodoro.stopped(context, shown.id)
            }
        }
    }
    // A window of its own: an error cannot end up behind the sheet.
    message?.let { text ->
        AlertDialog(
            onDismissRequest = { message = null },
            text = { Text(text, color = MaterialTheme.colorScheme.error) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
        )
    }
}

/** Makes what the editor holds; every screen that adds a task from it comes through here. */
internal suspend fun createTask(context: Context, repository: OwnedTaskRepository, draft: TaskDraft): OwnedTaskEntity {
    val made = repository.create(draft.title, draft.minutes * 60_000, System.currentTimeMillis(),
        draft.deadlineEpochMillis, draft.priority, draft.recurrence, draft.kind, draft.estimateGuessed, draft.options)
    // One deleted while the form was open is left out.
    val waits = draft.waitsFor.orEmpty().filter { repository.exists(it) }
    if (waits.isNotEmpty()) repository.setDependencies(made.id, waits)
    draft.partOf?.let { repository.addPart(it, made.id) }
    if (draft.breakDown) PhoneAsks.send(context, made.id, breakdown = true)
    return made
}

/** Together, so a refused dependency leaves nothing half saved. */
internal suspend fun saveEdit(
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
