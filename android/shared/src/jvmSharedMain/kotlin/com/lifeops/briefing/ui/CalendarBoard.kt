package com.lifeops.briefing.ui

import com.lifeops.briefing.calendar.StandingPlan
import com.lifeops.briefing.calendar.missesDeadline
import com.lifeops.briefing.calendar.lateTasks
import com.lifeops.briefing.calendar.ignoredByDay
import androidx.compose.foundation.verticalScroll
import com.lifeops.briefing.eventCostItem
import com.lifeops.briefing.calendar.CalendarPlan
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
    /** Removes one occurrence; a repeating event's others are left alone. */
    val delete: ((CalEvent) -> Unit)? = null,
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
    val deleteTask: ((id: String) -> Unit)? = null,
)

/** What the calendar remembers between openings. */
data class CalendarSettings(val view: CalView, val filter: CalFilter = CalFilter())

private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
private val SHORT_MONTH = DateTimeFormatter.ofPattern("MMM", Locale.US)
private val DAY = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

private const val DEFAULT_WORK_START = 8 * 60
/** How far ahead of the top a block may start and still count as on screen. */
private const val ON_SCREEN_MINUTES = 6 * 60

/**
 * The minute of the day to put at the top when the calendar opens: an hour before [now] when a
 * block is on screen from there, else half an hour before the first block. With no [blocks]
 * (start to end, in minutes of the day) it is [now] during the working day, else its start.
 */
