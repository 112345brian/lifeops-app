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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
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
    /** Sets the tags the app keeps beside an event, as it keeps travel. */
    val tag: ((CalEvent, List<String>) -> Unit)? = null,
)

/** What the platform does for the calendar; anything null is not offered. */
class CalendarHost(
    val changeTask: (id: String, edit: (SyncTask) -> SyncTask) -> Unit,
    val setDone: (id: String, done: Boolean) -> Unit,
    /** Opens the task editor for a new item; it makes tasks and events alike. [at] is the time
     * tapped or drawn on the grid, null from Add, which leaves a task to be scheduled. */
    val newItem: (at: TimeSpan?) -> Unit,
    val openTask: (id: String) -> Unit,
    val openEvent: ((CalEvent) -> Unit)? = null,
    val events: EventWrites? = null,
    val deleteTask: ((id: String) -> Unit)? = null,
    /** Asks to read the device's calendars; null once they are shown, or where there are none. */
    val showDeviceCalendar: (() -> Unit)? = null,
)

/** A time to bring on screen, such as that of an event just added. Each one is shown once. */
class CalendarJump(val at: Instant, val allDay: Boolean = false)

/** What the calendar remembers between openings. */
data class CalendarSettings(val view: CalView, val filter: CalFilter = CalFilter())

private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
private val SHORT_MONTH = DateTimeFormatter.ofPattern("MMM", Locale.US)
private val DAY = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
private val YEAR = Regex("\\d{4}")
private val HEADER_SHAPE = RoundedCornerShape(6.dp)
/** The narrowest width that holds the whole header in one row. */
private val ONE_ROW_WIDTH = 760.dp

/** The month and year of the days on screen, or the range of months they span. */
internal fun periodTitle(first: LocalDate, last: LocalDate): String = when {
    first.year != last.year -> "${MONTH.format(first)} – ${MONTH.format(last)}"
    first.month != last.month -> "${SHORT_MONTH.format(first)} – ${MONTH.format(last)}"
    else -> MONTH.format(first)
}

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
    jump: CalendarJump? = null,
) {
    var now by remember { mutableStateOf(clock()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = clock() } }
    val today = now.atZone(zone).toLocalDate()
    var anchor by remember { mutableStateOf(today) }
    var recalculated by remember { mutableStateOf(0) }
    val weekStart: DayOfWeek = remember { WeekFields.of(Locale.getDefault()).firstDayOfWeek }
    val view = settings.view
    val days = remember(view, anchor, weekStart) { shownDays(view, anchor, weekStart) }
    val scope = rememberCoroutineScope()
    val pan = remember(view) {
        DayPan(view.days, if (view == CalView.WEEK) 7 else 1, scope) { anchor = moveAnchor(view, anchor, it) }
    }
    DisposableEffect(pan) { onDispose { pan.stop() } }
    // While the calendar moves, the days about to come on screen are drawn too.
    val buffer = pan.buffer
    val drawnDays = remember(days, buffer) {
        (-buffer until days.size + buffer).map { days.first().plusDays(it.toLong()) }
    }
    LaunchedEffect(drawnDays) { onShown(drawnDays.first(), drawnDays.last()) }

    // Planned again only when something changes, never just because time passed.
    val plan by computed(
        tasks, events, hours, drawnDays.last(), recalculated, today,
        initial = CalendarPlan(emptyList(), emptyList()),
    ) { StandingPlan.shared.calendar(tasks, events, hours, clock(), drawnDays.last(), zone) }
    val items = remember(plan, settings.filter) { visible(plan.items, settings.filter) }
    val late = remember(plan) { lateTasks(plan) }
    val ignored = remember(plan, now) { ignoredByDay(plan.ignored, now, zone) }
    val open by computed(drawnDays, hours, initial = null) {
        if (hours.sets.byId(hours.sets.defaultId) == null) null else drawnDays.associateWith { day ->
            if (day in hours.daysOff || day in hours.sets.daysOff) emptyList() else hours.sets.windowsFor(null, emptyList())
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
    LaunchedEffect(jump) {
        val to = jump ?: return@LaunchedEffect
        val at = to.at.atZone(zone)
        pan.stop()
        anchor = at.toLocalDate()
        if (!to.allDay) {
            scroll.scrollTo(pixels((at.hour * 60 + at.minute - 60).coerceAtLeast(0)))
            placed = scroll.value
            settled = true
        }
    }
    var opened by remember { mutableStateOf<CalItem?>(null) }
    var dropping by remember { mutableStateOf<Pair<CalItem, TimeSpan>?>(null) }
    var picking by remember { mutableStateOf(false) }
    var showLate by remember { mutableStateOf(false) }
    var showIgnored by remember { mutableStateOf<LocalDate?>(null) }
    var pointed by remember { mutableStateOf<CalItem?>(null) }
    var deleting by remember { mutableStateOf<CalItem?>(null) }

    fun page(forward: Boolean, far: Boolean) { anchor = moveAnchor(view, anchor, forward, far) }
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
        create = { host.newItem(it) },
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
    // Again after a jump, so the arrows work once a search has closed.
    LaunchedEffect(jump) { if (!touch) runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxSize().focusRequester(focus).onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isMetaPressed) false
        else when (event.key) {
            Key.DirectionLeft -> { page(false, event.isShiftPressed); true }
            Key.DirectionRight -> { page(true, event.isShiftPressed); true }
            Key.C -> { host.newItem(null); true }
            Key.T -> { anchor = today; true }
            // The block under the pointer, as it is now on the calendar.
            Key.Delete -> items.find { it.key == pointed?.key }?.takeIf(::canDelete)?.let { deleting = it; true } ?: false
            else -> false
        }
    }.focusable()) {
        Header(
            days.first(), days.last(), settings, calendars, tasks, touch,
            late = late.size,
            onLate = { showLate = true },
            onMonth = { picking = true },
            onPrevious = { page(false, it) }, onNext = { page(true, it) }, onToday = { pan.stop(); anchor = today },
            onSettings = onSettings,
            onAdd = { host.newItem(null) },
            onRecalculate = { StandingPlan.shared.recalculate(); recalculated++ },
            onShowDeviceCalendar = host.showDeviceCalendar,
        )
        DayHeaders(drawnDays, pan, today) { anchor = it; onSettings(settings.copy(view = CalView.DAY)) }
        AllDayRow(drawnDays, pan, items, zone, ignored.mapValues { it.value.size }, onIgnored = { showIgnored = it }) { opened = it }
        HorizontalDivider()
        Box(Modifier.weight(1f)) {
            HourGrid(drawnDays, pan, items, now, zone, open, hourHeight, scroll, touch, actions, Modifier.fillMaxSize())
            if (touch) AddFab("Add", { host.newItem(null) }, Modifier.align(Alignment.BottomEnd).padding(16.dp))
        }
    }

    opened?.let { item ->
        Details(
            item, host, zone, onTick = { tick(item); opened = null }, onClose = { opened = null },
            onDelete = if (canDelete(item)) ({ opened = null; deleting = item }) else null,
        )
    }
    dropping?.let { (item, to) ->
        DropDialog(
            item, to, host, clock(), zone, onClose = { dropping = null },
            missed = { changed -> missesDeadline(tasks, changed) { calendarPlan(it, events, hours, clock(), days.last(), zone) } },
        )
    }
    deleting?.let { item -> DeleteDialog(item, host, onClose = { deleting = null }) }
    if (picking) MonthPicker(anchor, onPick = { pan.stop(); anchor = it; picking = false }, onClose = { picking = false })
    if (showLate) {
        LateDialog(late, zone, today, host, onClose = { showLate = false })
    }
    showIgnored?.let { day ->
        IgnoredDialog(ignored[day].orEmpty(), zone, host, onClose = { showIgnored = null })
    }
}

