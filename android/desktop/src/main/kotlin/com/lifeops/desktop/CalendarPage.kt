package com.lifeops.desktop

import com.lifeops.briefing.ui.PartsAsk
import com.lifeops.briefing.ui.PartsAskDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.ui.DeleteOffer
import com.lifeops.briefing.ui.Way
import com.lifeops.briefing.ui.deletedWords
import com.lifeops.briefing.ui.computed
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.scheduling.syncLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.CalFilter
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.EventRequest
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.CalendarBoard
import com.lifeops.briefing.ui.CalendarHost
import com.lifeops.briefing.ui.CalendarJump
import com.lifeops.briefing.ui.CalendarSettings
import com.lifeops.briefing.ui.EventWrites
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.scheduling.TimeSpan
import java.time.Instant
import java.time.ZoneId
import java.util.prefs.Preferences

private fun prefs() = Preferences.userRoot().node("lifeops/calendar")

private fun loadSettings(): CalendarSettings {
    val saved = prefs()
    return CalendarSettings(
        CalView.entries.firstOrNull { it.name == saved.get("view", null) } ?: CalView.SEVEN_DAYS,
        CalFilter(
            tags = saved.get("hiddenLists", null)?.split("\n")?.toSet().orEmpty(),
            showDone = saved.getBoolean("showDone", true),
        ),
    )
}

private fun save(settings: CalendarSettings) = prefs().run {
    put("view", settings.view.name)
    if (settings.filter.tags.isEmpty()) remove("hiddenLists") else put("hiddenLists", settings.filter.tags.joinToString("\n"))
    putBoolean("showDone", settings.filter.showDone)
}

/** The phone's events as it last sent them: shown, never moved from here. */
internal fun snapshotEvents(snapshot: PhoneSnapshot?): List<CalEvent> = snapshot?.calendar.orEmpty()
    .mapIndexed { i, event -> CalEvent(
        "phone$i", 0, event.title, event.span, event.allDay, event.busy,
        travelBefore = event.travelBefore, travelAfter = event.travelAfter, location = event.location, tags = event.tags,
    ) }

/** Null [commands]: nothing can be changed, as in a preview. */
@Composable
fun CalendarPage(
    all: List<SyncTask>,
    snapshot: PhoneSnapshot?,
    hours: WorkHours,
    commands: TaskCommands?,
    onEventRequest: ((EventRequest) -> Unit)? = null,
    now: Instant = Instant.now(),
    timers: Map<String, Long> = emptyMap(),
    breakdowns: DesktopBreakdownHost? = null,
    scheduled: (String) -> List<TimeSpan> = { emptyList() },
    onOpenLimit: (Limit) -> Unit = {},
    /** A time to bring on screen, such as that of an event picked in search. */
    jump: CalendarJump? = null,
) {
    // The editor opens over the calendar: a task, or a new item at the time picked.
    var editing by remember { mutableStateOf<String?>(null) }
    var newAt by remember { mutableStateOf<TimeSpan?>(null) }
    var after by remember { mutableStateOf<String?>(null) }
    // A new item with no time picked.
    var adding by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(loadSettings()) }
    val events = remember(snapshot) { snapshotEvents(snapshot) }
    // Deleting is offered back; the task is off the calendar meanwhile.
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(commands)
    val partsAsk = remember { PartsAsk() }
    PartsAskDialog(partsAsk)
    val latest by rememberUpdatedState(all)
    val deletion = remember {
        DeleteOffer(snackbar, scope, ask = { ids, go -> partsAsk.before(ids, latest, "Delete", go) }) { current?.delete(it) }
    }
    val tasks = all.filter { it.id !in deletion.hidden }
    fun offerDelete(id: String) {
        all.find { it.id == id }?.let { deletion.offer(id, deletedWords(it)) }
    }
    val host = CalendarHost(
        changeTask = { id, edit -> commands?.change(id, edit) },
        setDone = { id, done -> commands?.setCompleted(id, done) },
        newItem = { editing = null; after = null; newAt = it; adding = it == null },
        openTask = { editing = it },
        deleteTask = if (commands == null) null else ({ offerDelete(it) }),
        // The phone does the writing; only once it has named calendars it may add to.
        events = onEventRequest?.takeIf { !snapshot?.calendars.isNullOrEmpty() }?.let { ask ->
            EventWrites(
                snapshot!!.calendars,
                move = { _, _ -> },
                add = { calendar, event -> ask(EventRequest.add(calendar, event)) },
                travel = { event, before, after -> ask(EventRequest.travel(event.title, event.span, before, after)) },
            )
        },
    )
    Box(Modifier.fillMaxSize()) {
        CalendarBoard(
            tasks, events, hours, emptyList(), host, settings,
            onSettings = { settings = it; save(it) },
            onShown = { _, _ -> },
            touch = false,
            jump = jump,
        )
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomStart).padding(end = 72.dp))
    }
    val edited = editing?.let { id -> tasks.find { it.id == id } }
    if (edited != null || newAt != null || after != null || adding) {
        val zone = ZoneId.systemDefault()
        val busy = snapshot?.busyTime().orEmpty()
        val verdicts by computed(tasks, hours, busy, now, initial = emptyMap()) { syncFits(tasks, hours, now, zone, busy) }
        val limits by computed(tasks, hours, busy, verdicts, initial = emptyMap()) {
            syncLimits(tasks, hours, now, zone, busy, verdicts)
        }
        val close = { editing = null; newAt = null; after = null; adding = false }
        TaskEditorHost(
            edited, tasks, commands, hours, now, busy, timers, verdicts, limits, breakdowns, scheduled,
            eventSink(snapshot, onEventRequest), follows = tasks.find { it.id == after }, at = newAt,
            onAddNext = { after = it; editing = null; newAt = null; adding = false },
            onOpenLimit = { close(); onOpenLimit(it) }, onClose = close,
            onDelete = { way -> if (way is Way.Delete) offerDelete(way.id) },
        )
    }
}
