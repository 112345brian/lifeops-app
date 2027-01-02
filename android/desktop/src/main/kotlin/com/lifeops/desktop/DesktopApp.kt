package com.lifeops.desktop

import com.lifeops.briefing.ui.ScreenTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.border
import com.lifeops.briefing.ui.PartsAsk
import com.lifeops.briefing.ui.PartsAskDialog
import androidx.compose.runtime.rememberUpdatedState
import com.lifeops.briefing.tags.TagAction
import com.lifeops.briefing.tags.allTags
import com.lifeops.briefing.tags.cleanTag
import com.lifeops.briefing.tags.tagEdit
import com.lifeops.briefing.tags.TagInfo
import com.lifeops.briefing.pins.chainOf
import com.lifeops.briefing.pins.isPinned
import com.lifeops.briefing.pins.pinTask
import com.lifeops.briefing.pins.pinnedTasks
import com.lifeops.briefing.pins.showTag
import com.lifeops.briefing.pins.tagShown
import com.lifeops.briefing.ui.LocalTags
import com.lifeops.briefing.ui.LocalTagShowing
import com.lifeops.briefing.ui.TagShowing
import com.lifeops.briefing.ui.TagsDialog
import androidx.compose.runtime.CompositionLocalProvider
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.ui.TodayCosts
import com.lifeops.briefing.ui.TonightBudget
import com.lifeops.briefing.ai.orderPrompt
import com.lifeops.briefing.ai.proposeOrder
import com.lifeops.briefing.ai.provider
import com.lifeops.briefing.taste.tasteNote
import com.lifeops.briefing.ui.computed
import com.lifeops.briefing.tasks.todayTasks
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.ai.RefreshState
import com.lifeops.briefing.ui.RefreshControl
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material.icons.Icons
import com.lifeops.briefing.ui.EventSink
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.FloatingActionButton
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.font.FontWeight
import com.lifeops.briefing.ui.Signboard
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.key
import com.lifeops.briefing.ui.SearchDialog
import com.lifeops.briefing.ui.TaskView
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.daysOffChanges
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.scheduling.mergeTodayEvents
import com.lifeops.briefing.scheduling.todayEvents
import java.time.ZoneId
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.sync.CompletionMove
import com.lifeops.briefing.sync.EventRequest
import com.lifeops.briefing.sync.withEventRequests
import com.lifeops.briefing.sync.withMoves
import com.lifeops.briefing.data.cadenceLabel
import com.lifeops.briefing.data.isoLocalDateTime
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import com.lifeops.briefing.withDue
import java.time.LocalDate
import com.lifeops.briefing.ui.RoutineCard
import com.lifeops.briefing.sync.RoutineEdit
import com.lifeops.briefing.sync.RoutineDef
import com.lifeops.briefing.sync.RoutineShape
import com.lifeops.briefing.sync.shape
import com.lifeops.briefing.sync.withRoutineDefs
import com.lifeops.briefing.data.SnapshotRoutine
import androidx.compose.runtime.LaunchedEffect
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.ui.TodaySummary
import com.lifeops.briefing.ui.laterTasks
import com.lifeops.briefing.ui.plannedToday
import com.lifeops.briefing.ui.MissingSource
import com.lifeops.briefing.ui.RowActions
import com.lifeops.briefing.ui.reasonTaskId
import com.lifeops.briefing.ui.rankSign
import com.lifeops.briefing.ui.taskNotes
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.scheduling.comingUp
import com.lifeops.briefing.views.savedViews
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDateTime

enum class Page(
    val label: String, val icon: ImageVector,
    /** False for a page not drawn yet: nothing lists it or leads there. */
    val shown: Boolean = true,
) {
    TODAY("Today", Icons.Default.Home),
    TASKS("Tasks", Icons.Default.CheckCircle),
    CALENDAR("Calendar", Icons.Default.DateRange),
    ROUTINES("Routines", Icons.Default.Refresh),
    BRIEFING("Daily briefing", Icons.Default.Notifications),
    SETTINGS("Settings", Icons.Default.Settings),
    REPORTS("Reports", Icons.Default.Info),
    /** One task's goal page, reached from a pin or the task itself, so not listed. */
    GOAL("Goal", Icons.Default.Star, shown = false),
}

