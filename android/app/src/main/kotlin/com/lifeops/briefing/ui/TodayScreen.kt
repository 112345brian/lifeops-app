package com.lifeops.briefing.ui

import androidx.compose.ui.platform.LocalContext
import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.TodayEvent
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.laneState
import androidx.compose.runtime.collectAsState
import com.lifeops.briefing.rules.RoutineRules
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.PanelActivity
import com.lifeops.briefing.currentNudges
import java.time.LocalDateTime
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.TaskCompletion
import com.lifeops.briefing.localTasksChanged
import java.time.LocalDate
import kotlinx.coroutines.launch
import com.lifeops.briefing.availability.NotAvailableException

/**
 * The new home/launcher screen (see [MainActivity]): status badge, the
 * LLM-narrated briefing headline, today's events, this week's notable
 * events, money and gym status cards, next tasks with complete actions, and
 * the quick actions docs/lifeops_capability_todo.md's "Full App Home"
 * section calls out (run catchup, log gym, skip gym, block today/tomorrow,
 * refresh widget/briefing, open full panel).
 *
 * The money/gym/notable-events sections are all pure reads of fields
 * [TodayData.briefing] ([com.lifeops.briefing.data.BriefingState]) already
 * carries -- this screen previously only ever rendered
 * `data.nextTasks.events` (today-only) and left `data.briefing.notableEvents`
 * /`discretionaryDollars`/`gymLast7d` etc. unrendered even though
 * [BriefingWidget][com.lifeops.briefing.BriefingWidget] (the Glance home
 * screen widget) already surfaces all of it. Reuses that widget's own
 * presentation logic (`moneyStatPresentation`, `gymFallbackStatPresentation`,
 * `notableEventDay`/`notableEventTime`, all `internal` in BriefingWidget.kt)
 * rather than re-deriving the same formatting/framing decisions here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var data by remember { mutableStateOf(TodayData.EMPTY) }
    var loading by remember { mutableStateOf(true) }
    var actionInFlight by remember { mutableStateOf(false) }
    // Which task's checkbox is showing a transient "completing" state --
    // NOT "this task is complete": completion is reflected by the task
    // disappearing from data.nextTasks.tasks after reload(). Tracked here
    // (rather than as permanent per-row remembered state in TaskRow) so a
    // failed completeTask() call correctly reverts the checkbox instead of
    // leaving it stuck checked forever with no task actually completed.
    var completingTaskId by remember { mutableStateOf<String?>(null) }

    var phoneDay by remember { mutableStateOf(emptyList<TodayEvent>()) }
    suspend fun reload() {
        loading = true
        data = TodayRepository.load(context)
        phoneDay = withContext(Dispatchers.IO) { PhoneCalendar.addToday(context, data.nextTasks) }.events
        loading = false
    }

    var routines by remember { mutableStateOf(emptyList<RoutineView>()) }
    var nudges by remember { mutableStateOf(emptyList<String>()) }
    suspend fun reloadRoutines() {
        val (views, current) = withContext(Dispatchers.IO) {
            val (views, ruled) = RoutineRules.loadRuled(context)
            views to currentNudges(context, LifeOpsDatabase.getInstance(context), ruled, LocalDateTime.now())
        }
        routines = keepOrder(routines, views)
        nudges = current
    }
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val owned by remember(db) { db.ownedTaskDao().observeAll() }.collectAsState(emptyList())
    LaunchedEffect(Unit) {
        reload()
        reloadRoutines()
    }

    fun runAction(label: String, block: suspend () -> Unit) {
        if (actionInFlight) return
        actionInFlight = true
        scope.launch {
            try {
                block()
                snackbarHostState.showSnackbar("$label done")
            } catch (e: Exception) {
                snackbarHostState.showSnackbar("$label failed: ${e.message ?: "unknown error"}")
            } finally {
                actionInFlight = false
                reload()
                reloadRoutines()
            }
        }
    }

    /** A swipe: record it, then offer to take it back. */
    fun log(routineId: String, title: String, skipped: Boolean) {
        scope.launch {
            if (!skipped && routines.any { it.routine.id == routineId && it.alreadyDone() }) {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar("$title is already done")
                return@launch
            }
            val event = try {
                RoutineLog.mark(context, routineId, skipped, routines.firstOrNull { it.routine.id == routineId }?.gate)
            } catch (e: NotAvailableException) {
                reloadRoutines()
                snackbarHostState.showSnackbar(e.message.orEmpty())
                return@launch
            }
            reloadRoutines()
            reload()
            snackbarHostState.currentSnackbarData?.dismiss()
            if (skipped && routines.none { it.routine.id == routineId && it.loggedSkip }) {
                // Done already beats a skip, so there is nothing to record.
                RoutineLog.undo(context, routineId, event)
                snackbarHostState.showSnackbar("$title is already done")
                return@launch
            }
            val answer = snackbarHostState.showSnackbar(
                if (skipped) "Skipped $title" else "Done: $title", actionLabel = "Undo", duration = SnackbarDuration.Long,
            )
            if (answer == SnackbarResult.ActionPerformed) {
                RoutineLog.undo(context, routineId, event)
                reloadRoutines()
                reload()
            }
        }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Column(modifier = modifier.fillMaxSize().padding(padding)) {
            // The sign's colour runs under the status bar and stays put.
            Box(Modifier.fillMaxWidth().background(signColor()).statusBarsPadding())
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                TodaySummary(
                    // A routine skipped or done today stops asking here; the next
                    // refresh recomputes the rest.
                    briefing = data.briefing.quietFor(routines),
                    nextTasks = withLocalTasks(data.nextTasks.copy(events = phoneDay), owned,
                        rememberPlanningHours()),
                    loading = loading,
                    notice = "No summary yet.".takeIf { !data.computed && !loading },
                    emptyTasksText = if (loading || !data.computed) "" else "Nothing outstanding.",
                    completingTaskId = completingTaskId,
                    onComplete = { taskId ->
                        completingTaskId = taskId
                        runAction("Complete") {
                            try {
                                if (owned.any { it.id == taskId }) {
                                    TaskCompletion.set(context, db, taskId, true)
                                    localTasksChanged(context)
                                } else {
                                    TodayRepository.completeTask(context, taskId)
                                }
                            } finally {
                                completingTaskId = null
                            }
                        }
                    },
                    routines = routines.filter { it.isOpen() }.map { view ->
                        RoutineLane(
                            view.routine.id, view.routine.title, view.summary().laneState,
                            onDone = { log(view.routine.id, view.routine.title, false) },
                            onSkip = { log(view.routine.id, view.routine.title, true) },
                        )
                    },
                    reasonSwipe = { reason ->
                        val view = routines.firstOrNull { it.routine.id == reason.domain }
                        if (view == null) {
                            ReasonSwipe()
                        } else {
                            ReasonSwipe(
                                onDone = { log(view.routine.id, view.routine.title, false) },
                                onSkip = { log(view.routine.id, view.routine.title, true) },
                            )
                        }
                    },
                    nudges = nudges,
                    footer = listOfNotNull(
                        data.briefing.fetchedAtEpochMillis?.takeIf { it > 0 }?.let {
                            "Updated ${((System.currentTimeMillis() - it) / 60_000).coerceAtLeast(0)} min ago."
                        },
                    ).joinToString(" "),
                )
                RefreshButton(Modifier.padding(start = 4.dp)) { scope.launch { reload() } }
                MoreMenu(
                    enabled = !actionInFlight,
                    actions = listOf(
                        "Refresh now" to {
                            TodayRepository.forceRefresh(context)
                            scope.launch {
                                snackbarHostState.showSnackbar("Refresh queued")
                                reload()
                            }
                            Unit
                        },
                        *listOfNotNull(
                            ("Skip gym today" to { runAction("Skip gym") { PanelActionsClient.skipGym(context); Unit } })
                                .takeIf { routines.any { it.routine.id == "gym" } },
                        ).toTypedArray(),
                        "Block today" to {
                            runAction("Block today") { PanelActionsClient.blockDay(context, LocalDate.now().toString()) }
                        },
                        "Block tomorrow" to {
                            runAction("Block tomorrow") {
                                PanelActionsClient.blockDay(context, LocalDate.now().plusDays(1).toString())
                            }
                        },
                        "Open web panel" to {
                            val baseUrl = WidgetConfigStore.getBaseUrl(context)
                            if (baseUrl == null) {
                                scope.launch { snackbarHostState.showSnackbar("Set the web panel address in Settings first") }
                            } else {
                                context.startActivity(PanelActivity.authenticatedIntent(context, baseUrl))
                            }
                            Unit
                        },
                    ),
                )
            }
        }
    }
}

@Composable
private fun MoreMenu(enabled: Boolean, actions: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(start = 4.dp, bottom = 12.dp)) {
        TextButton(onClick = { open = true }, enabled = enabled) { Text("More actions") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            actions.forEach { (label, run) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; run() })
            }
        }
    }
}
