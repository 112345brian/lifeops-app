package com.lifeops.briefing.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.TaskCompletion
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.toSync
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** Opens a task's goal screen; null where nothing can. */
internal val LocalOpenGoal = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** The task [taskId] and the steps it waits for. Everything is read from and written to the phone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GoalScreen(taskId: String, onOpenTask: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    // Null until read, so that a task is not called missing before then.
    val stored by remember(db) { db.ownedTaskDao().observeAll() }.collectAsState(initial = null)
    val tasks = remember(stored) { stored?.map { it.toSync() }.orEmpty() }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val partsAsk = remember { PartsAsk() }
    var busy by remember { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val now = Instant.now().toEpochMilli()
    // A start time coming round changes what is shown.
    val goal = remember(tasks, now / 60_000) { goalOf(taskId, tasks, now) }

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

    fun toggle(task: SyncTask) {
        if (task.completed) return command { TaskCompletion.set(context, db, task.id, false) }
        // A finished part may still have open parts of its own.
        partsAsk.before(listOf(task.id), tasks, "Finish") {
            command {
                // Asked of the tasks as stored now: one may have become blocked since it was drawn.
                val all = db.ownedTaskDao().getAll().map { it.toSync() }
                check(canFinish(task.id, all, System.currentTimeMillis())) { "${task.title} is blocked" }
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

    fun stamp(millis: Long) =
        DateTimeFormatter.ofPattern("EEE MMM d, h:mm a").format(Instant.ofEpochMilli(millis).atZone(zone))

    @Composable
    fun line(task: SyncTask, why: List<String> = emptyList()) = Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Open", role = Role.Button) { onOpenTask(task.id) }
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundCheck(
            task.completed, MaterialTheme.colorScheme.outline, "Done: ${task.title}",
            enabled = !busy && (task.completed || canFinish(task.id, tasks, now)),
        ) { toggle(task) }
        Column(Modifier.weight(1f).padding(start = 4.dp, top = 8.dp, bottom = 8.dp)) {
            Text(task.title, style = MaterialTheme.typography.bodyLarge)
            (listOfNotNull(task.deadlineEpochMillis?.takeIf { !task.completed }?.let { "Due " + stamp(it) }) + why)
                .forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }

    fun why(task: SyncTask) = blockerWords(DefaultPartRules.blockers(task.id, tasks), tasks) +
        listOfNotNull(task.earliestStartEpochMillis.takeIf { it > now }?.let { "Opens " + stamp(it) })

    fun LazyListScope.section(title: String, shown: List<SyncTask>, reasons: Boolean = false) {
        if (shown.isEmpty()) return
        item(title) { Text(title, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium) }
        items(shown, key = { it.id }) { line(it, if (reasons) why(it) else emptyList()) }
    }

    PartsAskDialog(partsAsk)
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = {}, navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            })
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            if (goal == null) {
                if (stored != null) item("missing") { Text("Task not found.") }
                return@LazyColumn
            }
            item("goal") {
                Column {
                    line(goal.task)
                    val about = listOfNotNull(
                        "${goal.done.size} of ${goal.steps} done".takeIf { goal.steps > 0 },
                        goal.leftMillis.takeIf { it > 0 }?.let { durationWords(it) + " left" },
                    )
                    if (about.isNotEmpty()) Text(about.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                }
            }
            section("Ready", goal.ready)
            section("Blocked", goal.blocked, reasons = true)
            section("Done", goal.done)
        }
    }
}
