package com.lifeops.briefing.ui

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
import com.lifeops.briefing.WidgetConfigStore
import java.time.LocalDate
import kotlinx.coroutines.launch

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

    suspend fun reload() {
        loading = true
        data = TodayRepository.load(context)
        loading = false
    }

    LaunchedEffect(Unit) { reload() }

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
            }
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Today") }) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        // verticalScroll, not a fixed-height Column: the new "This week"/
        // Money/Gym sections (on top of events/tasks/quick actions that were
        // already here) can easily exceed one screen's height, and a plain
        // Column with no scroll silently clips everything below the
        // viewport -- including Quick Actions/"Run catchup", with no way to
        // reach them. The task list below is a plain Column.forEach, not a
        // LazyColumn, specifically so it can live inside this outer scroll
        // (a LazyColumn nested in a scrollable Column needs an unbounded
        // height, which LazyColumn doesn't support) -- fine given this
        // list's realistic size (a handful of outstanding tasks, not a
        // long feed).
        Column(
            modifier = modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
        ) {
            TodaySummary(
                briefing = data.briefing,
                nextTasks = data.nextTasks,
                loading = loading,
                notice = "No widget placed yet. Place the LifeOps widget to start syncing."
                    .takeIf { data.noWidgetPlaced && !loading },
                emptyTasksText = if (loading) {
                    ""
                } else if (data.noWidgetPlaced) {
                    "Place the LifeOps widget on your home screen to start syncing tasks."
                } else {
                    "Nothing outstanding."
                },
                completingTaskId = completingTaskId,
                onComplete = { taskId ->
                    completingTaskId = taskId
                    runAction("Complete") {
                        try {
                            TodayRepository.completeTask(context, taskId)
                        } finally {
                            completingTaskId = null
                        }
                    }
                },
            )
            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            SectionLabel("Quick actions")
            QuickActions(
                enabled = !actionInFlight,
                onLogGym = { runAction("Log gym") { PanelActionsClient.logGym(context) } },
                onSkipGym = { runAction("Skip gym") { PanelActionsClient.skipGym(context) } },
                onBlockToday = {
                    runAction("Block today") { PanelActionsClient.blockDay(context, LocalDate.now().toString()) }
                },
                onBlockTomorrow = {
                    runAction("Block tomorrow") {
                        PanelActionsClient.blockDay(context, LocalDate.now().plusDays(1).toString())
                    }
                },
                onRunCatchup = {
                    // "Run catchup" and the old separate "Force refresh"
                    // button are the SAME action now that both go through
                    // PanelActionsClient.runCatchup/TodayRepository.forceRefresh
                    // (both just enqueue LifeOpsComputeWorker's one-time
                    // compute tick -- see PanelActionsClient.runDomain's own
                    // kdoc) -- merged into one button rather than keeping two
                    // controls that do the exact same thing. Fire-and-forget:
                    // the enqueue is asynchronous, not awaitable from here --
                    // reload() below just re-reads whatever is currently
                    // persisted; a follow-up manual refresh picks up the
                    // tick's result once it lands.
                    TodayRepository.forceRefresh(context)
                    scope.launch {
                        snackbarHostState.showSnackbar("Refresh queued")
                        reload()
                    }
                },
                onOpenPanel = {
                    val baseUrl = WidgetConfigStore.getBaseUrl(context)
                    if (baseUrl == null) {
                        scope.launch { snackbarHostState.showSnackbar("Configure the panel URL in Settings first") }
                    } else {
                        // authenticatedIntent, not a bare PanelActivity.intent(context, baseUrl) --
                        // the latter loads the panel with no ?token=, so the
                        // server never sets its auth cookie (see
                        // PanelActivity.authenticatedIntent's kdoc).
                        context.startActivity(PanelActivity.authenticatedIntent(context, baseUrl))
                    }
                },
            )
        }
    }
}







@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickActions(
    enabled: Boolean,
    onLogGym: () -> Unit,
    onSkipGym: () -> Unit,
    onBlockToday: () -> Unit,
    onBlockTomorrow: () -> Unit,
    onRunCatchup: () -> Unit,
    onOpenPanel: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onRunCatchup, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("Run catchup") }
        ActionPair("Log gym" to onLogGym, "Skip gym" to onSkipGym, enabled)
        ActionPair("Block today" to onBlockToday, "Block tomorrow" to onBlockTomorrow, enabled)
        TextButton(onClick = onOpenPanel, modifier = Modifier.fillMaxWidth()) { Text("Open full panel") }
    }
}

@Composable
private fun ActionPair(first: Pair<String, () -> Unit>, second: Pair<String, () -> Unit>, enabled: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(first, second).forEach { (label, onClick) ->
            FilledTonalButton(onClick = onClick, enabled = enabled, modifier = Modifier.weight(1f)) { Text(label) }
        }
    }
}