internal fun openingMinute(now: Int, blocks: List<Pair<Int, Int>>, workStart: Int?): Int {
    val fromNow = (now - 60).coerceAtLeast(0)
    val work = workStart ?: DEFAULT_WORK_START
    if (blocks.isEmpty()) return if (now in work..work + 10 * 60) fromNow else (work - 30).coerceAtLeast(0)
    if (blocks.any { (start, end) -> end > fromNow && start < fromNow + ON_SCREEN_MINUTES }) return fromNow
    return (blocks.minOf { it.first } - 30).coerceAtLeast(0)
}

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
) {
    var now by remember { mutableStateOf(clock()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = clock() } }
    val today = now.atZone(zone).toLocalDate()
    var anchor by remember { mutableStateOf(today) }
    var recalculated by remember { mutableStateOf(0) }
    val weekStart: DayOfWeek = remember { WeekFields.of(Locale.getDefault()).firstDayOfWeek }
    val view = settings.view
    val days = remember(view, anchor, weekStart) { shownDays(view, anchor, weekStart) }
    LaunchedEffect(days) { onShown(days.first(), days.last()) }

    // Planned again only when something changes, never just because time passed.
    val plan by computed(
        tasks, events, hours, days.last(), recalculated, today,
        initial = CalendarPlan(emptyList(), emptyList()),
    ) { StandingPlan.shared.calendar(tasks, events, hours, clock(), days.last(), zone) }
    val items = remember(plan, settings.filter) { visible(plan.items, settings.filter) }
    val late = remember(plan) { lateTasks(plan) }
    val ignored = remember(plan, now) { ignoredByDay(plan.ignored, now, zone) }
    val open by computed(days, hours, initial = null) {
        if (hours.sets.byId(hours.sets.defaultId) == null) null else days.associateWith { day ->
            if (day in hours.daysOff || day in hours.sets.daysOff) emptyList() else hours.sets.windowsFor(null, null)
                ?.spans(zone, day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant())
                .orEmpty()
        }
    }

    var hourHeight by remember { mutableStateOf(if (touch) 56.dp else 48.dp) }
    val density = LocalDensity.current
    fun pixels(minute: Int) = with(density) { (hourHeight * (minute / 60f)).roundToPx() }
    val workStart = open?.values?.flatten()?.minOfOrNull { it.start.atZone(zone).toLocalTime().toSecondOfDay() / 60 }
    val scroll = rememberScrollState()
    // Where this last put the grid, and whether there were blocks to place it by. Blocks can
    // arrive after the calendar opens; once placed by them, or once scrolled by hand, it stays.
    var placed by remember { mutableStateOf<Int?>(null) }
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(items, workStart) {
        if (settled || placed?.let { it != scroll.value } == true) return@LaunchedEffect
        val blocks = items.filterNot { it.allDay }.filter { it.span.start.atZone(zone).toLocalDate() in days }
            .map {
                val start = it.span.start.atZone(zone).toLocalTime().toSecondOfDay() / 60
                start to start + Duration.between(it.span.start, it.span.end).toMinutes().toInt()
            }
        val time = now.atZone(zone).toLocalTime()
        scroll.scrollTo(pixels(openingMinute(time.hour * 60 + time.minute, blocks, workStart)))
        placed = scroll.value
        settled = blocks.isNotEmpty()
    }
    var opened by remember { mutableStateOf<CalItem?>(null) }
    var creating by remember { mutableStateOf<TimeSpan?>(null) }
    var dropping by remember { mutableStateOf<Pair<CalItem, TimeSpan>?>(null) }
    var picking by remember { mutableStateOf(false) }
    var showLate by remember { mutableStateOf(false) }
    var showIgnored by remember { mutableStateOf<LocalDate?>(null) }
    var pointed by remember { mutableStateOf<CalItem?>(null) }
    var deleting by remember { mutableStateOf<CalItem?>(null) }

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
    fun canDelete(item: CalItem) =
        if (item.task != null) !item.preview && host.deleteTask != null
        else item.event?.editable == true && host.events?.delete != null
    val actions = GridActions(
        open = { opened = it },
        tick = ::tick,
        drop = { item, to -> if (to != item.span) dropping = item to to },
        create = { creating = it },
        page = ::page,
        point = { item, over -> if (over) pointed = item else if (pointed?.key == item.key) pointed = null },
        canDelete = ::canDelete,
        delete = { deleting = it },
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
            // The block under the pointer, as it is now on the calendar.
            Key.Delete -> items.find { it.key == pointed?.key }?.takeIf(::canDelete)?.let { deleting = it; true } ?: false
            else -> false
        }
    }.focusable()) {
        Header(
            days.first(), today, settings, calendars, tasks, touch,
            late = late.size,
            onLate = { showLate = true },
            onMonth = { picking = true },
            onPrevious = { page(false, false) }, onNext = { page(true, false) }, onToday = { anchor = today },
            onSettings = onSettings,
            onAdd = { creating = newAt() },
            onRecalculate = { StandingPlan.shared.recalculate(); recalculated++ },
        )
        DayHeaders(days, today) { anchor = it; onSettings(settings.copy(view = CalView.DAY)) }
        AllDayRow(days, items, zone, ignored.mapValues { it.value.size }, onIgnored = { showIgnored = it }) { opened = it }
        HorizontalDivider()
        Box(Modifier.weight(1f)) {
            HourGrid(days, items, now, zone, open, hourHeight, scroll, touch, actions, Modifier.fillMaxSize())
            if (touch) FloatingActionButton(
                onClick = { creating = newAt() }, shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).semantics { contentDescription = "Add" },
            ) { Text("+", style = MaterialTheme.typography.headlineMedium) }
        }
    }

    opened?.let { item ->
        Details(
            item, host, zone, onTick = { tick(item); opened = null }, onClose = { opened = null },
            onDelete = if (canDelete(item)) ({ opened = null; deleting = item }) else null,
        )
    }
    creating?.let { span -> NewItem(span, host, zone, onClose = { creating = null }) }
    dropping?.let { (item, to) ->
        DropDialog(
            item, to, host, clock(), zone, onClose = { dropping = null },
            missed = { changed -> missesDeadline(tasks, changed) { calendarPlan(it, events, hours, clock(), days.last(), zone) } },
        )
    }
    deleting?.let { item -> DeleteDialog(item, host, onClose = { deleting = null }) }
    if (picking) MonthPicker(anchor, onPick = { anchor = it; picking = false }, onClose = { picking = false })
    if (showLate) {
        LateDialog(late, zone, today, host, onClose = { showLate = false })
    }
    showIgnored?.let { day ->
        IgnoredDialog(ignored[day].orEmpty(), zone, host, onClose = { showIgnored = null })
    }
}