@Composable
fun DesktopApp(
    /** Where the calendar has a task now, for the editor. */
    scheduled: (String, WorkHours) -> List<TimeSpan> = { _, _ -> emptyList() },
    state: DesktopState,
    page: Page,
    onPage: (Page) -> Unit,
    config: DesktopConfig,
    onSaveConfig: (DesktopConfig) -> Unit,
    onRefresh: () -> Unit,
    completingTaskId: String?,
    /** Null when FlowSavvy is not set up or not reachable. */
    onComplete: ((String) -> Unit)?,
    now: LocalDateTime = LocalDateTime.now(),
    nowEpochMillis: Long = System.currentTimeMillis(),
    shared: TaskList = TaskList(),
    /** Changes that could not be saved, shown until dismissed. */
    unsaved: List<Unsaved> = emptyList(),
    onDismissUnsaved: (Unsaved) -> Unit = {},
    /** Null only where nothing can be changed, as in a preview. */
    commands: TaskCommands? = null,
    /** How sync with the phone is going, and the key to paste there. */
    syncStatus: String = "Not synced yet",
    /** What stopped the last sync; shown on every page until it works. */
    syncProblem: String? = null,
    syncKey: String = "",
    onNewKey: () -> Unit = {},
    /** A change to the named scheduling hours or days off. */
    onHours: (Map<String, String>) -> Unit = {},
    /** A tag made, changed or deleted; see [TagAction]. */
    onTag: (TagAction) -> Unit = {},
    /** The watcher's latest suggestion, the sign's first page on Today. Nothing acts on it. */
    suggestion: String? = null,
    /** Routine windows changed here, by routine; shown until the phone's data is newer. */
    routineEdits: Map<String, RoutineEdit> = emptyMap(),
    onRoutineEdit: ((String, String, String) -> Unit)? = null,
    /** Completions moved to another day here; shown until the phone's data is newer. */
    completionMoves: List<CompletionMove> = emptyList(),
    onMoveDone: ((routine: String, from: LocalDate, to: LocalDate) -> Unit)? = null,
    breakdowns: DesktopBreakdownHost? = null,
    refreshState: RefreshState = RefreshState.Idle,
    /** True while the search box is open. */
    searching: MutableState<Boolean> = remember { mutableStateOf(false) },
    shortcuts: Shortcuts? = null,
    /** Routines added or changed here; shown until the phone's data is newer. */
    routineDefs: List<RoutineDef> = emptyList(),
    /** A null routine is a new one. */
    onRoutineDef: ((routine: String?, was: RoutineShape?, shape: RoutineShape) -> Unit)? = null,
    /** Calendar changes asked for here; shown until the phone's data is newer. */
    eventRequests: List<EventRequest> = emptyList(),
    /** Null when the phone cannot be asked, as in a preview. */
    onEventRequest: ((EventRequest) -> Unit)? = null,
) {
    // Everything below counts an event asked for here as taken time.
    val state = remember(state, eventRequests) {
        state.copy(snapshot = state.snapshot?.withEventRequests(eventRequests))
    }
    val scope = rememberCoroutineScope()
    // One holder even where no window passes one, so the sidebar's new button always works.
    val keys = remember(shortcuts) { shortcuts ?: Shortcuts() }
    val ticks = remember { Ticks(scope) }
    val phone = state.snapshot?.withMoves(completionMoves)?.withRoutineDefs(routineDefs)
    // The task tapped on Today, shown when the Tasks page opens.
    var opened by remember { mutableStateOf<String?>(null) }
    // Counts searches answered, so that one shows its task even on the page already open.
    var found by remember { mutableStateOf(0) }
    var view by remember { mutableStateOf<TaskView>(TaskView.All) }
    val tags = allTags(shared.stored, shared.tasks.flatMap { it.tags })
    var editingTags by remember { mutableStateOf(false) }
    // The task whose goal page is open.
    var goal by remember { mutableStateOf<String?>(null) }
    // The table, shown in place of the task list.
    var bulk by remember { mutableStateOf(false) }
    LaunchedEffect(page) { if (page != Page.TASKS) bulk = false }
    // The keys for a new task reach the list, not the table.
    LaunchedEffect(keys.newWanted) { if (keys.newWanted) bulk = false }
    fun openGoal(id: String) {
        opened = null
        goal = id
        onPage(Page.GOAL)
    }
    val pins = PinActions(
        isPinned = { isPinned(shared.stored, it) },
        setPinned = { id, pinned -> onHours(pinTask(id, pinned, System.currentTimeMillis())) },
        openGoal = ::openGoal,
    )
    LaunchedEffect(tags) {
        if (tagEdit(TagAction.Record, shared.stored, shared.tasks).settings.isNotEmpty()) onTag(TagAction.Record)
    }
    // The set being edited in Settings, and the limit a "short" verdict sent there.
    var openHours by remember { mutableStateOf<String?>(null) }
    var showLimit by remember { mutableStateOf<Limit?>(null) }
    CompositionLocalProvider(LocalTags provides tags, LocalPins provides pins.takeIf { commands != null }) {
    if (editingTags) CompositionLocalProvider(LocalTagShowing provides TagShowing(
        shown = { tagShown(shared.stored, it) }, set = { name, on -> onHours(showTag(name, on)) },
    )) { TagsDialog(tags, shared.tasks, shared.hourSets, { action ->
        // The page on show follows its tag.
        val shown = (view as? TaskView.Named)?.name
        if (action is TagAction.Change && action.name == shown) {
            view = TaskView.Named(cleanTag(action.newName) ?: action.name)
        }
        if (action is TagAction.Delete && action.name == shown) view = TaskView.All
        onTag(action)
    }, onDismiss = { editingTags = false }) }
    Surface(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints {
        // A narrow window starts with the sidebar put away; crossing the width asks again.
        val narrow = maxWidth < NARROW
        var picked by remember(narrow) { mutableStateOf<Boolean?>(null) }
        val collapsed = picked ?: narrow
        // Only where there is something that could be made.
        val canAdd = if (page == Page.ROUTINES) onRoutineDef != null && phone != null else commands != null
        val add = {
            opened = null; openHours = null; showLimit = null; bulk = false
            keys.askNew(page, onPage)
        }
        Row {
            Sidebar(page, view, collapsed, onNew = add.takeIf { canAdd },
                onEditTags = { editingTags = true }, onCollapse = { picked = !collapsed },
                onSearch = { searching.value = true },
                onPage = { opened = null; openHours = null; showLimit = null; bulk = false; onPage(it) },
                onView = { opened = null; bulk = false; view = it; onPage(Page.TASKS) },
                pinned = pinnedTasks(shared.stored, shared.tasks).map { task ->
                    val steps = chainOf(task.id, shared.tasks).drop(1)
                    PinRow(task.id, task.title, steps.takeIf { it.isNotEmpty() }
                        ?.let { all -> "${all.count { it.completed }}/${all.size}" })
                },
                goal = goal, onGoal = { openHours = null; showLimit = null; openGoal(it) },
                tags = tags.filter { tagShown(shared.stored, it.name) })
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp)) {
                // The calendar, Today and a goal's timeline take the whole window: they need the width.
                Column(modifier = if (page == Page.CALENDAR || page == Page.TODAY || page == Page.GOAL) Modifier else Modifier.widthIn(max = 1100.dp)) {
                    SyncLine(state, syncProblem, onRefresh, refreshState.takeIf { config.ai.ready }, nowEpochMillis)
                    shared.problem?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    UnsavedLines(unsaved, onDismissUnsaved)
                    Spacer(Modifier.height(12.dp))
                    // Tasks, Calendar and a goal offer the same Undo as Today, which draws its own.
                    val latest by rememberUpdatedState(shared.tasks)
                    val partsAsk = remember { PartsAsk() }
                    PartsAskDialog(partsAsk)
                    val asking = commands?.let { askingParts(it, { latest }, partsAsk) }
                    val undoable = commands?.let { askingParts(undoable(it, shared.tasks, ticks), { latest }, partsAsk) }
                    if ((page == Page.TASKS && !bulk) || page == Page.CALENDAR || page == Page.GOAL) UndoLine(ticks)
                    fun openLimit(limit: Limit) {
                        if (limit == Limit.Events) onPage(Page.CALENDAR) else {
                            openHours = (limit as? Limit.Hours)?.ids?.firstOrNull()
                            showLimit = limit
                            onPage(Page.SETTINGS)
                        }
                    }
                    when (page) {
                        Page.TODAY -> TodayPage(state.copy(snapshot = phone), shared.tasks, config.workHours.including(shared.hourSets), completingTaskId,
                            ticks, asking, onComplete, now, suggestion,
                            onOpenTask = { opened = it; onPage(Page.TASKS) }, flowSavvy = config.canReachFlowSavvy,
                            breakdowns = breakdowns, events = eventSink(state.snapshot, onEventRequest),
                            comingUpDays = config.comingUpDays)
                        Page.TASKS -> if (bulk) Column(Modifier.fillMaxSize()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ScreenTitle("Bulk edit", Modifier.weight(1f))
                                TextButton(onClick = { bulk = false }) { Text("Back") }
                            }
                            Box(Modifier.weight(1f)) {
                                TablePage(shared.tasks, undoable, config.workHours.including(shared.hourSets),
                                    Instant.ofEpochMilli(nowEpochMillis), state.snapshot?.busyTime().orEmpty(),
                                    onOpenTask = { opened = it; bulk = false }, saved = savedViews(shared.stored))
                            }
                        } else key(found) { TasksPage(shared.tasks, undoable, config.workHours.including(shared.hourSets),
                            Instant.ofEpochMilli(nowEpochMillis),
                            state.snapshot?.busyTime().orEmpty(), shared.timers, breakdowns = breakdowns, shortcuts = keys,
                            events = eventSink(state.snapshot, onEventRequest),
                            // A key asking for something else must not reopen the last task from Today.
                            open = opened.takeUnless { keys.newWanted },
                            view = view, onView = { view = it }, scheduled = { scheduled(it, config.workHours.including(shared.hourSets)) },
                            propose = if (!config.ai.ready) null else ({ listed ->
                                val at = Instant.now()
                                val zone = java.time.ZoneId.systemDefault()
                                val answer = config.ai.provider().complete(orderPrompt(listed, shared.tasks,
                                    state.snapshot?.calendar.orEmpty(), config.workHours.including(shared.hourSets),
                                    at, zone, desktopPerson(shared.stored, state.snapshot)), 400)
                                proposeOrder(answer, shared.tasks, listed, state.snapshot?.busyTime().orEmpty(),
                                    config.workHours.including(shared.hourSets), at, zone, tasteNote(shared.stored).isNotEmpty())
                            }),
                            onOpenLimit = ::openLimit, saved = savedViews(shared.stored),
                            onBulkEdit = { opened = null; bulk = true }) }
                        Page.CALENDAR -> CalendarPage(shared.tasks, state.snapshot, config.workHours.including(shared.hourSets),
                            undoable, onEventRequest = onEventRequest, now = Instant.ofEpochMilli(nowEpochMillis),
                            timers = shared.timers, breakdowns = breakdowns,
                            scheduled = { scheduled(it, config.workHours.including(shared.hourSets)) },
                            onOpenLimit = ::openLimit)
                        Page.REPORTS -> ReportsPage(shared.tasks, undoable, onOpenTask = { opened = it; onPage(Page.TASKS) })
                        Page.GOAL -> goal?.let { id ->
                            GoalPage(id, shared.tasks, undoable, config.workHours.including(shared.hourSets),
                                Instant.ofEpochMilli(nowEpochMillis), onOpenTask = { opened = it; onPage(Page.TASKS) },
                                busy = state.snapshot?.busyTime().orEmpty())
                        }
                        Page.ROUTINES -> phone?.let { RoutinesPage(it, now, shared.hourSets, routineEdits, onRoutineEdit, onMoveDone, onRoutineDef, keys) }
                            // Settings opens on Connections, where the phone is added.
                            ?: NoRoutines { openHours = null; showLimit = null; onPage(Page.SETTINGS) }
                        Page.BRIEFING -> DailyBriefingPage(config, shared, phone)
                        Page.SETTINGS -> SettingsPage(config, syncKey, onNewKey, onSaveConfig, shared, onHours,
                            routines = state.snapshot?.routines.orEmpty().map { it.title to it.window },
                            snapshot = state.snapshot, syncStatus = syncStatus,
                            openHours = openHours, onOpenHours = { openHours = it }, show = showLimit)
                    }
                }
            }
        }
        }
    }
    // On every page: a timer runs whichever is open.
    IdleTimerPrompt(shared.tasks, shared.timers, commands)
    TaskSearch(shared.tasks, searching, keys, onPage = { opened = null; openHours = null; showLimit = null; bulk = false; onPage(it) },
        events = snapshotEvents(state.snapshot),
        // Hidden tags are still found by name.
        tags = tags.map { it.name }, onTag = { opened = null; bulk = false; view = TaskView.Named(it); onPage(Page.TASKS) }) {
        bulk = false
        opened = it
        view = TaskView.All
        found++
        onPage(Page.TASKS)
    }
    }
}

