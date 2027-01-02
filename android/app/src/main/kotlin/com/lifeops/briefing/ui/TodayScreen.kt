package com.lifeops.briefing.ui

import com.lifeops.briefing.data.tasteSettings
import com.lifeops.briefing.board.Block
import com.lifeops.briefing.board.BoardData
import com.lifeops.briefing.board.BoardRefresh
import com.lifeops.briefing.board.BoardStore
import com.lifeops.briefing.board.Moment
import com.lifeops.briefing.board.TodayEditor
import com.lifeops.briefing.ui.PartsAsk
import com.lifeops.briefing.ui.PartsAskDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import com.lifeops.briefing.FirstRun
import com.lifeops.briefing.completeRemoteTask
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.produceState
import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.rules.RULES_NOT_RUNNING
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.ai.pressedTasks
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.toSync
import java.time.Instant
import java.time.ZoneId
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.TodayEvent
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.laneState
import androidx.compose.runtime.collectAsState
import com.lifeops.briefing.rules.RoutineRules
import androidx.compose.material3.SnackbarResult
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.SnackbarDuration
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.LocalDateTime
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.TaskCompletion
import com.lifeops.briefing.localTasksChanged
import java.time.LocalDate
import kotlinx.coroutines.launch
import com.lifeops.briefing.availability.NotAvailableException
import com.lifeops.briefing.CalendarWatch
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.PhoneAsks
import com.lifeops.briefing.RoutineFlag
import com.lifeops.briefing.pastDayName
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.NextTask
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.NonCancellable
import com.lifeops.briefing.routines.RoutineView
import com.lifeops.briefing.routines.RoutineLog
import com.lifeops.briefing.routines.quietFor
import com.lifeops.briefing.TodayRepository
import com.lifeops.briefing.TodayData
import com.lifeops.briefing.withLocalTasks
import com.lifeops.briefing.upcomingBusy
import com.lifeops.briefing.PhoneCloud
import android.content.ContentUris
import android.provider.CalendarContract