@Composable
private fun Header(
    first: LocalDate, last: LocalDate, settings: CalendarSettings, calendars: List<CalCalendar>, tasks: List<SyncTask>,
    touch: Boolean, late: Int, onLate: () -> Unit,
    onMonth: () -> Unit, onPrevious: (far: Boolean) -> Unit, onNext: (far: Boolean) -> Unit, onToday: () -> Unit,
    onSettings: (CalendarSettings) -> Unit, onAdd: () -> Unit, onRecalculate: () -> Unit,
    onShowDeviceCalendar: (() -> Unit)?,
) {
    var views by remember { mutableStateOf(false) }
    var filters by remember { mutableStateOf(false) }
    // Whether shift was down at the last press on an arrow, which a click does not say.
    var shift by remember { mutableStateOf(false) }
    val noteShift = Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press) shift = event.keyboardModifiers.isShiftPressed
            }
        }
    }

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
        val tags = tasks.flatMap { it.tags.ifEmpty { listOf("") } }.distinct().sorted()
        if (tags.size > 1) tags.forEach { tag ->
            row(tag.ifEmpty { "Untagged" }, tag !in filter.tags) {
                filter.copy(tags = if (it) filter.tags - tag else filter.tags + tag)
            }
        }
        calendars.forEach { calendar ->
            row(calendar.name, calendar.id !in filter.calendars) {
                filter.copy(calendars = if (it) filter.calendars - calendar.id else filter.calendars + calendar.id)
            }
        }
        onShowDeviceCalendar?.let { show ->
            DropdownMenuItem(text = { Text("Show phone calendar") }, onClick = { views = false; filters = false; show() })
        }
    }

    // The month opens the date picker; its years are set lighter than its months.
    @Composable
    fun title(wide: Boolean, modifier: Modifier = Modifier) = HeaderAction(onMonth, modifier) {
        val text = periodTitle(first, last)
        val year = SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildAnnotatedString {
                    append(text)
                    YEAR.findAll(text).forEach { addStyle(year, it.range.first, it.range.last + 1) }
                },
                Modifier.weight(1f, fill = false),
                style = if (wide) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Black,
                // A range of two years takes two lines on a narrow phone rather than being cut.
                maxLines = 2,
            )
            Icon(Icons.Filled.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    @Composable
    fun pager() {
        @Composable
        fun arrow(glyph: String, name: String, onClick: () -> Unit) =
            HeaderAction(onClick, noteShift.semantics { contentDescription = name }) {
                Text(glyph, style = MaterialTheme.typography.headlineSmall)
            }
        arrow("‹", "Previous") { onPrevious(shift); shift = false }
        HeaderAction(onToday) { HeaderText("Today") }
        arrow("›", "Next") { onNext(shift); shift = false }
    }

    @Composable
    fun choices() {
        // A touch screen has a round button at the bottom instead.
        if (!touch) HeaderAction(onAdd) { Text("+", style = MaterialTheme.typography.headlineSmall) }
        Box {
            // A flat block, as the sign has them; a hairline outline hardly showed.
            FilledTonalButton(
                onClick = { views = true },
                shape = HEADER_SHAPE,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface),
                contentPadding = PaddingValues(start = 12.dp, end = 4.dp),
            ) {
                HeaderText(settings.view.label)
                Icon(Icons.Filled.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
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
        if (!touch) Box {
            HeaderAction({ filters = true }) { HeaderText("Show") }
            DropdownMenu(filters, onDismissRequest = { filters = false }) { filterRows() }
        }
    }

    @Composable
    fun recalculate() {
        Button(
            onClick = onRecalculate,
            modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = "Recalculate" },
            shape = HEADER_SHAPE,
            contentPadding = PaddingValues(horizontal = 12.dp),
        ) {
            Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp))
            Text("Recalculate", Modifier.padding(start = 6.dp), maxLines = 1, softWrap = false)
        }
    }

    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        // Too narrow for one row: the month and moving about above, the rest below.
        if (touch || maxWidth < ONE_ROW_WIDTH) Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // Weighted so that the arrows are measured first and always fit.
                title(wide = false, Modifier.weight(1f, fill = false))
                pager()
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (late > 0) LateTriangle(late, onLate)
                Spacer(Modifier.weight(1f))
                choices()
                recalculate()
                Spacer(Modifier.width(4.dp))
            }
        } else Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            title(wide = true)
            Spacer(Modifier.width(16.dp))
            pager()
            if (late > 0) LateTriangle(late, onLate)
            Spacer(Modifier.weight(1f))
            choices()
            recalculate()
        }
    }
}