/** The one task search, opened by the sidebar, Ctrl+K or "/". */
@Composable
internal fun TaskSearch(
    tasks: List<SyncTask>, searching: MutableState<Boolean>, shortcuts: Shortcuts?,
    /** Search finds pages by name as well as tasks. */
    onPage: (Page) -> Unit = {},
    events: List<CalEvent> = emptyList(),
    /** Search finds tags by name too. */
    tags: List<String> = emptyList(),
    onTag: (String) -> Unit = {},
    onPick: (String) -> Unit,
) {
    LaunchedEffect(shortcuts?.searchWanted) {
        if (shortcuts?.searchWanted == true) {
            shortcuts.searchWanted = false
            searching.value = true
        }
    }
    if (searching.value) SearchDialog(
        tasks, onDismiss = { searching.value = false }, events = events,
        places = Page.entries.filter { it.shown }.map { page -> page.label to { searching.value = false; onPage(page) } } +
            tags.map { tag -> tag to { searching.value = false; onTag(tag) } },
        onPick = {
            searching.value = false
            onPick(it)
        },
    )
}

private val SIDEBAR = 240.dp
private val NARROW = 900.dp

/** The pages listed after the task views. */
private val MORE_PAGES = listOf(Page.ROUTINES, Page.REPORTS)

