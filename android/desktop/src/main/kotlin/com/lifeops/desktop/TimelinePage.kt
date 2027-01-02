package com.lifeops.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.calendar.planDays
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.syncDayLoads
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.ScreenTitle
import com.lifeops.briefing.ui.computed
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/** As many days as fit are shown, within these. */
private const val MIN_DAYS = 7
private const val MAX_DAYS = 35
private const val LEAD_DAYS = 7L
private const val PAGE_DAYS = 14L
private const val MAX_PLAN_DAYS = 120L
// At font scale 1; all three grow with the text.
private val MIN_DAY_WIDTH = 24.dp
private val ROW_HEIGHT = 28.dp
private val NAME_WIDTH = 200.dp
// A handle is grabbed this far outside its end of the bar and this far inside it.
private val HANDLE_OUT = 8.dp
private val HANDLE_IN = 6.dp

private class Dragging(val id: String, val drag: TimelineDrag, val by: Float)

/** A drag waiting for an answer about what it would do. */
private data class Asked(val id: String, val drag: TimelineDrag, val days: Long)

/**
 * Bars from start to due, with what waits for what. [onOpenTask] shows one on the Tasks page.
 *
 * With [chain], only those tasks are drawn, at the height they need and with no load row; moves
 * are still worked out over every task. [path] is the run of tasks, last first, whose links are
 * drawn heavy, and [flagged] tasks are marked with "!".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TimelinePage(
    tasks: List<SyncTask>, commands: TaskCommands?, hours: WorkHours, now: Instant, busy: List<TimeSpan>,
    chain: Set<String>? = null, path: List<String> = emptyList(), flagged: Set<String> = emptySet(),
    onOpenTask: (String) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val today = now.atZone(zone).toLocalDate()
    var offset by remember { mutableStateOf(0L) }
    val density = LocalDensity.current
    val scale = density.fontScale.coerceAtLeast(1f)
    val rowHeight = ROW_HEIGHT * scale

    val whole = if (chain == null) Modifier.fillMaxSize() else Modifier.fillMaxWidth()
    BoxWithConstraints(whole) {
    val nameWidth = minOf(NAME_WIDTH * scale, maxWidth * 0.4f)
    val barsWidth = maxWidth - nameWidth
    val days = (barsWidth / (MIN_DAY_WIDTH * scale)).toInt().coerceIn(MIN_DAYS, MAX_DAYS)
    val dayWidth = barsWidth / days
    val page = minOf(PAGE_DAYS, days / 2L)
    val from = today.minusDays(minOf(LEAD_DAYS, days / 5L)).plusDays(offset)
    val to = from.plusDays(days - 1L)
    val through = maxOf(today, minOf(to, today.plusDays(MAX_PLAN_DAYS)))
    val planned by computed(tasks, hours, busy, now, through, initial = emptyList<Pair<String, TimeSpan>>()) {
        val plan = planDays(tasks, busy, hours, now, through, zone)
        // A later occurrence of a repeat is drawn on the task that exists now.
        plan.blocks.map { (id, span) -> (plan.source[id]?.id ?: id) to span }
    }
    val over by computed(tasks, hours, busy, now, chain == null, initial = emptySet<LocalDate>()) {
        if (chain != null) emptySet() else syncDayLoads(tasks, hours, now, zone, busy).filter { it.due > it.free }.map { it.date }.toSet()
    }
    val every = remember(tasks, planned) { timelineRows(tasks, planned, zone) }
    val all = if (chain == null) every else every.filter { it.task.id in chain }
    val rows = all.filter { it.last >= from && it.first <= to }
    val load = remember(planned, from, days) { plannedPerDay(planned, from, days, zone) }

    var dragging by remember { mutableStateOf<Dragging?>(null) }
    var asked by remember { mutableStateOf<Asked?>(null) }
    var step by remember { mutableStateOf<TimelineStep?>(null) }
    var short by remember { mutableStateOf(emptyList<String>()) }

    fun apply(id: String, drag: TimelineDrag, days: Long, withDependents: Boolean) {
        val edits = timelineEdits(id, drag, days, tasks, withDependents, zone)
        val save = commands ?: return
        if (edits.isEmpty()) return
        short = becomingShort(tasks, edits, hours, now, zone, busy)
        step = timelineStep(tasks, edits)
        save.changeAll(edits)
    }

    fun drop(id: String, drag: TimelineDrag, days: Long) {
        if (timelineEdits(id, drag, days, tasks, false, zone).isEmpty()) return
        val alone = timelineEdits(id, drag, days, tasks, false, zone)
        // Asked before saving whenever other tasks are involved: they wait, go short or end up out of order.
        if ((drag != TimelineDrag.START && dependentsOf(id, tasks).isNotEmpty()) ||
            becomingShort(tasks, alone, hours, now, zone, busy).isNotEmpty() ||
            becomingDueAfter(tasks, alone).isNotEmpty()
        ) {
            asked = Asked(id, drag, days)
        } else {
            apply(id, drag, days, false)
        }
    }

    asked?.let { ask ->
        val waiting = if (ask.drag == TimelineDrag.START) emptyList() else dependentsOf(ask.id, tasks)
        fun outcome(together: Boolean): List<String> {
            val edits = timelineEdits(ask.id, ask.drag, ask.days, tasks, together, zone)
            return shiftWords(tasks, edits, zone, today) +
                shortWords(becomingShort(tasks, edits, hours, now, zone, busy)) +
                becomingDueAfter(tasks, edits)
        }
        val alone = remember(ask, tasks) { outcome(false) }
        val together = remember(ask, tasks) { outcome(true) }
        AlertDialog(
            onDismissRequest = { asked = null },
            title = { Text(if (waiting.isEmpty()) "Move?" else "Move dependents too?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (waiting.isEmpty()) {
                        alone.forEach { Text(it) }
                    } else {
                        Text("Waiting for this: ${waiting.joinToString(", ") { it.title }}")
                        Text("Only this task:", Modifier.padding(top = 8.dp), fontWeight = FontWeight.Bold)
                        alone.forEach { Text(it) }
                        Text("Dependents too:", Modifier.padding(top = 8.dp), fontWeight = FontWeight.Bold)
                        together.forEach { Text(it) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { asked = null; apply(ask.id, ask.drag, ask.days, waiting.isNotEmpty()) }) {
                    Text(if (waiting.isEmpty()) "Move" else "Move dependents too")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { asked = null }) { Text("Cancel") }
                    if (waiting.isNotEmpty()) {
                        TextButton(onClick = { asked = null; apply(ask.id, ask.drag, ask.days, false) }) {
                            Text("Only this task")
                        }
                    }
                }
            },
        )
    }

    val dayPx = with(density) { dayWidth.toPx() }
    val todayAt = ChronoUnit.DAYS.between(from, today).toInt()
    // Columns that begin a month.
    val months = (0 until days).filter { from.plusDays(it.toLong()).dayOfMonth == 1 }
    val links = remember(rows, tasks) {
        val at = rows.withIndex().associate { it.value.task.id to it.index }
        rows.flatMapIndexed { i, row -> beforeIds(row.task, tasks).mapNotNull { before -> at[before]?.let { it to i } } }
    }
    val lineColor = MaterialTheme.colorScheme.tertiary
    val todayColor = MaterialTheme.colorScheme.onBackground
    val monthColor = MaterialTheme.colorScheme.outline
    // With a run marked, the other links step back.
    val quietColor = if (path.isEmpty()) lineColor else MaterialTheme.colorScheme.outline
    val heavy = path.zipWithNext { after, before -> before to after }.toSet()

    // A goal with nothing dated has no bars to show.
    if (chain == null || all.isNotEmpty() || step != null) Column(whole) {
        if (chain == null) ScreenTitle("Timeline")
        FlowRow {
            val middle = Modifier.align(Alignment.CenterVertically)
            TextButton(onClick = { offset -= page }) { Text("Earlier") }
            TextButton(onClick = { offset = 0 }) { Text("Today") }
            TextButton(onClick = { offset += page }) { Text("Later") }
            Text("${dayLabel(from, today)} to ${dayLabel(to, today)}", middle.padding(start = 8.dp))
            if (all.size > rows.size) {
                Text("${all.size - rows.size} outside these dates", middle.padding(start = 16.dp),
                    style = MaterialTheme.typography.bodySmall)
            }
            // Keys to the marks, each shown only when its mark is.
            if (rows.any { row -> row.planned.any { it in from..to } }) {
                Key("Planned work", middle) {
                    Box(Modifier.size(20.dp, 14.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)),
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.size(10.dp, 6.dp)
                            .background(MaterialTheme.colorScheme.onPrimary, RoundedCornerShape(2.dp)))
                    }
                }
            }
            if (links.any { (j, k) -> (rows[j].task.id to rows[k].task.id) in heavy }) {
                Key("Critical path", middle) { Box(Modifier.size(20.dp, 4.dp).background(lineColor)) }
            }
        }
        step?.let { done ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Moved: ${done.before.joinToString(", ") { it.title }}", Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { commands?.changeAll(undoEdits(done)); step = null; short = emptyList() }) {
                    Text("Undo")
                }
            }
            if (short.isNotEmpty()) {
                Text(shortWords(short), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        if (chain == null && all.isEmpty()) Text("No task has a due date or planned time.", Modifier.padding(16.dp))
        // Months and days stay put above the rows.
        Box(Modifier.padding(start = nameWidth).width(barsWidth).height(rowHeight * 0.75f).clipToBounds()) {
            // The first column names its month unless the next month's name is about to follow.
            val named = if (months.any { it < 3 }) months else listOf(0) + months
            named.forEach { i ->
                Text(from.plusDays(i.toLong()).format(MONTH_FORMAT),
                    Modifier.offset(dayWidth * i).wrapContentWidth(Alignment.Start, unbounded = true),
                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, maxLines = 1)
            }
        }
        Row(Modifier.padding(start = nameWidth).height(rowHeight)) {
            for (i in 0 until days) {
                val date = from.plusDays(i.toLong())
                Text(date.dayOfMonth.toString(),
                    Modifier.width(dayWidth).then(
                        if (date == today) Modifier.semantics { contentDescription = "Today, ${dayLabel(date, today)}" }
                        else Modifier,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (date == today) FontWeight.Black else null,
                    textDecoration = if (date == today) TextDecoration.Underline else null,
                    color = if (date == today) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        // Planned hours a day, marked where what is due does not fit.
        if (chain == null) Row(Modifier.padding(start = nameWidth).height(rowHeight).testTag("timeline-load")) {
            load.forEachIndexed { i, sum ->
                val hoursPlanned = sum.toMinutes() / 60.0
                val date = from.plusDays(i.toLong())
                val tooMuch = date in over
                val (fill, ink) = when {
                    tooMuch -> MaterialTheme.colorScheme.error to MaterialTheme.colorScheme.onError
                    hoursPlanned > 0 -> MaterialTheme.colorScheme.secondary to MaterialTheme.colorScheme.onSecondary
                    else -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
                }
                val number = if (hoursPlanned > 0) "${hoursPlanned.roundToInt()}" else ""
                Box(
                    Modifier.width(dayWidth).fillMaxHeight().padding(1.dp).background(fill).then(
                        if (!tooMuch) Modifier else Modifier.semantics {
                            contentDescription = "${dayLabel(date, today)}, more due than fits"
                        },
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    val words = if (tooMuch) "$number!" else number
                    if (words.isNotEmpty()) {
                        Text(words, style = MaterialTheme.typography.labelSmall, color = ink, maxLines = 1)
                    }
                }
            }
        }
        val line: @Composable (Int) -> Unit = { i ->
            val row = rows[i]
            Row(Modifier.height(rowHeight)) {
                Row(
                    Modifier.width(nameWidth).fillMaxHeight().clickable { onOpenTask(row.task.id) }
                        .testTag("timeline-name-${row.task.id}").padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (row.late(today) || row.task.id in flagged) {
                        Text("! ", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Black)
                    }
                    Text(row.task.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Bold.takeIf { row.task.id in path })
                }
                Box(
                    Modifier.width(barsWidth).fillMaxHeight().clipToBounds().drawBehind {
                        months.forEach {
                            val x = it * dayWidth.toPx()
                            drawLine(monthColor, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                        }
                        if (todayAt in 0 until days) {
                            val x = todayAt * dayWidth.toPx()
                            drawLine(todayColor, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
                        }
                        // Each row draws its own stretch of every line that passes through it.
                        links.sortedBy { (j, k) -> (rows[j].task.id to rows[k].task.id) in heavy }.forEach { (j, k) ->
                            if (i !in minOf(j, k)..maxOf(j, k)) return@forEach
                            val day = dayWidth.toPx()
                            val marked = (rows[j].task.id to rows[k].task.id) in heavy
                            val color = if (marked) lineColor else quietColor
                            val stroke = (if (marked) 3.5.dp else 1.5.dp).toPx()
                            val endX = (ChronoUnit.DAYS.between(from, rows[j].last) + 1) * day
                            val middle = size.height / 2
                            val top = if (i == minOf(j, k)) middle else 0f
                            val bottom = if (i == maxOf(j, k)) middle else size.height
                            drawLine(color, Offset(endX, top), Offset(endX, bottom), stroke)
                            if (i == k) {
                                val startX = ChronoUnit.DAYS.between(from, rows[k].first) * day
                                drawLine(color, Offset(endX, middle), Offset(startX, middle), stroke)
                            }
                        }
                    },
                ) {
                    Bar(row, ChronoUnit.DAYS.between(from, row.first).toInt(),
                        ChronoUnit.DAYS.between(from, row.last).toInt(), days, dayWidth, rowHeight,
                        row.planned.map { ChronoUnit.DAYS.between(from, it).toInt() },
                        late = row.late(today), words = barWords(row, today, zone),
                        dragging = dragging?.takeIf { it.id == row.task.id }, dayPx = dayPx,
                        canDrag = commands != null && row.hasDue,
                        onDrag = { drag, by -> dragging = Dragging(row.task.id, drag, by) },
                        onDrop = { drag, by ->
                            dragging = null
                            drop(row.task.id, drag, (by / dayPx).roundToInt().toLong())
                        },
                        onCancel = { dragging = null },
                        onStep = { drag, by -> drop(row.task.id, drag, by) })
                }
            }
        }
        if (chain == null) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(rows.size, key = { rows[it].task.id }) { line(it) }
            }
        } else {
            rows.forEachIndexed { i, row -> key(row.task.id) { line(i) } }
        }
    }
    }
}

/** What a mark on the bars means. */
@Composable
private fun Key(name: String, modifier: Modifier, mark: @Composable () -> Unit) {
    Row(modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        mark()
        Text(name, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall)
    }
}

