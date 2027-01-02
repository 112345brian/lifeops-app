package com.lifeops.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import com.lifeops.briefing.ui.LocalCosts
import com.lifeops.briefing.calendar.locked as lockedTo
import com.lifeops.briefing.sync.moveOf
import com.lifeops.briefing.sync.withMoves
import com.lifeops.briefing.scheduling.TimeSpan
import androidx.compose.runtime.collectAsState
import com.lifeops.briefing.ai.Refresher
import com.lifeops.briefing.taste.Choice
import com.lifeops.briefing.taste.remembering
import com.lifeops.briefing.taste.tasteNote
import com.lifeops.briefing.ai.askSummary
import com.lifeops.briefing.ai.pressedTasks
import com.lifeops.briefing.ui.computed
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.ai.provider
import java.time.Instant
import java.time.ZoneId
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.RoutineEdit
import com.lifeops.briefing.sync.RoutineDef
import com.lifeops.briefing.sync.newRoutineId
import com.lifeops.briefing.attach.Proposal
import com.lifeops.briefing.attach.ProposalState
import com.lifeops.briefing.attach.ProposedStep
import com.lifeops.briefing.attach.acceptProposal
import com.lifeops.briefing.ui.BreakdownActions
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.lifeops.briefing.FlowSavvyClient
import com.lifeops.briefing.ui.LifeOpsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime

private const val REFRESH_EVERY_MS = 5 * 60 * 1000L
/** Local files only, so changes from the phone or the MCP server show up soon. */
private const val TASKS_EVERY_MS = 20 * 1000L
private const val SYNC_EVERY_MS = 60 * 1000L

/** Does [change] for every task, then says which could not be done. */
internal fun eachOf(ids: Collection<String>, change: (String) -> Unit) {
    val failures = ids.mapNotNull { runCatching { change(it) }.exceptionOrNull()?.message }
    check(failures.isEmpty()) { "${failures.size} of ${ids.size}: ${failures.first()}" }
}

