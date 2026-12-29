package com.lifeops.briefing.ui

import androidx.compose.foundation.verticalScroll
import com.lifeops.briefing.eventCostItem
import com.lifeops.briefing.calendar.CalendarPlan
import com.lifeops.briefing.calendar.DAY_FROM
import com.lifeops.briefing.calendar.DAY_UNTIL
import java.time.LocalTime
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.calendar.*
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import java.util.Locale
import kotlinx.coroutines.delay

/** Writing to the device's own calendars. Every call follows a confirmation shown here. */
class EventWrites(
    val calendars: List<CalCalendar>,
    /** Moves or resizes one occurrence; a repeating event's others are left alone. */
    val move: (CalEvent, TimeSpan) -> Unit,
    val add: (calendarId: Long, event: NewEvent) -> Unit,
    /** Sets the travel minutes the app keeps beside an event; the calendar itself is not written. */
    val travel: (CalEvent, before: Int, after: Int) -> Unit,
)

/** What the platform does for the calendar; anything null is not offered. */
class CalendarHost(
    val changeTask: (id: String, edit: (SyncTask) -> SyncTask) -> Unit,
    val setDone: (id: String, done: Boolean) -> Unit,
    /** [locked] is null for a task that finds its own time of [minutes]. */
    val addTask: (title: String, minutes: Long, locked: TimeSpan?) -> Unit,
    val openTask: (id: String) -> Unit,
    val openEvent: ((CalEvent) -> Unit)? = null,
    val events: EventWrites? = null,
)

/** What the calendar remembers between openings. */
data class CalendarSettings(val view: CalView, val filter: CalFilter = CalFilter())

private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
private val SHORT_MONTH = DateTimeFormatter.ofPattern("MMM", Locale.US)
private val DAY = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

/**
 * The Calendar tab. [events] is what the calendars say between two instants;
 * [eventsVersion] changes when they should be asked again.
 */