private val MONTH_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy")

private fun shortWords(titles: List<String>) =
    if (titles.isEmpty()) "Nothing becomes short." else "Would become short: ${titles.joinToString(", ")}"

/**
 * One task's bar. Days are counted from the left edge and may lie outside what is shown. Dragged by
 * mouse, or focused and moved with the arrow keys: Shift moves the start alone, Alt the due end.
 */
@Composable
private fun Bar(
    row: TimelineRow, first: Int, last: Int, days: Int, dayWidth: Dp, rowHeight: Dp, planned: List<Int>,
    late: Boolean, words: String, dragging: Dragging?, dayPx: Float, canDrag: Boolean,
    onDrag: (TimelineDrag, Float) -> Unit, onDrop: (TimelineDrag, Float) -> Unit, onCancel: () -> Unit,
    onStep: (TimelineDrag, Long) -> Unit,
) {
    val by = dragging?.let { (it.by / dayPx).roundToInt() } ?: 0
    var left = first
    var right = last
    when (dragging?.drag) {
        TimelineDrag.MOVE -> { left += by; right += by }
        TimelineDrag.START -> left = minOf(left + by, right)
        TimelineDrag.DUE -> right = maxOf(right + by, left)
        null -> Unit
    }
    val shownLeft = left.coerceIn(0, days)
    val shownRight = (right + 1).coerceIn(0, days)

    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val dragNow by rememberUpdatedState(onDrag)
    val dropNow by rememberUpdatedState(onDrop)
    val cancelNow by rememberUpdatedState(onCancel)
    fun grip(drag: TimelineDrag) = if (!canDrag) Modifier else Modifier.pointerInput(row.task.id, drag) {
        var total = 0f
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = { dropNow(drag, total) },
            onDragCancel = { cancelNow() },
        ) { change, amount ->
            change.consume()
            total += amount
            dragNow(drag, total)
        }
    }
    if (shownRight <= shownLeft) return

    val fill = if (late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val ink = if (late) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
    val width = dayWidth * (shownRight - shownLeft)
    val height = rowHeight - 10.dp

    // Wider than the bar, so that the handles can be grabbed from just outside it.
    Box(
        Modifier.offset(dayWidth * shownLeft - HANDLE_OUT).size(width + HANDLE_OUT * 2, rowHeight)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    focus.requestFocus()
                }
            },
    ) {
        if (focused) {
            Box(Modifier.offset(HANDLE_OUT - 3.dp, 2.dp).size(width + 6.dp, rowHeight - 4.dp)
                .border(2.dp, MaterialTheme.colorScheme.onBackground, RoundedCornerShape(6.dp)))
        }
        Box(
            Modifier.offset(HANDLE_OUT, 5.dp).size(width, height)
                .background(fill, RoundedCornerShape(4.dp))
                .testTag("bar-${row.task.id}")
                .semantics(mergeDescendants = true) { contentDescription = words }
                .focusRequester(focus)
                .onFocusChanged { focused = it.isFocused }
                .onKeyEvent { event ->
                    val step = when (event.key) {
                        Key.DirectionLeft -> -1L
                        Key.DirectionRight -> 1L
                        else -> return@onKeyEvent false
                    }
                    if (!canDrag || event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isMetaPressed) {
                        return@onKeyEvent false
                    }
                    onStep(
                        when {
                            event.isShiftPressed -> TimelineDrag.START
                            event.isAltPressed -> TimelineDrag.DUE
                            else -> TimelineDrag.MOVE
                        },
                        step,
                    )
                    true
                }
                .focusable(),
        ) {
            planned.forEach { day ->
                if (day in shownLeft until shownRight) {
                    Box(Modifier.align(Alignment.CenterStart).offset(dayWidth * (day - shownLeft) + 6.dp)
                        .size(dayWidth - 12.dp, 6.dp).background(ink, RoundedCornerShape(2.dp)))
                }
            }
            Box(Modifier.fillMaxSize().then(grip(TimelineDrag.MOVE)))
        }
        @Composable
        fun handle(drag: TimelineDrag, at: Alignment, tag: String) {
            Box(Modifier.align(at).width(HANDLE_OUT + HANDLE_IN).fillMaxHeight().testTag(tag).then(grip(drag))) {
                Box(Modifier.align(Alignment.Center)
                    .offset(if (drag == TimelineDrag.START) 2.dp else (-2).dp)
                    .size(2.dp, height - 6.dp).background(ink))
            }
        }
        if (canDrag && row.hasStart && left >= 0) {
            handle(TimelineDrag.START, Alignment.CenterStart, "start-${row.task.id}")
        }
        if (canDrag && right < days) handle(TimelineDrag.DUE, Alignment.CenterEnd, "due-${row.task.id}")
    }
}