@Composable
private fun HeaderAction(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun HeaderText(text: String) =
    Text(text, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge, maxLines = 1)

@Composable
private fun Details(
    item: CalItem, host: CalendarHost, zone: ZoneId, onTick: () -> Unit, onClose: () -> Unit, onDelete: (() -> Unit)?,
) {
    val task = item.task
    val event = item.event
    var more by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // A later occurrence is ticked through the one that exists now.
                if (task != null) RoundCheck(item.done, MaterialTheme.colorScheme.outline, "Done: ${item.title}",
                    enabled = !item.preview, onClick = onTick)
                Text(item.title, Modifier.weight(1f).padding(start = 4.dp))
                if (onDelete != null) Box {
                    IconButton(onClick = { more = true }, Modifier.semantics { contentDescription = "More options" }) {
                        Text("⋮")
                    }
                    DropdownMenu(more, onDismissRequest = { more = false }) {
                        DropdownMenuItem(
                            text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                            onClick = { more = false; onDelete() },
                        )
                    }
                }
                IconButton(onClick = onClose, Modifier.semantics { contentDescription = "Close" }) { Text("✕") }
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val start = item.span.start.atZone(zone)
                Text(DAY.format(start) + if (item.allDay) "" else " · " + timeRange(item.span, zone))
                if (task == null) {
                    val day = start.toLocalDate()
                    val minute = if (item.allDay) null else start.hour * 60 + start.minute
                    CostRow(eventCostItem(day, item.title), item.title, day, minute,
                        minute?.let { it + item.span.duration.toMinutes().toInt() })
                }
                task?.deadlineEpochMillis?.let {
                    Text("Due " + DAY.format(Instant.ofEpochMilli(it).atZone(zone)),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                task?.tags?.takeIf { it.isNotEmpty() }?.let {
                    Text(it.joinToString(" ") { tag -> "#$tag" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (event != null) EventTags(event, host.events)
                if (event?.repeats == true || task?.recurrenceJson != null) Text("Repeats")
                event?.location?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (event != null && !event.allDay) EventTravel(event, host.events)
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
            if (task != null) {
                // A later occurrence is edited through the one that exists now.
                TextButton(onClick = { onClose(); host.openTask(task.id) }) { Text("Edit") }
            } else if (event != null && host.openEvent != null) {
                TextButton(onClick = { onClose(); host.openEvent.invoke(event) }) { Text("Edit in calendar") }
            }
        },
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
private fun EventTags(event: CalEvent, writes: EventWrites?) {
    var chosen by remember(event) { mutableStateOf(event.tags) }
    val tag = writes?.tag
    if (tag == null) {
        if (chosen.isNotEmpty()) Text(chosen.joinToString(" ") { "#$it" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    TagChips(chosen, LocalTags.current.map { it.name }) { name, on ->
        chosen = if (on) (chosen + name).distinct() else chosen - name
        tag(event, chosen)
    }
}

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