@Composable
fun CalendarBoard(
    tasks: List<SyncTask>,
    events: List<CalEvent>,
    hours: WorkHours,
    calendars: List<CalCalendar>,
    host: CalendarHost,
    settings: CalendarSettings,
    onSettings: (CalendarSettings) -> Unit,
    /** The days on screen, so the platform can read their events. */
    onShown: (from: LocalDate, to: LocalDate) -> Unit,
    touch: Boolean,
    zone: ZoneId = ZoneId.systemDefault(),
    clock: () -> Instant = Instant::now,
    /** The part of the day a task without hours of its own is planned in. */
    from: LocalTime = DAY_FROM,
    until: LocalTime = DAY_UNTIL,
) {
    var now by remember { mutableStateOf(clock()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = clock() } }
    val today = now.atZone(zone).toLocalDate()
    var anchor by remember { mutableStateOf(today) }
    val weekStart: DayOfWeek = remember { WeekFields.of(Locale.getDefault()).firstDayOfWeek }
    val view = settings.view
    val days = remember(view, anchor, weekStart) { shownDays(view, anchor, weekStart) }
    LaunchedEffect(days) { onShown(days.first(), days.last()) }

    // Planned again only when something changes, never just because time passed.
    val plan by computed(
        tasks, events, hours, days.last(), today, from, until,
        initial = CalendarPlan(emptyList(), emptyList()),
    ) { calendarPlan(tasks, events, hours, clock(), days.last(), zone, from, until) }
    val items = remember(plan, settings.filter) { visible(plan.items, settings.filter) }
    val open by computed(days, hours, initial = null) {
        if (hours.sets.byId(hours.sets.defaultId) == null) null else days.associateWith { day ->
            if (day in hours.daysOff || day in hours.sets.daysOff) emptyList() else hours.sets.windowsFor(null, null)
                ?.spans(zone, day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant())
                .orEmpty()
        }
    }

    var hourHeight by remember { mutableStateOf(if (touch) 56.dp else 48.dp) }
    val density = LocalDensity.current
    val scroll = rememberScrollState(
        with(density) { (hourHeight * (now.atZone(zone).hour - 1).coerceAtLeast(0).toFloat()).roundToPx() },
    )
    var opened by remember { mutableStateOf<CalItem?>(null) }
    var creating by remember { mutableStateOf<TimeSpan?>(null) }
    var dropping by remember { mutableStateOf<Pair<CalItem, TimeSpan>?>(null) }
    var picking by remember { mutableStateOf(false) }
    var showUnplaced by remember { mutableStateOf(false) }

    fun page(forward: Boolean, far: Boolean) { anchor = moveAnchor(view, anchor, forward, far) }
    fun newAt() = TimeSpan(
        Instant.ofEpochSecond((clock().epochSecond / 900 + 1) * 900),
        Instant.ofEpochSecond((clock().epochSecond / 900 + 5) * 900),
    )
    fun tick(item: CalItem) {
        val task = item.task ?: return
        if (!item.done) host.changeTask(task.id) { keptWhereDone(it, item.span) }
        host.setDone(task.id, !item.done)
    }
    val actions = GridActions(
        open = { opened = it },
        tick = ::tick,
        drop = { item, to -> if (to != item.span) dropping = item to to },
        create = { creating = it },
        page = ::page,
        zoom = { factor -> hourHeight = (hourHeight * factor).coerceIn(MIN_HOUR, MAX_HOUR) },
        canDrag = { item ->
            if (item.task != null) !item.done && !item.preview
            else item.event?.editable == true && host.events != null
        },
    )

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (!touch) runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxSize().focusRequester(focus).onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isMetaPressed) false
        else when (event.key) {
            Key.DirectionLeft -> { page(false, event.isShiftPressed); true }
            Key.DirectionRight -> { page(true, event.isShiftPressed); true }
            Key.C -> { creating = newAt(); true }
            Key.T -> { anchor = today; true }
            else -> false
        }
    }.focusable()) {
        Header(
            days.first(), settings, calendars, tasks, touch,
            onMonth = { picking = true },
            onPrevious = { page(false, false) }, onNext = { page(true, false) }, onToday = { anchor = today },
            onSettings = onSettings,
            onAdd = { creating = newAt() },
        )
        if (plan.unplaced.isNotEmpty()) {
            TextButton(onClick = { showUnplaced = true }) {
                Text("${plan.unplaced.size} unscheduled", color = MaterialTheme.colorScheme.error)
            }
        }
        DayHeaders(days, today) { anchor = it; onSettings(settings.copy(view = CalView.DAY)) }
        AllDayRow(days, items, zone) { opened = it }
        HorizontalDivider()
        HourGrid(days, items, now, zone, open, hourHeight, scroll, touch, actions, Modifier.weight(1f))
    }

    opened?.let { item ->
        Details(item, host, zone, onTick = { tick(item); opened = null }, onClose = { opened = null })
    }
    creating?.let { span -> NewItem(span, host, zone, onClose = { creating = null }) }
    dropping?.let { (item, to) -> DropDialog(item, to, host, clock(), zone, onClose = { dropping = null }) }
    if (picking) MonthPicker(anchor, onPick = { anchor = it; picking = false }, onClose = { picking = false })
    if (showUnplaced) {
        AlertDialog(
            onDismissRequest = { showUnplaced = false },
            title = { Text("Unscheduled") },
            text = {
                Column {
                    plan.unplaced.forEach { task ->
                        TextButton(onClick = { showUnplaced = false; host.openTask(task.id) }) { Text(task.title) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showUnplaced = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun Header(
    first: LocalDate, settings: CalendarSettings, calendars: List<CalCalendar>, tasks: List<SyncTask>, touch: Boolean,
    onMonth: () -> Unit, onPrevious: () -> Unit, onNext: () -> Unit, onToday: () -> Unit,
    onSettings: (CalendarSettings) -> Unit, onAdd: () -> Unit,
) {
    var views by remember { mutableStateOf(false) }
    var filters by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        // This year goes without saying on a narrow screen.
        val month = if (touch && first.year == LocalDate.now().year) SHORT_MONTH else MONTH
        HeaderAction(onMonth) { Text(month.format(first), style = MaterialTheme.typography.titleMedium, maxLines = 1) }
        if (!touch) HeaderAction(onPrevious) { Text("‹") }
        HeaderAction(onToday) { HeaderText("Today") }
        if (!touch) HeaderAction(onNext) { Text("›") }
        Spacer(Modifier.weight(1f))
        HeaderAction(onAdd) { Text("+", style = MaterialTheme.typography.titleLarge) }
        Box {
            HeaderAction({ views = true }) { HeaderText(settings.view.label) }
            DropdownMenu(views, onDismissRequest = { views = false }) {
                CalView.entries.forEach {
                    DropdownMenuItem(text = { Text(it.label) }, onClick = { views = false; onSettings(settings.copy(view = it)) })
                }
            }
        }
        Box {
            HeaderAction({ filters = true }) { HeaderText("Show") }
            DropdownMenu(filters, onDismissRequest = { filters = false }) {
                val filter = settings.filter
                @Composable
                fun row(name: String, shown: Boolean, change: (Boolean) -> CalFilter) = DropdownMenuItem(
                    text = { Text(name) },
                    leadingIcon = { Checkbox(shown, onCheckedChange = null) },
                    onClick = { onSettings(settings.copy(filter = change(!shown))) },
                )
                row("Completed", filter.showDone) { filter.copy(showDone = it) }
                val lists = (tasks.map { it.listName ?: "" }.distinct()).sorted()
                if (lists.size > 1) lists.forEach { list ->
                    row(list.ifEmpty { "No list" }, list !in filter.lists) {
                        filter.copy(lists = if (it) filter.lists - list else filter.lists + list)
                    }
                }
                calendars.forEach { calendar ->
                    row(calendar.name, calendar.id !in filter.calendars) {
                        filter.copy(calendars = if (it) filter.calendars - calendar.id else filter.calendars + calendar.id)
                    }
                }
            }
        }
    }
}

/** A header word that is only as wide as it needs to be; a text button's minimum width pushed the last one off. */
@Composable
private fun HeaderAction(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.defaultMinSize(minWidth = 36.dp, minHeight = 44.dp).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun HeaderText(text: String) =
    Text(text, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, maxLines = 1)

@Composable
private fun Details(item: CalItem, host: CalendarHost, zone: ZoneId, onTick: () -> Unit, onClose: () -> Unit) {
    val task = item.task
    val event = item.event
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(item.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val start = item.span.start.atZone(zone)
                Text(DAY.format(start) + if (item.allDay) "" else " · " + timeRange(item.span, zone))
                task?.deadlineEpochMillis?.let {
                    Text("Due " + DAY.format(Instant.ofEpochMilli(it).atZone(zone)),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                task?.listName?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (event?.repeats == true || task?.recurrenceJson != null) Text("Repeats")
                event?.location?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (event != null && !event.allDay) EventTravel(event, host.events)
                if (task != null) {
                    if (!item.preview) TaskCostRow(task)
                } else {
                    val day = start.toLocalDate()
                    val minute = if (item.allDay) null else start.hour * 60 + start.minute
                    CostRow(eventCostItem(day, item.title), item.title, day, minute,
                        minute?.let { it + item.span.duration.toMinutes().toInt() })
                }
                if (task != null && !item.done && !item.preview) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Auto-schedule", Modifier.weight(1f))
                        Switch(checked = !item.pinned, onCheckedChange = { auto ->
                            host.changeTask(task.id) { if (auto) unlocked(it) else locked(it, item.span) }
                            onClose()
                        })
                    }
                }
            }
        },
        confirmButton = {
            Row {
                if (task != null) {
                    if (!item.preview) TextButton(onClick = onTick) { Text(if (item.done) "Not done" else "Done") }
                    // A later occurrence is edited through the one that exists now.
                    TextButton(onClick = { onClose(); host.openTask(task.id) }) { Text("Edit") }
                } else if (event != null && host.openEvent != null) {
                    TextButton(onClick = { onClose(); host.openEvent.invoke(event) }) { Text("Open") }
                }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun DropDialog(
    item: CalItem, to: TimeSpan, host: CalendarHost, now: Instant, zone: ZoneId, onClose: () -> Unit,
) {
    val event = item.event
    val when_ = DAY.format(to.start.atZone(zone)) + " · " + timeRange(to, zone)
    if (event != null) {
        // A device calendar is only ever written after this is confirmed.
        val writes = host.events ?: return
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text(if (to.start == item.span.start) "Change event?" else "Move event?") },
            text = {
                Column {
                    Text(event.title)
                    Text(DAY.format(item.span.start.atZone(zone)) + " · " + timeRange(item.span, zone),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(when_)
                    writes.calendars.firstOrNull { it.id == event.calendarId }?.let { Text(it.name) }
                    if (event.repeats) Text("This event only")
                }
            },
            confirmButton = { TextButton(onClick = { writes.move(event, to); onClose() }) { Text("Save") } },
            dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
        )
        return
    }
    val task = item.task ?: return
    val options = remember(item, to) { dropOptions(item, to, now, zone) }
    fun apply(choice: Choice) { host.changeTask(task.id) { dropped(it, item, to, choice, zone) }; onClose() }
    // A locked block simply moves.
    if (options.singleOrNull()?.choice == Choice.MOVE) {
        LaunchedEffect(item, to) { apply(Choice.MOVE) }
        return
    }
    if (options.isEmpty()) {
        LaunchedEffect(item, to) { onClose() }
        return
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(item.title) },
        text = {
            Column {
                Text(when_)
                options.forEach { TextButton(onClick = { apply(it.choice) }) { Text(it.label) } }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

/** The travel time of [event], and where it can be changed. */
@Composable
private fun EventTravel(event: CalEvent, writes: EventWrites?) {
    var before by remember(event) { mutableStateOf(event.travelBefore) }
    var after by remember(event) { mutableStateOf(event.travelAfter) }
    var editing by remember(event) { mutableStateOf(false) }
    var newBefore by remember(event) { mutableStateOf("") }
    var newAfter by remember(event) { mutableStateOf("") }
    if (before > 0 || after > 0) Text("Travel $before / $after min")
    if (writes == null) return
    if (!editing) {
        TextButton(onClick = {
            newBefore = before.toString(); newAfter = after.toString(); editing = true
        }) { Text("Travel") }
        return
    }
    TravelFields(newBefore, newAfter, { newBefore = it }, { newAfter = it })
    TextButton(onClick = {
        before = travelMinutes(newBefore); after = travelMinutes(newAfter)
        writes.travel(event, before, after)
        editing = false
    }) { Text("Save travel") }
}

private fun travelMinutes(text: String) = (text.toIntOrNull() ?: 0).coerceIn(0, MAX_TRAVEL)

@Composable
private fun TravelFields(before: String, after: String, onBefore: (String) -> Unit, onAfter: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(before, { onBefore(it.filter(Char::isDigit).take(4)) }, label = { Text("Travel before") },
            singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(after, { onAfter(it.filter(Char::isDigit).take(4)) }, label = { Text("Travel after") },
            singleLine = true, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun NewItem(span: TimeSpan, host: CalendarHost, zone: ZoneId, onClose: () -> Unit) {
    val writable = host.events?.calendars?.filter { it.writable }.orEmpty()
    var title by remember { mutableStateOf("") }
    var isEvent by remember { mutableStateOf(false) }
    var auto by remember { mutableStateOf(false) }
    var minutes by remember { mutableStateOf(span.duration.toMinutes().toString()) }
    var calendar by remember { mutableStateOf(writable.firstOrNull()) }
    var choosing by remember { mutableStateOf(false) }
    var allDay by remember { mutableStateOf(false) }
    var days by remember { mutableStateOf("1") }
    var location by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf(Repeat.NEVER) }
    var repeating by remember { mutableStateOf(false) }
    var travelBefore by remember { mutableStateOf("") }
    var travelAfter by remember { mutableStateOf("") }
    // As calendars do it: an all-day event leaves the day free unless it is said to be busy.
    var busyChoice by remember { mutableStateOf<Boolean?>(null) }
    val wholeDays = isEvent && allDay
    val busy = busyChoice ?: !allDay
    val length = minutes.toLongOrNull()?.takeIf { it in 1..1440 }
    val dayCount = days.toIntOrNull()?.takeIf { it in 1..366 }
    val day = span.start.atZone(zone).toLocalDate()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(DAY.format(span.start.atZone(zone)) + if (wholeDays) "" else " · " + timeRange(span, zone)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true)
                if (writable.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!isEvent, onClick = { isEvent = false }, label = { Text("Task") })
                    FilterChip(isEvent, onClick = { isEvent = true }, label = { Text("Event") })
                }
                if (isEvent) {
                    Box {
                        TextButton(onClick = { choosing = true }) { Text(calendar?.name.orEmpty()) }
                        DropdownMenu(choosing, onDismissRequest = { choosing = false }) {
                            writable.forEach {
                                DropdownMenuItem(text = { Text(it.name) }, onClick = { calendar = it; choosing = false })
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(allDay, onClick = { allDay = !allDay }, label = { Text("All day") })
                        FilterChip(busy, onClick = { busyChoice = !busy }, label = { Text("Busy") })
                        Box {
                            TextButton(onClick = { repeating = true }) {
                                Text(if (repeat == Repeat.NEVER) "Repeat" else repeat.label)
                            }
                            DropdownMenu(repeating, onDismissRequest = { repeating = false }) {
                                Repeat.entries.forEach {
                                    DropdownMenuItem(text = { Text(it.label) }, onClick = { repeat = it; repeating = false })
                                }
                            }
                        }
                    }
                    OutlinedTextField(location, { location = it }, label = { Text("Location") }, singleLine = true)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Auto-schedule", Modifier.weight(1f))
                        Switch(auto, onCheckedChange = { auto = it })
                    }
                }
                if (wholeDays) {
                    OutlinedTextField(days, { days = it.filter(Char::isDigit).take(3) }, label = { Text("Days") },
                        singleLine = true, isError = dayCount == null)
                } else {
                    OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit).take(4) }, label = { Text("Minutes") },
                        singleLine = true, isError = length == null)
                    if (isEvent) TravelFields(travelBefore, travelAfter, { travelBefore = it }, { travelAfter = it })
                }
            }
        },
        confirmButton = {
            val ready = title.isNotBlank() && if (wholeDays) dayCount != null else length != null
            TextButton(enabled = ready, onClick = {
                val chosen = if (wholeDays) allDaySpan(day, dayCount!!, zone)
                    else TimeSpan(span.start, span.start + Duration.ofMinutes(length!!))
                if (isEvent) calendar?.let {
                    host.events?.add?.invoke(it.id, NewEvent(
                        title.trim(), chosen, allDay, location.trim(), repeat,
                        if (allDay) 0 else travelMinutes(travelBefore), if (allDay) 0 else travelMinutes(travelAfter), busy,
                    ))
                } else host.addTask(title.trim(), length!!, chosen.takeUnless { auto })
                onClose()
            }) { Text(if (isEvent) "Add to calendar" else "Add") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MonthPicker(shown: LocalDate, onPick: (LocalDate) -> Unit, onClose: () -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = shown.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onClose,
        confirmButton = {
            TextButton(onClick = {
                val millis = state.selectedDateMillis
                if (millis == null) onClose()
                else onPick(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate())
            }) { Text("Go") }
        },
    ) { DatePicker(state) }
}