/** A pinned task in the sidebar, with "done/all" of what it waits for when it waits for anything. */
private data class PinRow(val id: String, val title: String, val progress: String?)

/** Task views, pins and tags among the other pages. Collapsed: page icons, pins' initials and tags' dots. */
@Composable
private fun Sidebar(
    page: Page, view: TaskView, collapsed: Boolean, onEditTags: () -> Unit, onCollapse: () -> Unit,
    onSearch: () -> Unit, onPage: (Page) -> Unit, onView: (TaskView) -> Unit,
    /** Null where nothing can be added. */
    onNew: (() -> Unit)?,
    pinned: List<PinRow>, goal: String?, onGoal: (String) -> Unit,
    /** The tags not hidden. */
    tags: List<TagInfo>,
) {
    val board = Modifier.fillMaxHeight().background(Signboard.Charcoal)
    if (collapsed) {
        Column(board.width(48.dp).padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            IconButton(onClick = onCollapse) {
                Icon(Icons.Default.Menu, contentDescription = "Show sidebar", tint = Signboard.BoardInk)
            }
            onNew?.let {
                IconButton(onClick = it) {
                    Icon(Icons.Default.Add, contentDescription = newLabel(page), tint = Signboard.BoardInk)
                }
            }
            // The icons scroll; Settings stays put under them.
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally) {
                (listOf(Page.TODAY, Page.BRIEFING, Page.TASKS, Page.CALENDAR) + MORE_PAGES)
                    .filter { it.shown }
                    .forEach { destination ->
                        PageIcon(destination, page == destination) {
                            // The Tasks page is reached through its views.
                            if (destination == Page.TASKS) onView(view) else onPage(destination)
                        }
                    }
                @Composable
                fun line() = HorizontalDivider(Modifier.width(24.dp).padding(vertical = 8.dp), color = Signboard.BoardLine)
                if (pinned.isNotEmpty()) line()
                pinned.forEach { pin ->
                    TipButton(pin.title, { onGoal(pin.id) }) {
                        Text(initials(pin.title), Modifier.clearAndSetSemantics { contentDescription = pin.title },
                            color = if (page == Page.GOAL && goal == pin.id) Signboard.Yellow else Signboard.BoardMuted,
                            fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
                if (tags.isNotEmpty()) line()
                tags.forEach { tag ->
                    val of = TaskView.Named(tag.name)
                    TipButton(tag.name, { onView(of) }) {
                        // The page on show is ringed, the dot keeping its own colour.
                        val ring = if (page == Page.TASKS && view == of) Signboard.Yellow else Color.Transparent
                        Box(Modifier.size(20.dp).border(2.dp, ring, CircleShape).padding(5.dp)
                            .background(Color(tag.argb), CircleShape).semantics { contentDescription = tag.name })
                    }
                }
            }
            PageIcon(Page.SETTINGS, page == Page.SETTINGS) { onPage(Page.SETTINGS) }
        }
        return
    }
    Column(board.width(SIDEBAR).padding(top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("LifeOps", Modifier.weight(1f).padding(horizontal = 18.dp), color = Signboard.Yellow,
                style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = onCollapse) {
                Icon(Icons.Default.Menu, contentDescription = "Hide sidebar", tint = Signboard.BoardInk)
            }
        }
        @Composable
        fun to(destination: Page) = SidebarRow(destination.label, page == destination) { onPage(destination) }
        @Composable
        fun show(of: TaskView, dot: Long? = null) =
            SidebarRow(of.title, page == Page.TASKS && view == of, dot) { onView(of) }
        // The rows scroll; Settings stays put under them, however short the window.
        val scroll = rememberScrollState()
        Box(Modifier.weight(1f)) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        onNew?.let { SidebarRow(newLabel(page), false, onClick = it) }
        SidebarRow("Search  / or Ctrl+K", false, onClick = onSearch)
        to(Page.TODAY)
        to(Page.BRIEFING)
        // One row: open, inbox and done are filters on the page. A tag has its own row below.
        SidebarRow(Page.TASKS.label, page == Page.TASKS && view !is TaskView.Named) { onView(TaskView.All) }
        to(Page.CALENDAR)
        MORE_PAGES.filter { it.shown }.forEach { to(it) }
        @Composable
        fun heading(name: String) = Text(name, Modifier.padding(start = 18.dp, top = 16.dp, bottom = 4.dp),
            color = Signboard.BoardMuted, style = MaterialTheme.typography.labelMedium)
        if (pinned.isNotEmpty()) heading("Pinned")
        pinned.forEach { pin ->
            SidebarRow(pin.title, page == Page.GOAL && goal == pin.id, trailing = pin.progress) { onGoal(pin.id) }
        }
        if (tags.isNotEmpty()) heading("Tags")
        tags.forEach { show(TaskView.Named(it.name), it.argb) }
        SidebarRow("Edit tags", false, onClick = onEditTags)
        }
        // Says there is more below in a short window; the default thumb is lost on the dark board.
        VerticalScrollbar(
            rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
            style = LocalScrollbarStyle.current.copy(
                unhoverColor = Signboard.BoardInk.copy(alpha = 0.35f), hoverColor = Signboard.BoardInk.copy(alpha = 0.7f),
            ),
        )
        }
        HorizontalDivider(color = Signboard.BoardLine)
        IconButton(onClick = { onPage(Page.SETTINGS) }, modifier = Modifier.padding(horizontal = 6.dp)) {
            Icon(Page.SETTINGS.icon, contentDescription = Page.SETTINGS.label,
                tint = if (page == Page.SETTINGS) Signboard.Yellow else Signboard.BoardMuted)
        }
    }
}

