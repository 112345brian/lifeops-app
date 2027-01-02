package com.lifeops.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.reports.IdleState
import com.lifeops.briefing.reports.estimateVsSpent
import com.lifeops.briefing.reports.idleStep
import com.lifeops.briefing.reports.minutesUntil
import com.lifeops.briefing.reports.ownEstimateMillis
import com.lifeops.briefing.reports.totals
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.ScreenTitle
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
/** Estimate against time spent, over finished tasks. [onOpenTask] shows one on the Tasks page. */
@Composable
internal fun ReportsPage(tasks: List<SyncTask>, onOpenTask: (String) -> Unit) {
    val listed = remember(tasks) { estimateVsSpent(tasks) }
    val untimed = tasks.count { it.completed && it.spentDurationMillis == 0L }
    val all = totals(listed)
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Reports")
        LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
            note("${durationWords(all.spentMillis)} spent, ${durationWords(all.estimateMillis)} estimated " +
                "over ${all.tasks} finished tasks")
            if (untimed > 0) note("$untimed more have no time recorded")
            items(listed, key = { it.id }) { task ->
                Line(task.title, "${durationWords(task.spentDurationMillis)} spent, " +
                    durationWords(task.ownEstimateMillis) +
                    (if (task.estimateGuessed) " guessed" else " estimated")) { onOpenTask(task.id) }
            }
        }
    }
}

private fun LazyListScope.note(text: String) = item {
    Text(text, Modifier.padding(16.dp, 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Line(left: String, right: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp, 4.dp)) {
        Text(left, Modifier.weight(1f))
        Text(right)
    }
}

private const val IDLE_LOOK_MS = 15_000L

/** Since the last key or mouse move anywhere; null where this system cannot say. */
internal fun systemIdleMillis(): Long? = try {
    val info = WinUser.LASTINPUTINFO()
    if (!User32.INSTANCE.GetLastInputInfo(info)) null
    // Both are 32-bit counters that wrap; their difference does not care.
    else (Kernel32.INSTANCE.GetTickCount() - info.dwTime).toLong() and 0xFFFFFFFFL
} catch (e: LinkageError) {
    null
}

/** Asks what to do with a running timer once the user is back from being away. */
@Composable
internal fun IdleTimerPrompt(
    tasks: List<SyncTask>, timers: Map<String, Long>, commands: TaskCommands?,
    idle: () -> Long? = ::systemIdleMillis,
    clock: () -> Long = System::currentTimeMillis,
    every: Long = IDLE_LOOK_MS,
) {
    if (commands == null) return
    var state by remember { mutableStateOf(IdleState()) }
    val running by rememberUpdatedState(timers)
    val timing = timers.isNotEmpty()
    LaunchedEffect(timing) {
        if (!timing) state = IdleState()
        else while (true) {
            state = idleStep(state, clock(), idle(), running)
            delay(every)
        }
    }
    val away = state.awaySince ?: return
    val stops = minutesUntil(away, timers)
    if (stops.isEmpty()) return
    val at = Instant.ofEpochMilli(away).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
    val names = stops.keys.joinToString(", ") { id -> tasks.find { it.id == id }?.title ?: "a task" }
    fun answered() { state = state.copy(awaySince = null) }
    AlertDialog(
        onDismissRequest = ::answered,
        title = { Text("Still timing $names") },
        text = { Text("Nothing was touched since $at. Keep the time, or stop the timer as of then?") },
        confirmButton = {
            TextButton(onClick = {
                answered()
                stops.forEach { (id, minutes) -> commands.stopTimer(id, null, minutes) }
            }) { Text("Stop at $at") }
        },
        dismissButton = { TextButton(onClick = ::answered) { Text("Keep the time") } },
    )
}
