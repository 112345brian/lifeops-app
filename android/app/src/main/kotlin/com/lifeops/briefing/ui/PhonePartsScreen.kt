package com.lifeops.briefing.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.TaskCompletion
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.toSync
import com.lifeops.briefing.views.Status
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** False would leave nothing that leads to the screen. */
private const val PHONE_PARTS_READY = true

private enum class PartsTab(val label: String) { NEXT("Next"), BOARD("Board"), AGENDA("Agenda") }

/** The way in from the task list to the projects: tasks that wait for others. [tasks] is every task. */
@Composable
internal fun PartsEntry(tasks: List<SyncTask>, onOpenParts: (String) -> Unit) {
    if (!PHONE_PARTS_READY) return
    val wholes = remember(tasks) { wholesWithParts(tasks) }
    if (wholes.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("Projects (${wholes.size})") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            wholes.forEach { whole ->
                DropdownMenuItem(text = { Text(whole.title) }, onClick = {
                    open = false
                    onOpenParts(whole.id)
                })
            }
        }
    }
}

/** The parts of the task [taskId]: what can be done next, the board one column at a time, and
 * the dated parts. Everything is read from and written to the phone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhonePartsScreen(taskId: String, onOpenTask: (String) -> Unit, onBack: () -> Unit) {
    if (!PHONE_PARTS_READY) return
    val context = LocalContext.current
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    // Null until read, so that a task is not called missing before then.
    val stored by remember(db) { db.ownedTaskDao().observeAll() }.collectAsState(initial = null)
    val tasks = remember(stored) { stored?.map { it.toSync() }.orEmpty() }
    val whole = tasks.find { it.id == taskId }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val partsAsk = remember { PartsAsk() }
    var busy by remember { mutableStateOf(false) }
    var tab by rememberSaveable(taskId) { mutableStateOf(PartsTab.NEXT) }
    var column by rememberSaveable(taskId) { mutableStateOf(Status.READY) }
    val prefer = rememberPlanningHours().sets.prefer
    val zone = ZoneId.systemDefault()
    val now = Instant.now()
    // A start time coming round changes what is shown.
    val minute = now.epochSecond / 60
    val next = remember(tasks, prefer, minute) { nextActions(taskId, tasks, prefer, now, zone) }
    val board = remember(tasks, prefer, minute) { partsBoard(taskId, tasks, prefer, now, zone) }
    val agenda = remember(tasks, prefer, minute) { partsAgenda(taskId, tasks, prefer, now, zone) }

    fun command(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block(); localTasksChanged(context) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { scope.launch { snackbar.showSnackbar(e.message ?: "Couldn't save the task.") } }
            finally { busy = false }
        }
    }

    fun finish(task: SyncTask) {
        partsAsk.before(listOf(task.id), tasks, "Finish") {
            command {
                // Asked of the tasks as stored now: one may have become blocked since it was drawn.
                val all = db.ownedTaskDao().getAll().map { it.toSync() }
                check(canSwipeDone(task.id, all, System.currentTimeMillis())) { "${task.title} is blocked" }
                TaskCompletion.set(context, db, task.id, true)
                scope.launch {
                    snackbar.offerUndo(task.title) {
                        TaskCompletion.set(context, db, task.id, false)
                        localTasksChanged(context)
                    }
                }
            }
        }
    }

    fun LazyListScope.rows(shown: List<SyncTask>) = items(shown, key = { it.id }) { task ->
        val ready = canSwipeDone(task.id, tasks, now.toEpochMilli())
        SwipeRow(onDone = if (ready) ({ finish(task) }) else null) {
            PartRow(
                task, tasks, zone, onOpen = { onOpenTask(task.id) },
                onReopen = if (!task.completed) null else ({
                    command { TaskCompletion.set(context, db, task.id, false) }
                }),
            )
        }
    }

    PartsAskDialog(partsAsk)
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(whole?.title ?: "Project") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = { if (whole != null) TextButton(onClick = { onOpenTask(taskId) }) { Text("Open") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            if (whole == null) {
                if (stored != null) Text("Task not found.")
                return@Column
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PartsTab.entries.forEach {
                    FilterChip(selected = tab == it, onClick = { tab = it }, label = { Text(it.label) })
                }
            }
            if (tab == PartsTab.BOARD) Row(
                Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Status.entries.forEach {
                    FilterChip(
                        selected = column == it, onClick = { column = it },
                        label = { Text("${it.label} (${board.getValue(it).size})") },
                    )
                }
            }
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when (tab) {
                    PartsTab.NEXT -> {
                        if (next.isEmpty()) item("empty") { Text("Nothing can be started now.") }
                        rows(next)
                    }
                    PartsTab.BOARD -> {
                        val shown = board.getValue(column)
                        if (shown.isEmpty()) item("empty") { Text("Nothing ${column.label.lowercase()}.") }
                        rows(shown)
                    }
                    PartsTab.AGENDA -> {
                        if (agenda.isEmpty()) item("empty") { Text("No due dates.") }
                        agenda.forEach { day ->
                            item("day:" + day.title) {
                                Text(day.title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                            }
                            rows(day.tasks)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PartRow(
    task: SyncTask, tasks: List<SyncTask>, zone: ZoneId, onOpen: () -> Unit, onReopen: (() -> Unit)?,
) {
    val why = remember(task.id, tasks) { blockerWords(DefaultPartRules.blockers(task.id, tasks), tasks) }
    val due = task.deadlineEpochMillis?.let {
        "Due " + DateTimeFormatter.ofPattern("EEE MMM d, h:mm a").format(Instant.ofEpochMilli(it).atZone(zone))
    }
    val state = if (task.completed) "Done" else if (why.isNotEmpty()) "Blocked" else "Not done"
    Surface(tonalElevation = 2.dp, shape = MaterialTheme.shapes.small) {
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Open", role = Role.Button, onClick = onOpen)
            .semantics { stateDescription = state }.heightIn(min = 56.dp).padding(horizontal = 12.dp)) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(task.title)
                (listOfNotNull(due) + why).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (onReopen != null) TextButton(onClick = onReopen) { Text("Reopen") }
        }
    }
}