/** A page in the collapsed sidebar, named on hover. */
@Composable
private fun PageIcon(destination: Page, selected: Boolean, onClick: () -> Unit) =
    TipButton(destination.label, onClick) {
        Icon(destination.icon, contentDescription = destination.label,
            tint = if (selected) Signboard.Yellow else Signboard.BoardMuted)
    }

/** An icon-sized button named on hover; [content] carries the same name for screen readers. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TipButton(label: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    TooltipArea(tooltip = {
        Surface(shape = MaterialTheme.shapes.small, shadowElevation = 4.dp) {
            Text(label, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall)
        }
    }) {
        IconButton(onClick = onClick, content = content)
    }
}

/** Two letters for a title: the first of its first two words, or a lone word's first two. */
internal fun initials(title: String): String {
    val words = title.split(Regex("\\s+")).map { word -> word.dropWhile { !it.isLetterOrDigit() } }.filter { it.isNotEmpty() }
    return when {
        words.size > 1 -> "${words[0][0]}${words[1][0]}".uppercase()
        words.size == 1 -> words[0].take(2).uppercase()
        // Only symbols, perhaps an emoji: its first character, kept whole.
        title.isBlank() -> "?"
        else -> title.trim().let { it.substring(0, it.offsetByCodePoints(0, 1)) }
    }
}