fun main() = application {
    var frame by remember { mutableStateOf<ComposeWindow?>(null) }
    // Ctrl+K, from anywhere in the window.
    val searching = remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(Page.TODAY) }
    val shortcuts = remember { Shortcuts() }
    LifeOpsTray(onOpen = { frame?.bringToFront() }, onQuit = ::exitApplication)
    Window(
        onCloseRequest = ::exitApplication,
        title = "LifeOps",
        state = rememberWindowState(size = DpSize(1060.dp, 720.dp)),
        onPreviewKeyEvent = { event ->
            val search = event.type == KeyEventType.KeyDown && event.isCtrlPressed && event.key == Key.K
            if (search) searching.value = true
            search
        },
        // Only what nothing on screen took.
        onKeyEvent = { shortcuts.handle(it, page) { to -> page = to } },
    ) {
        LaunchedEffect(Unit) {
            window.iconImages = windowIcons()
            frame = window
        }
        val settings = remember { DesktopSettings() }
        var config by remember { mutableStateOf(settings.load()) }
        var state by remember { mutableStateOf(DesktopState()) }
        var completing by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        var shared by remember { mutableStateOf(TaskList()) }
        val store = remember {
            TaskStore(news = DesktopBriefingStore()).also {
                it.importFolder(settings.oldSyncDir())
                runCatching { moveLocalHours(settings, it) }
            }
        }
        val cloud = remember { DesktopCloud() }
        var syncKey by remember { mutableStateOf(runCatching { cloud.key() }.getOrDefault("")) }
        var syncProblem by remember { mutableStateOf<String?>(null) }
        var suggestion by remember { mutableStateOf<Suggestion?>(null) }

        val refresher = remember { Refresher() }
        val refreshState by refresher.state.collectAsState()

        var routineEdits by remember { mutableStateOf(cloud.routineEdits()) }
        var completionMoves by remember { mutableStateOf(cloud.completionMoves()) }
        var eventRequests by remember { mutableStateOf(cloud.eventRequests()) }
        var routineDefs by remember { mutableStateOf(cloud.routineDefs()) }

        var breakdowns by remember { mutableStateOf(DesktopBreakdowns()) }
        var attachProblem by remember { mutableStateOf<Pair<String, String>?>(null) }
        val attachments = remember { AttachmentStore() }
        suspend fun readBreakdowns() {
            breakdowns = withContext(Dispatchers.IO) {
                runCatching { loadBreakdowns(TaskStore.defaultStateDir(), System.currentTimeMillis()) }.getOrDefault(breakdowns)
            }
        }
        // What could not be saved stays on screen: the sync reads again at once.
        val unsaved = remember { mutableStateListOf<Unsaved>() }
        /** Runs one change, if any, then reads the tasks again. */
        suspend fun tasksAfter(retry: (() -> Unit)? = null, change: TaskStore.() -> Unit) {
            var failure: Throwable? = null
            shared = withContext(Dispatchers.IO) {
                failure = runCatching { store.change() }.exceptionOrNull()
                runCatching { store.list() }
                    .getOrElse { shared.copy(problem = "Could not read tasks: ${it.message}") }
            }
            failure?.let { unsaved.add(Unsaved("Could not save: ${it.message}", retry)) }
        }
        /** Shares the tasks with the phone, then shows what came back. */
        suspend fun syncNow(freshSnapshot: Boolean = false) {
            syncProblem = withContext(Dispatchers.IO) { cloud.sync(store, freshSnapshot) }
            tasksAfter {}
        }
        val commands = remember(store) {
            object : TaskCommands {
                private fun run(change: TaskStore.() -> Unit) {
                    scope.launch { tasksAfter(change = change); syncNow() }
                }
                /** As [run], but what was typed can be tried again if it fails. */
                private fun kept(change: TaskStore.() -> Unit) {
                    scope.launch { tasksAfter({ kept(change) }, change); syncNow() }
                }
                override fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String, recurrenceJson: String?,
                    availableFrom: String, tags: List<String>, extras: TaskExtras) {
                    // Kept across tries, so one that failed after adding does not add twice.
                    var made: String? = null
                    kept {
                        val id = made ?: add(title, minutes, due, priority, kind, recurrenceJson, availableFrom, tags,
                            extras = extras).id.also { made = it }
                        if (extras.breakDown) ask(id, System.currentTimeMillis(), breakdown = true)
                    }
                }
                override fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String,
                    availableFrom: String?, tags: List<String>, extras: TaskExtras) =
                    kept { edit(id, title, minutes, due, priority, kind, availableFrom, tags, extras = extras) }
                override fun setCompleted(id: String, completed: Boolean) = run { setCompleted(id, completed) }
                override fun delete(id: String) = run { delete(id) }
                override fun logTime(id: String, minutes: Long) = run { logTime(id, minutes) }
                override fun startTimer(id: String) = run { startTimer(id) }
                override fun stopTimer(id: String, part: String?, minutes: Long?) = run { stopTimer(id, part, minutes) }
                override fun fixLast(id: String, minutes: Long) = run { fixLast(id, minutes) }
                override fun change(id: String, edit: (SyncTask) -> SyncTask) = run { update(id, edit) }
                // One change, so the two cannot run out of order.
                override fun finish(id: String, edit: (SyncTask) -> SyncTask) = run { update(id, edit); setCompleted(id, true) }
                override fun remember(made: List<Choice>) = run { changeHours(remembering(storedHours(), made)) }
                override fun finishItem(id: String, item: String) = run { finishItem(id, item) }
                override fun undoBreakdown(id: String) = run { unbreak(id) }
                override fun changeAll(edits: Map<String, (SyncTask) -> SyncTask>) =
                    run { eachOf(edits.keys) { update(it, edits.getValue(it)) } }
                override fun completeAll(ids: List<String>) = run { eachOf(ids) { setCompleted(it, true) } }
                override fun deleteAll(ids: List<String>) = run { eachOf(ids) { delete(it) } }
            }
        }
        LaunchedEffect(store) {
            while (true) {
                tasksAfter {}
                suggestion = withContext(Dispatchers.IO) { Suggestion.load(TaskStore.defaultStateDir()) }
                readBreakdowns()
                delay(TASKS_EVERY_MS)
            }
        }
        /** One change about [task]'s attachments, then the phone is told. */
        fun attaching(task: String, change: () -> Unit) {
            scope.launch {
                val failure = withContext(Dispatchers.IO) { runCatching(change).exceptionOrNull() }
                attachProblem = failure?.let { task to (it.message ?: "Could not save") }
                tasksAfter {}
                readBreakdowns()
                syncNow()
            }
        }
        fun addFiles(task: String, files: List<File>) = attaching(task) {
            // One that cannot be attached does not keep the others out.
            val problems = files.mapNotNull { file ->
                runCatching { attachments.addFile(task, file) }.exceptionOrNull()?.let { "${file.name}: ${it.message}" }
            }
            require(problems.isEmpty()) { problems.joinToString(", ") }
        }
        fun actions(task: String) = object : BreakdownActions {
            override fun breakDown() = attaching(task) { store.ask(task, System.currentTimeMillis(), breakdown = true) }
            override fun pickFiles() {
                chooseFiles().takeIf { it.isNotEmpty() }?.let { addFiles(task, it) }
            }
            override fun addLink(url: String) = attaching(task) { attachments.addLink(task, url) }
            override fun addNote(text: String) = attaching(task) { attachments.addNote(task, text) }
            override fun remove(id: String) = attaching(task) { attachments.remove(id) }
            override fun askTotal() = attaching(task) {
                store.ask(task, System.currentTimeMillis(), breakdown = true, estimate = true)
            }
            override fun accept(proposal: Proposal, kept: List<ProposedStep>, keepTotal: Boolean) = attaching(task) {
                store.update(task) { acceptProposal(it, proposal.shape, kept, keepTotal) }
                attachments.decide(proposal.id, ProposalState.ACCEPTED)
            }
            override fun reject(proposal: Proposal) = attaching(task) {
                attachments.decide(proposal.id, ProposalState.REJECTED)
            }
        }
        val tasks = remember(config) {
            if (config.canReachFlowSavvy) {
                FlowSavvyTasks(FlowSavvyClient(config.flowSavvyUrl, config.flowSavvyToken))
            } else {
                null
            }
        }

        suspend fun reload() {
            state = withContext(Dispatchers.IO) {
                refresh(state, cloud.snapshotFile, tasks, LocalDateTime.now())
            }
        }

        LaunchedEffect(Unit) {
            while (true) {
                syncNow()
                // A snapshot that just arrived shows without waiting for the next refresh.
                reload()
                delay(SYNC_EVERY_MS)
            }
        }

        LaunchedEffect(config) {
            while (true) {
                reload()
                delay(REFRESH_EVERY_MS)
            }
        }

        val dark = when (config.theme) {
            ThemeChoice.Auto -> isSystemInDarkTheme()
            ThemeChoice.Light -> false
            ThemeChoice.Dark -> true
        }
        LifeOpsTheme(darkTheme = dark) {
            // Read again each minute, so a line leaves at midnight or a deadline with nothing else changing.
            val minute = System.currentTimeMillis() / 60_000
            val pressed by computed(shared.tasks, shared.hourSets, config.hoursPerDay, config.hoursByDay, state.snapshot, minute, initial = null) {
                val zone = ZoneId.systemDefault()
                pressedTasks(shared.tasks, syncFits(shared.tasks, config.workHours.including(shared.hourSets),
                    Instant.now(), zone, state.snapshot?.busyTime().orEmpty()))
            }
            val shownSuggestion = suggestion?.takeIf { note ->
                pressed?.let { note.current(it, System.currentTimeMillis()) } == true
            }?.text
            CompositionLocalProvider(LocalCosts provides desktopCosts(shared, config.ai) { changes ->
                scope.launch {
                    tasksAfter { changeCosts(changes) }
                    syncNow()
                }
            }) {
            WatchTyping(shortcuts) { DesktopApp(
                state = state,
                page = page,
                onPage = { page = it },
                scheduled = store::scheduled,
                config = config,
                onSaveConfig = {
                    settings.save(it)
                    config = it
                },
                onRefresh = {
                    // Held here, so a change of settings meanwhile does not move the answer to another model.
                    val ai = config.ai
                    refresher.start(
                        reload = { syncNow(freshSnapshot = true); reload() },
                        judge = {
                            val zone = ZoneId.systemDefault()
                            val list = store.list()
                            val now = Instant.now()
                            val hours = config.workHours.including(list.hourSets)
                            val fits = syncFits(list.tasks, hours, now, zone,
                                state.snapshot?.busyTime().orEmpty())
                            askSummary(list.tasks, state.snapshot?.calendar.orEmpty(), fits, hours, now, zone,
                                tasteNote(store.storedHours())) {
                                ai.provider().complete(it, 30)
                            }
                        },
                        keep = {
                            it.save(TaskStore.defaultStateDir())
                            suggestion = it
                            // The phone gets it too; a failure shows in the sync line.
                            scope.launch { syncProblem = withContext(Dispatchers.IO) { cloud.publishSuggestion() } }
                        },
                    )
                },
                syncProblem = syncProblem,
                syncStatus = cloud.lastSynced?.let { ageText(it, System.currentTimeMillis()).replace("updated", "Synced") }
                    ?: "Not synced yet",
                syncKey = syncKey,
                onNewKey = {
                    scope.launch {
                        syncProblem = withContext(Dispatchers.IO) { cloud.newKey(store) }
                        syncKey = withContext(Dispatchers.IO) { runCatching { cloud.key() }.getOrDefault("") }
                        tasksAfter {}
                    }
                },
                shared = shared,
                unsaved = unsaved,
                onDismissUnsaved = { unsaved.remove(it) },
                onTag = { action ->
                    scope.launch {
                        tasksAfter { applyTag(action) }
                        syncNow()
                    }
                },
                onHours = { changes ->
                    scope.launch {
                        tasksAfter { changeHours(changes) }
                        syncNow()
                    }
                },
                suggestion = shownSuggestion,
                refreshState = refreshState,
                commands = commands,
                searching = searching,
                breakdowns = DesktopBreakdownHost(breakdowns, ::actions, ::addFiles, attachProblem),
                completingTaskId = completing,
                routineEdits = routineEdits,
                completionMoves = completionMoves,
                eventRequests = eventRequests,
                onEventRequest = { request ->
                    scope.launch {
                        eventRequests = withContext(Dispatchers.IO) {
                            runCatching { cloud.requestEvent(request) }
                            cloud.eventRequests()
                        }
                        syncNow()
                    }
                },
                shortcuts = shortcuts,
                routineDefs = routineDefs,
                onRoutineDef = { routine, was, shape ->
                    scope.launch {
                        routineDefs = withContext(Dispatchers.IO) {
                            runCatching {
                                cloud.defineRoutine(RoutineDef.new(routine ?: newRoutineId(shape.title), was, shape))
                            }
                            cloud.routineDefs()
                        }
                        syncNow()
                    }
                },
                onMoveDone = { routine, from, to ->
                    scope.launch {
                        completionMoves = withContext(Dispatchers.IO) {
                            runCatching {
                                cloud.snapshot()?.withMoves(cloud.completionMoves())?.moveOf(routine, from, to)
                                    ?.let(cloud::moveCompletion)
                            }
                            cloud.completionMoves()
                        }
                        syncNow()
                    }
                },
                onRoutineEdit = { routine, window, notBefore ->
                    scope.launch {
                        routineEdits = withContext(Dispatchers.IO) {
                            runCatching { cloud.editRoutine(RoutineEdit.new(routine, window, notBefore)) }
                            cloud.routineEdits()
                        }
                        syncNow()
                    }
                },
                onComplete = tasks?.takeIf { state.live }?.let { live ->
                    { taskId ->
                        if (completing == null) {
                            completing = taskId
                            scope.launch {
                                val failure = withContext(Dispatchers.IO) { runCatching { live.complete(taskId) } }
                                    .exceptionOrNull()
                                reload()
                                if (failure != null) {
                                    state = state.copy(tasksProblem = "Could not tick that off: ${failure.message}")
                                }
                                completing = null
                            }
                        }
                    }
                },
            ) }
            }
        }
    }
}