/**
 * The new home/launcher screen (see [MainActivity]): status badge, the
 * LLM-narrated briefing headline, today's events, this week's notable
 * events, money and gym status cards, next tasks with complete actions, and
 * the web panel.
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
fun TodayScreen(
    modifier: Modifier = Modifier,
    onOpenTask: (String) -> Unit = {},
    onOpenRoutine: (String) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenSystem: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var adding by rememberSaveable { mutableStateOf(false) }
    var data by remember { mutableStateOf(TodayData.EMPTY) }
    // Only before the first load: what is already shown stays while it is read again.
    var loading by remember { mutableStateOf(true) }
    // Ticked FlowSavvy tasks, out of sight while they can still be taken back.
    var sending by remember { mutableStateOf(emptySet<String>()) }
    var shownRemote by remember { mutableStateOf<NextTask?>(null) }
    var calendarOn by remember { mutableStateOf(true) }
    var calendarDenied by remember { mutableStateOf(false) }
    var flowSavvySet by remember { mutableStateOf(true) }
    // Whether anything off this phone is set up that a summary could be waiting on.
    var linked by remember { mutableStateOf(false) }

    var phoneDay by remember { mutableStateOf(emptyList<TodayEvent>()) }
    suspend fun reload() {
        val loaded = TodayRepository.load(context)
        val (today, coming) = withContext(Dispatchers.IO) {
            val tags = LifeOpsDatabase.getInstance(context).tasteSettings()
            PhoneCalendar.addToday(context, loaded.nextTasks).events to
                PhoneCalendar.comingUp(context, loaded.nextTasks, tagSettings = tags)
        }
        PhoneAsks.reread(context)
        phoneDay = today
        data = loaded.copy(briefing = loaded.briefing.copy(notableEvents = coming))
        calendarOn = PhoneCalendar.isOn(context) && PhoneCalendar.hasPermission(context)
        flowSavvySet = WidgetConfigStore.getFlowSavvyBaseUrl(context) != null &&
            WidgetConfigStore.getFlowSavvyToken(context) != null
        linked = flowSavvySet || PhoneCloud.isOn(context) || WidgetConfigStore.getBaseUrl(context) != null
        loading = false
    }

    var routines by remember { mutableStateOf(emptyList<RoutineView>()) }
    var rulesStopped by remember { mutableStateOf(false) }
    suspend fun reloadRoutines() {
        val (views, ruled) = withContext(Dispatchers.IO) { RoutineRules.loadRuled(context) }
        routines = keepOrder(routines, views)
        rulesStopped = RULES_NOT_RUNNING in ruled.nudges
    }
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val saved by remember(db) { db.ownedTaskDao().observeAll() }.collectAsState(null)
    val owned = saved.orEmpty()
    // Again on every return, as access may have been given in Settings meanwhile.
    LifecycleResumeEffect(Unit) {
        scope.launch {
            reload()
            reloadRoutines()
        }
        onPauseOrDispose {}
    }

    fun calendarAllowed() {
        calendarDenied = false
        PhoneCalendar.setOn(context, true)
        CalendarWatch.sync(context)
        LifeOpsComputeWorker.enqueueOnce(context)
        scope.launch { reload() }
    }
    val askCalendar = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) calendarAllowed() else calendarDenied = true
    }

    val suggestion by PhoneAsks.update(context).collectAsState()

    val partsAsk = remember { PartsAsk() }
    PartsAskDialog(partsAsk)

    /** Ticks a task, offering to take it back. */
    fun finishTicked(taskId: String, title: String) {
        scope.launch {
            suspend fun offerUndo(): Boolean {
                snackbarHostState.currentSnackbarData?.dismiss()
                return snackbarHostState.showSnackbar("Done: $title", actionLabel = "Undo", duration = SnackbarDuration.Long) ==
                    SnackbarResult.ActionPerformed
            }
            if (owned.any { it.id == taskId }) {
                suspend fun set(done: Boolean) {
                    TaskCompletion.set(context, db, taskId, done)
                    localTasksChanged(context)
                }
                try {
                    set(true)
                    if (offerUndo()) set(false)
                } catch (e: IllegalArgumentException) {
                    snackbarHostState.showSnackbar(e.message.orEmpty())
                }
                return@launch
            }
            // A FlowSavvy task cannot be reopened from here, so it is sent once undo has passed,
            // or at once if the screen is left first.
            sending = sending + taskId
            var undone = false
            var failure: Exception? = null
            try {
                undone = offerUndo()
            } finally {
                if (!undone) {
                    withContext(NonCancellable) {
                        try {
                            completeRemoteTask(context, taskId)
                        } catch (e: Exception) {
                            failure = e
                        }
                    }
                }
                sending = sending - taskId
            }
            reload()
            failure?.let { snackbarHostState.showSnackbar("Complete failed: ${it.message ?: "unknown error"}") }
        }
    }

    fun complete(taskId: String, title: String) {
        // Only a task kept here can have parts.
        partsAsk.before(listOf(taskId), owned.map { it.toSync() }, "Finish") { finishTicked(taskId, title) }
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
    fun unskip(routineId: String) {
        scope.launch {
            RoutineLog.unskip(context, routineId)
            reloadRoutines()
            reload()
        }
    }
    fun move(routineId: String, from: LocalDate, to: LocalDate) {
        scope.launch {
            val moved = RoutineLog.move(context, routineId, from, to) ?: return@launch
            reloadRoutines()
            reload()
            snackbarHostState.currentSnackbarData?.dismiss()
            val answer = snackbarHostState.showSnackbar(
                "Moved to ${pastDayName(to, LocalDate.now())}", actionLabel = "Undo", duration = SnackbarDuration.Long,
            )
            if (answer == SnackbarResult.ActionPerformed) {
                RoutineLog.moveBack(context, routineId, moved)
                reloadRoutines()
                reload()
            }
        }
    }
    val hours = rememberPlanningHours()
    val board = data.nextTasks.copy(events = phoneDay)
    val tasks by computed(board, owned, hours, initial = board) { withLocalTasks(board, owned, hours, busy = upcomingBusy(context)) }
    val shownTasks = tasks.copy(tasks = tasks.tasks.filterNot { it.id in sending })
    val open = owned.filter { !it.completed }.map { it.id to it.title } + shownTasks.tasks.map { it.id to it.title }
    // The same verdicts the task list works out, so the two screens cannot disagree.
    val now = Instant.now()
    val zone = ZoneId.systemDefault()
    val lastDeadline = owned.filter { !it.completed }.mapNotNull { it.deadlineEpochMillis }.maxOrNull()
    val busyTime by produceState<List<TimeSpan>?>(null, lastDeadline, calendarOn) {
        value = withContext(Dispatchers.IO) {
            val endOfToday = LocalDate.now().plusDays(1).atStartOfDay(zone).toInstant()
            PhoneCalendar.busy(context, now, maxOf(endOfToday, lastDeadline?.let(Instant::ofEpochMilli) ?: endOfToday))
        }
    }
    val verdicts by computed(saved, hours, busyTime, now.epochSecond / 60, initial = null) {
        val busy = busyTime
        if (saved == null || busy == null) null else ownedFits(owned, hours, now, zone, busy)
    }
    val synced = owned.map { it.toSync() }
    val pressed = pressedTasks(synced, verdicts.orEmpty())
    // What the day's schedule has work for.
    val planned by computed(owned, hours, busyTime, now.epochSecond / 60, initial = emptySet()) {
        busyTime?.let { busy -> plannedToday(synced, busy, hours, now, zone) } ?: emptySet()
    }
    val update = suggestion?.takeIf { verdicts != null && it.current(pressed, now.toEpochMilli(), zone) }?.text
    // A ticked FlowSavvy task has not been sent yet, so it is not asked for here either.
    val remote = data.nextTasks.tasks.map { it.id to it.title }
    val ranked = rankSign(data.briefing.quietFor(routines).reasons, synced, verdicts.orEmpty(), shownTasks.events,
        flowSavvySet, now, zone)
    val asked = ranked.items.filterNot { reason -> reason.title?.let { reasonTaskId(it, remote) } in sending }

    fun openTask(taskId: String) {
        if (owned.any { it.id == taskId }) onOpenTask(taskId) else shownRemote = shownTasks.tasks.find { it.id == taskId }
    }

    /** The phone's calendar, at the day and time of the event. */
    fun openEvent(at: String) {
        val millis = eventMillis(at) ?: return
        val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time")
        ContentUris.appendId(uri, millis)
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri.build())) }
            .onFailure { scope.launch { snackbarHostState.showSnackbar("No calendar app") } }
    }

    fun routineActions(view: RoutineView) = RowActions(
        onDone = { log(view.routine.id, view.routine.title, false) },
        onSkip = { log(view.routine.id, view.routine.title, true) }.takeUnless { view.skipped },
        onUnskip = { unskip(view.routine.id) }.takeIf { view.skipped },
        onOpen = { onOpenRoutine(view.routine.id) },
        done = view.alreadyDone(),
    )

    fun reasonActions(reason: AttentionReason): RowActions {
        routines.firstOrNull { it.routine.id == reason.domain }?.let { return routineActions(it) }
        if (reason.domain == "system") return RowActions(onOpen = onOpenSystem)
        if (reason.domain == "event") {
            val start = shownTasks.events.firstOrNull { it.title == reason.title }?.start
            return RowActions(onOpen = start?.let { { openEvent(it) } })
        }
        val taskId = reason.taskId
            ?: reason.title?.takeIf { reason.domain == "coursework" }?.let { reasonTaskId(it, open) }
            ?: return RowActions()
        val title = open.first { it.first == taskId }.second
        return RowActions(onDone = { complete(taskId, title) }, onOpen = {
            if (owned.any { it.id == taskId }) onOpenTask(taskId) else openTask(taskId)
        })
    }

    var layout by remember { mutableStateOf(BoardStore.today(context)) }
    var editingToday by rememberSaveable { mutableStateOf(false) }
    val sections by produceState(
        initialValue = todaySections(
            layout.scenes.filter { it.enabled && it.condition == null }.flatMap { it.blocks }.filter { it.showIf == null },
            Moment(LocalDateTime.now()),
        ),
        layout, saved, sending, data, calendarOn, now.epochSecond / 60,
    ) {
        suspend fun read(): Pair<List<Block>, List<TodaySection>> {
            // A ticked task leaves a list of its own at once, as it does the main one.
            val moment = BoardData.moment(context).let { m -> m.copy(tasks = m.tasks.filterNot { it.id in sending }) }
            val fetched = withContext(Dispatchers.IO) { BoardData.fetched(context) }
            return BoardData.resolver.active(layout, moment).second to
                resolveToday(layout, moment, BoardData.resolver, fetched)
        }
        if (with(BoardRefresh) { layout.looksAtPlace() }) BoardData.locate(context)
        val (blocks, first) = read()
        value = first
        // Travel times and headlines are only as new as the last time someone asked.
        if (blocks.any { it.content is Block.Content.Commute || it.content is Block.Content.News }) {
            BoardData.fetch(context, blocks)
            value = read().second
        }
    }
    if (editingToday) TodayEditor(layout, { layout = it }) { editingToday = false }

    shownRemote?.let { task ->
        AlertDialog(
            onDismissRequest = { shownRemote = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RoundCheck(false, MaterialTheme.colorScheme.outline, "Done: ${task.title}") {
                        shownRemote = null
                        complete(task.id, task.title)
                    }
                    Text(task.title, Modifier.padding(start = 4.dp))
                }
            },
            text = { Text(listOfNotNull("FlowSavvy", task.start?.take(16)?.replace('T', ' ')).joinToString(" \u00b7 ")) },
            confirmButton = { TextButton(onClick = { shownRemote = null }) { Text("Close") } },
        )
    }

    val missing = listOfNotNull(
        MissingSource("Allow calendar") {
            if (PhoneCalendar.hasPermission(context)) {
                calendarAllowed()
            } else if (calendarDenied) {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.fromParts("package", context.packageName, null)),
                )
            } else {
                askCalendar.launch(Manifest.permission.READ_CALENDAR)
            }
        }.takeIf { !calendarOn && FirstRun.wantsTasks(context) },
        MissingSource("Rule script not running", onOpenSettings).takeIf { rulesStopped },
    )

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0),
        floatingActionButton = {
            AddFab("Add a task", { adding = true })
        },
    ) { padding ->
        Column(modifier = modifier.fillMaxSize().padding(padding)) {
            // The sign's colour runs under the status bar and stays put.
            Box(Modifier.fillMaxWidth().background(signColor()).statusBarsPadding())
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                TonightBudget(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                fun due(view: RoutineView) = !view.skipped &&
                    view.summary().flag.let { it == RoutineFlag.DUE || it == RoutineFlag.LATE }
                TodaySummary(
                    // A routine skipped or done today stops asking here; the next
                    // refresh recomputes the rest.
                    briefing = data.briefing.quietFor(routines).copy(reasons = asked),
                    nextTasks = shownTasks,
                    later = laterTasks(shownTasks, synced, planned, now, zone),
                    pressing = pressingForOverview(synced, verdicts.orEmpty(), planned, hours, now, zone),
                    loading = loading || verdicts == null,
                    oldOverdue = ranked.oldOverdue,
                    notes = taskNotes(synced, verdicts.orEmpty(), LocalDate.now(), zone, hours),
                    notice = "".takeIf { linked && !data.computed && !loading },
                    onComplete = { taskId -> open.firstOrNull { it.first == taskId }?.let { complete(taskId, it.second) } },
                    onOpenTask = ::openTask,
                    routines = routines.filter { it.isOpen() }.map { view ->
                        val summary = view.summary()
                        RoutineLane(
                            view.routine.id, view.routine.title, summary.laneState, routineActions(view),
                            due = due(view),
                            lastDone = view.doneDays.maxOrNull(),
                            onMove = { from, to -> move(view.routine.id, from, to) },
                        )
                    },
                    reasonActions = ::reasonActions,
                    gym = routines.firstOrNull { it.routine.id == "gym" }?.let(::routineActions) ?: RowActions(),
                    footer = listOfNotNull(
                        data.briefing.fetchedAtEpochMillis?.takeIf { it > 0 }?.let {
                            "Updated ${((System.currentTimeMillis() - it) / 60_000).coerceAtLeast(0)} min ago."
                        },
                    ).joinToString(" "),
                    update = update,
                    refresh = { RefreshButton { scope.launch { reload() } } },
                    missing = missing,
                    onAddTask = { adding = true }
                        .takeIf { saved != null && owned.isEmpty() && !loading && shownTasks.tasks.isEmpty() },
                    onOpenEvent = ::openEvent,
                    sections = sections,
                    gymDue = routines.firstOrNull { it.routine.id == "gym" }?.let { it.isOpen() && due(it) },
                )
                TodayCosts(Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                TextButton(onClick = { editingToday = true }, Modifier.padding(horizontal = 8.dp)) { Text("Edit Overview") }
                // The last row scrolls clear of the add button.
                Spacer(Modifier.height(88.dp))
            }
        }
    }
    if (adding) {
        // A new item has no panel, so nothing asks for another task or a limit.
        TaskEditorHost(null, owned, now, verdicts.orEmpty(), emptyMap(),
            onAddNext = {}, onOpenLimit = {}, onClose = { adding = false })
    }
}