/** The button's name, with the key that does the same. */
private fun newLabel(page: Page) = if (page == Page.ROUTINES) "New routine  N" else "New task  N"

@Composable
private fun SidebarRow(
    label: String, selected: Boolean, dot: Long? = null, trailing: String? = null, onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        dot?.let { Box(Modifier.size(10.dp).background(Color(it), CircleShape)) }
        Text(label, color = if (selected) Signboard.Yellow else Signboard.BoardMuted, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        trailing?.let { Text(it, color = Signboard.BoardMuted, style = MaterialTheme.typography.bodySmall) }
    }
}

/** Phone data older than this is worth saying. */
private const val STALE_PHONE_MS = 24 * 60 * 60 * 1000L

private const val NO_PHONE = "No phone data yet. Add the key from Settings, Connections to your phone."

/**
 * Says only what there is something to do about. [refresh] is null without a
 * model key: the data reloads by itself, and there is no button.
 */
@Composable
private fun SyncLine(
    state: DesktopState, syncProblem: String?, onRefresh: () -> Unit, refresh: RefreshState?, nowEpochMillis: Long,
) {
    val snapshot = state.snapshot
    val stale = when {
        // The app works without a phone, so having none is not news.
        snapshot == null -> null
        nowEpochMillis - snapshot.exportedAtEpochMillis > STALE_PHONE_MS ->
            "Phone data ${ageText(snapshot.exportedAtEpochMillis, nowEpochMillis)}. Open LifeOps on your phone."
        else -> null
    }
    if (syncProblem != null || stale != null || refresh != null) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                syncProblem?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                stale?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            refresh?.let { RefreshControl(it, onRefresh) }
        }
    }
    // A missing file is no news; only a file that will not read is.
    val unread = state.snapshotProblem?.takeUnless { snapshot == null && it.startsWith("No phone data yet") }
    listOfNotNull(unread, state.tasksProblem).forEach {
        Text(text = it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun NoRoutines(onConnect: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(Page.ROUTINES.label, style = MaterialTheme.typography.titleLarge)
        Text("No phone data yet")
        Button(onClick = onConnect) { Text("Connect phone") }
    }
}

@Composable
private fun TodayPage(
    state: DesktopState, shared: List<SyncTask>, hours: WorkHours, completingTaskId: String?, ticks: Ticks,
    commands: TaskCommands?, onComplete: ((String) -> Unit)?, now: LocalDateTime, update: String?,
    onOpenTask: (String) -> Unit,
    flowSavvy: Boolean,
    breakdowns: DesktopBreakdownHost?,
    events: EventSink?,
    comingUpDays: Int,
) {
    var adding by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    // With shared tasks on the board every row has a live tick, so say why one did nothing.
    val remote = onComplete ?: if (shared.isEmpty()) null else { _: String -> note = "Connect FlowSavvy to tick that off." }
    val zone = ZoneId.systemDefault()
    val merged by computed(state.tasks, shared, hours, now, state.snapshot, initial = state.tasks) {
        todayTasks(state.tasks, shared, hours, now.atZone(zone).toInstant(), zone, state.snapshot?.busyTime().orEmpty())
    }
    val next = withPhoneEvents(merged, state.snapshot, now)
    val shown = next.copy(tasks = next.tasks.filterNot { it.id in ticks.sending })
    val open = shared.filterNot { it.completed }.map { it.id to it.title } + shown.tasks.map { it.id to it.title }
    val complete = completer(shared, commands, remote)
    fun tick(id: String) {
        val title = open.firstOrNull { it.first == id }?.second ?: return
        val finish = complete ?: return
        if (shared.any { it.id == id } && commands != null) {
            ticks.done(title, undo = { commands.setCompleted(id, false) }) { finish(id) }
        } else if (onComplete == null) {
            finish(id)
        } else {
            ticks.later(id, title) { finish(id) }
        }
    }
    fun openTask(id: String) {
        if (shared.any { it.id == id }) onOpenTask(id) else note = open.firstOrNull { it.first == id }?.let { "${it.second} \u00b7 FlowSavvy" }
    }
    val summary = state.snapshot?.quietBriefing(now, hours.sets) ?: BriefingState.empty()
    // The same verdicts the Tasks page works out, so the two cannot disagree.
    val at = now.atZone(zone).toInstant()
    val verdicts by computed(shared, hours, state.snapshot, at, initial = null) {
        syncFits(shared, hours, at, zone, state.snapshot?.busyTime().orEmpty())
    }
    // What the day's schedule has work for; the rest is folded under "Later".
    val planned by computed(shared, hours, state.snapshot, at, initial = emptySet()) {
        plannedToday(shared, state.snapshot?.busyTime().orEmpty(), hours, at, zone)
    }
    val remoteTasks = flowSavvy || state.tasks.tasks.isNotEmpty()
    val ranked = rankSign(summary.reasons, shared, verdicts.orEmpty(), next.events, remoteTasks, at, zone)
    val theirs = state.tasks.tasks.map { it.id to it.title }
    val briefing = summary.copy(reasons = ranked.items
        .filterNot { reason -> reason.title?.let { reasonTaskId(it, theirs) } in ticks.sending })
    Box(Modifier.fillMaxSize()) {
    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        UndoLine(ticks)
        TonightBudget(Modifier.padding(vertical = 4.dp))
        TodaySummary(
            briefing = briefing.copy(notableEvents = state.snapshot?.let {
                comingUp(it.calendar, now.atZone(zone).toInstant(), zone, comingUpDays)
            }.orEmpty()),
            nextTasks = shown,
            later = laterTasks(shown, shared, planned, at, zone),
            notice = when {
                state.snapshot != null -> null
                // Otherwise the line above the page says what to do.
                !state.live && shared.isEmpty() -> NO_PHONE
                else -> "Waiting for the phone's first sync."
            },
            loading = verdicts == null,
            oldOverdue = ranked.oldOverdue,
            notes = taskNotes(shared, verdicts.orEmpty(), now.toLocalDate(), zone),
            completingTaskId = completingTaskId,
            onComplete = complete?.let { ::tick },
            wide = true,
            reasonActions = { reason ->
                val id = reason.taskId ?: reason.title?.takeIf { reason.domain == "coursework" }?.let { reasonTaskId(it, open) }
                if (id == null) RowActions()
                else RowActions(onDone = complete?.let { { tick(id) } }, onOpen = { openTask(id) })
            },
            onOpenTask = ::openTask,
            update = update,
            missing = listOfNotNull(
                MissingSource("Allow calendar on your phone", null).takeIf { state.snapshot?.calendarOn == false },
            ),
        )
        TodayCosts(Modifier.padding(vertical = 4.dp))
        // The last row scrolls clear of the add button.
        if (commands != null) Spacer(Modifier.height(72.dp))
    }
    if (commands != null) FloatingActionButton(
        onClick = { adding = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
        containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
    ) { Icon(Icons.Default.Add, contentDescription = "Add a task") }
    }
    // A new item has no panel, so nothing asks for another task or a limit.
    if (adding) TaskEditorHost(
        null, shared, commands, hours, at, state.snapshot?.busyTime().orEmpty(), emptyMap(), verdicts.orEmpty(),
        emptyMap(), breakdowns, scheduled = { emptyList() }, events = events,
        onAddNext = {}, onOpenLimit = {}, onClose = { adding = false },
    )
}

@Composable
private fun UndoLine(ticks: Ticks) {
    ticks.title?.let { title ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Done: $title", Modifier.weight(1f))
            TextButton(onClick = ticks::undo) { Text("Undo") }
        }
    }
}

