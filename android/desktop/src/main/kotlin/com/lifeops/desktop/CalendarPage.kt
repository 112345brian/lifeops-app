package com.lifeops.desktop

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
import com.lifeops.briefing.ui.CalendarSettings
import com.lifeops.briefing.ui.EventWrites
import java.util.prefs.Preferences

private fun prefs() = Preferences.userRoot().node("lifeops/calendar")

private fun loadSettings(): CalendarSettings {
    val saved = prefs()
    return CalendarSettings(
        CalView.entries.firstOrNull { it.name == saved.get("view", null) } ?: CalView.SEVEN_DAYS,
        CalFilter(
            lists = saved.get("hiddenLists", null)?.split("\n")?.toSet().orEmpty(),
            showDone = saved.getBoolean("showDone", true),
        ),
    )
}

private fun save(settings: CalendarSettings) = prefs().run {
    put("view", settings.view.name)
    if (settings.filter.lists.isEmpty()) remove("hiddenLists") else put("hiddenLists", settings.filter.lists.joinToString("\n"))
    putBoolean("showDone", settings.filter.showDone)
}

/** The phone's events as it last sent them: shown, never moved from here. */
internal fun snapshotEvents(snapshot: PhoneSnapshot?): List<CalEvent> = snapshot?.calendar.orEmpty()
    .mapIndexed { i, event -> CalEvent(
        "phone$i", 0, event.title, event.span, event.allDay, event.busy,
        travelBefore = event.travelBefore, travelAfter = event.travelAfter, location = event.location,
    ) }

/** Null [commands]: nothing can be changed, as in a preview. */
@Composable
fun CalendarPage(
    tasks: List<SyncTask>,
    snapshot: PhoneSnapshot?,
    hours: WorkHours,
    commands: TaskCommands?,
    onOpenTask: (String) -> Unit,
    onEventRequest: ((EventRequest) -> Unit)? = null,
) {
    var settings by remember { mutableStateOf(loadSettings()) }
    val events = remember(snapshot) { snapshotEvents(snapshot) }
    val host = CalendarHost(
        changeTask = { id, edit -> commands?.change(id, edit) },
        setDone = { id, done -> commands?.setCompleted(id, done) },
        addTask = { title, minutes, locked -> commands?.addAt(title, minutes, locked) },
        openTask = onOpenTask,
        deleteTask = commands?.let { it::delete },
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
    CalendarBoard(
        tasks, events, hours, emptyList(), host, settings,
        onSettings = { settings = it; save(it) },
        onShown = { _, _ -> },
        touch = false,
    )
}