@Composable
private fun Header(
    first: LocalDate, today: LocalDate, settings: CalendarSettings, calendars: List<CalCalendar>, tasks: List<SyncTask>,
    touch: Boolean, late: Int, onLate: () -> Unit,
    onMonth: () -> Unit, onPrevious: () -> Unit, onNext: () -> Unit, onToday: () -> Unit,
    onSettings: (CalendarSettings) -> Unit, onAdd: () -> Unit, onRecalculate: () -> Unit,
) {
    var views by remember { mutableStateOf(false) }
    var filters by remember { mutableStateOf(false) }

    @Composable
    fun filterRows() {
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

    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        // This year goes without saying on a narrow screen.
        val month = if (touch && first.year == today.year) SHORT_MONTH else MONTH
        HeaderAction(onMonth, narrow = touch) { Text(month.format(first), style = MaterialTheme.typography.titleMedium, maxLines = 1) }
        HeaderAction(onPrevious, narrow = touch) { Text("‹") }
        HeaderAction(onToday, narrow = touch) { HeaderText("Today") }
        HeaderAction(onNext, narrow = touch) { Text("›") }
        if (late > 0) LateTriangle(late, onLate)
        Spacer(Modifier.weight(1f))
        // A touch screen has a round button at the bottom instead.
        if (!touch) HeaderAction(onAdd) { Text("+", style = MaterialTheme.typography.titleLarge) }
        Box {
            HeaderAction({ views = true }, narrow = touch) { HeaderText(settings.view.label) }
            DropdownMenu(views, onDismissRequest = { views = false }) {
                CalView.entries.forEach {
                    DropdownMenuItem(text = { Text(it.label) }, onClick = { views = false; onSettings(settings.copy(view = it)) })
                }
                // A narrow screen has no room for a second menu.
                if (touch) {
                    HorizontalDivider()
                    filterRows()
                }
            }
        }
        if (touch) {
            HeaderAction(onRecalculate, Modifier.semantics { contentDescription = "Recalculate" }) {
                Text("↻", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge)
            }
        } else {
            Box {
                HeaderAction({ filters = true }) { HeaderText("Show") }
                DropdownMenu(filters, onDismissRequest = { filters = false }) { filterRows() }
            }
            Button(onClick = onRecalculate, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Recalculate") }
        }
    }
}

/** A header word that is only as wide as it needs to be; a text button's minimum width pushed the last one off. */
@Composable
private fun HeaderAction(
    onClick: () -> Unit, modifier: Modifier = Modifier, narrow: Boolean = false, content: @Composable () -> Unit,
) {
    Box(
        modifier.defaultMinSize(minWidth = if (narrow) 36.dp else 40.dp, minHeight = 48.dp)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = if (narrow) 4.dp else 6.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun HeaderText(text: String) =
    Text(text, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, maxLines = 1)

@Composable
private fun Details(
    item: CalItem, host: CalendarHost, zone: ZoneId, onTick: () -> Unit, onClose: () -> Unit, onDelete: (() -> Unit)?,
) {
    val task = item.task
    val event = item.event
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            if (task == null) Text(item.title)
            else Row(verticalAlignment = Alignment.CenterVertically) {
                // A later occurrence is ticked through the one that exists now.
                RoundCheck(item.done, MaterialTheme.colorScheme.outline, "Done: ${item.title}",
                    enabled = !item.preview, onClick = onTick)
                Text(item.title, Modifier.padding(start = 4.dp))
            }
        },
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
                onDelete?.let { TextButton(onClick = it) { Text("Delete", color = MaterialTheme.colorScheme.error) } }
                if (task != null) {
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
    /** Whether the task after a change would be late or find no time. */
    missed: (SyncTask) -> Boolean,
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
    val cannot = remember(item, to) {
        options.any { it.choice == Choice.BY_DATE } && missed(dropped(task, item, to, Choice.BY_DATE, zone))
    }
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
                options.forEach {
                    TextButton(onClick = { apply(it.choice) }) { Text(it.label) }
                    if (it.choice == Choice.BY_DATE && cannot) {
                        Text("It cannot be finished by then.", color = MaterialTheme.colorScheme.error)
                    }
                }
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

/** Nothing is deleted before this is confirmed. */
@Composable
private fun DeleteDialog(item: CalItem, host: CalendarHost, onClose: () -> Unit) {
    val task = item.task
    val event = item.event
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (task != null) "Delete task?" else "Delete event?") },
        text = {
            Column {
                Text(item.title)
                if (task?.recurrenceJson != null) Text("All coming occurrences are deleted with it.")
                if (event?.repeats == true) Text("This event only")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (task != null) host.deleteTask?.invoke(task.id) else event?.let { host.events?.delete?.invoke(it) }
                onClose()
            }) { Text(if (task != null) "Delete task" else "Delete event", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MonthPicker(shown: LocalDate, onPick: (LocalDate) -> Unit, onClose: () -> Unit) {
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