/** [commands] that ask before finishing a task whose parts are still open. Deleting is
 * asked about where it is offered; see [DeleteOffer]. */
internal fun askingParts(commands: TaskCommands, tasks: () -> List<SyncTask>, ask: PartsAsk): TaskCommands =
    object : TaskCommands by commands {
        private fun finishing(ids: List<String>, go: () -> Unit) = ask.before(ids, tasks(), "Finish", go)

        override fun setCompleted(id: String, completed: Boolean) {
            if (!completed) commands.setCompleted(id, false)
            else finishing(listOf(id)) { commands.setCompleted(id, true) }
        }

        override fun finish(id: String, edit: (SyncTask) -> SyncTask) = finishing(listOf(id)) { commands.finish(id, edit) }

        override fun completeAll(ids: List<String>) = finishing(ids) { commands.completeAll(ids) }

        // The form's circle comes through its save.
        override fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String,
            availableFrom: String?, tags: List<String>, extras: TaskExtras) {
            val go = { commands.edit(id, title, minutes, due, priority, kind, availableFrom, tags, extras) }
            if (extras.action == FormAction.COMPLETE) finishing(listOf(id), go) else go()
        }
    }

/** [commands] with finishing a task offering to take it back. */
internal fun undoable(commands: TaskCommands, tasks: List<SyncTask>, ticks: Ticks): TaskCommands =
    object : TaskCommands by commands {
        override fun setCompleted(id: String, completed: Boolean) {
            val title = tasks.find { it.id == id }?.title
            if (!completed || title == null) return commands.setCompleted(id, completed)
            ticks.done(title, undo = { commands.setCompleted(id, false) }) { commands.setCompleted(id, true) }
        }
    }

/**
 * The last tick and how to take it back. It outlives the Today page, so turning
 * the page does not drop a tick still waiting to be sent.
 */
internal class Ticks(private val scope: CoroutineScope, private val wait: Long = UNDO_MS) {
    var title by mutableStateOf<String?>(null)
        private set
    /** FlowSavvy tasks ticked and not yet sent; nothing can reopen one, so they wait. */
    var sending by mutableStateOf(emptySet<String>())
        private set
    private var send: (() -> Unit)? = null
    private var revert: (() -> Unit)? = null
    private var timer: Job? = null

    /** A change already made, which [undo] reverses. */
    fun done(title: String, undo: () -> Unit, change: () -> Unit) {
        settle()
        change()
        show(title, undo, null)
    }

    /** A change that cannot be reversed: made once the chance to undo has passed. */
    fun later(id: String, title: String, change: () -> Unit) {
        if (id in sending) return
        settle()
        sending = sending + id
        show(title, { sending = sending - id }) {
            change()
            sending = sending - id
        }
    }

    fun undo() {
        val back = revert
        clear()
        back?.invoke()
    }

    private fun show(of: String, back: () -> Unit, after: (() -> Unit)?) {
        title = of
        revert = back
        send = after
        timer = scope.launch { delay(wait); settle() }
    }

    private fun settle() {
        val due = send
        clear()
        due?.invoke()
    }

    private fun clear() {
        timer?.cancel()
        title = null
        send = null
        revert = null
    }
}

private const val UNDO_MS = 8_000L

/** [next] with today's events from the phone's calendar added. */
internal fun withPhoneEvents(next: NextTasksState, snapshot: PhoneSnapshot?, now: LocalDateTime): NextTasksState {
    val zone = ZoneId.systemDefault()
    val phone = todayEvents(snapshot?.calendar.orEmpty(), now.atZone(zone).toInstant(), zone)
    return next.copy(events = mergeTodayEvents(next.events, phone))
}

/** A tick on a shared task is recorded here; any other goes to FlowSavvy. */
internal fun completer(
    shared: List<SyncTask>,
    commands: TaskCommands?,
    remote: ((String) -> Unit)?,
): ((String) -> Unit)? {
    if (commands == null || shared.isEmpty()) return remote
    return { id ->
        if (shared.any { it.id == id }) commands.setCompleted(id, true) else remote?.invoke(id)
    }
}

@Composable
private fun RoutinesPage(
    snapshot: PhoneSnapshot, now: LocalDateTime, hours: HourSets,
    edits: Map<String, RoutineEdit>, onEdit: ((String, String, String) -> Unit)?,
    onMove: ((String, LocalDate, LocalDate) -> Unit)?,
    onDefine: ((String?, RoutineShape?, RoutineShape) -> Unit)?, shortcuts: Shortcuts?,
) {
    // The routine in the form; a null one inside is a new routine.
    var form by remember { mutableStateOf<Pair<String?, RoutineShape?>?>(null) }
    fun edit(routine: SnapshotRoutine) { form = routine.id to routine.shape() }
    LaunchedEffect(shortcuts?.newWanted) {
        if (shortcuts?.newWanted == true) {
            shortcuts.newWanted = false
            if (onDefine != null && form == null) form = null to null
        }
    }
    form?.let { (id, was) ->
        RoutineForm(was, onDismiss = { form = null }) { shape ->
            form = null
            if (shape != was) onDefine?.invoke(id, was, shape)
        }
    }
    // The rule script runs on the phone; its answer only holds for the day it was given.
    val rules = snapshot.rules.takeIf {
        isoLocalDateTime(snapshot.exportedAtEpochMillis).take(10) == now.toLocalDate().toString()
    }.orEmpty()
    LazyColumn {
        item("title") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(Page.ROUTINES.label, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (onDefine != null) Button(onClick = { form = null to null }) { Text("New routine") }
            }
        }
        if (snapshot.routines.isEmpty()) item("none") { Text("No routines") }
        items(snapshot.openRoutines(now, hours).sortedByDescending { rules[it.id]?.priority ?: 0 }, key = { it.id }) { routine ->
            val rule = rules[routine.id]
            val day = snapshot.routineDay(routine, now, hours)
            RoutineCard(
                title = routine.title,
                cadence = cadenceLabel(routine.anchor, routine.timesPerWindow, routine.perDays),
                timesPerWindow = routine.timesPerWindow,
                perDays = routine.perDays,
                status = if (rule == null) day.status else day.status.withDue(rule.due || (rule.skipped && day.status.due)),
                skipped = rule?.skipped ?: (day.skippedOn != null),
                doneDays = day.doneDays,
                skippedOn = day.skippedOn.takeIf { rule?.skipped != false },
                today = now.toLocalDate(),
                label = rule?.label,
                next = rule?.next?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                onEdit = if (onDefine == null) null else ({ edit(routine) }),
                onMove = onMove?.let { move -> { from, to -> move(routine.id, from, to) } },
            )
        }
        if (onEdit != null && snapshot.routines.isNotEmpty()) {
            item { Text("Windows", style = MaterialTheme.typography.titleMedium) }
            // Every routine, closed ones included.
            items(snapshot.routines, key = { "window:${it.id}" }) { routine ->
                val edit = edits[routine.id]?.takeIf { it.at > snapshot.exportedAtEpochMillis }
                RoutineWindowRow(
                    routine.title, hours,
                    edit?.window ?: routine.window.orEmpty(),
                    edit?.notBefore ?: routine.notBefore.orEmpty(),
                    // Also the way to one whose window is shut.
                    onOpen = if (onDefine == null) null else ({ edit(routine) }),
                ) { window, notBefore -> onEdit(routine.id, window, notBefore) }
            }
        }
    }
}
