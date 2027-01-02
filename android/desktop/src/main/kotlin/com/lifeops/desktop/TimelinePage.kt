package com.lifeops.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.calendar.planDays
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.syncDayLoads
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.ScreenTitle
import com.lifeops.briefing.ui.computed
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

private const val SHOWN_DAYS = 35
private const val LEAD_DAYS = 7L
private const val PAGE_DAYS = 14L
private const val MAX_PLAN_DAYS = 120L
private val DAY_WIDTH = 24.dp
private val ROW_HEIGHT = 28.dp
private val NAME_WIDTH = 200.dp
private val HANDLE = 7.dp

private class Dragging(val id: String, val drag: TimelineDrag, val by: Float)

/** A drag waiting for an answer about the tasks that wait for the one moved. */
private data class Asked(val id: String, val drag: TimelineDrag, val days: Long)

/** Bars from start to due, with what waits for what. [onOpenTask] shows one on the Tasks page. */
@Composable
internal fun TimelinePage(
    tasks: List<SyncTask>, commands: TaskCommands?, hours: WorkHours, now: Instant, busy: List<TimeSpan>,
    onOpenTask: (String) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val today = now.atZone(zone).toLocalDate()
    var offset by remember { mutableStateOf(0L) }
    val from = today.minusDays(LEAD_DAYS).plusDays(offset)
    val to = from.plusDays(SHOWN_DAYS - 1L)
    val through = maxOf(today, minOf(to, today.plusDays(MAX_PLAN_DAYS)))
    val planned by computed(tasks, hours, busy, now, through, initial = emptyList<Pair<String, TimeSpan>>()) {
        val plan = planDays(tasks, busy, hours, now, through, zone)
        // A later occurrence of a repeat is drawn on the task that exists now.
        plan.blocks.map { (id, span) -> (plan.source[id]?.id ?: id) to span }
    }
    val over by computed(tasks, hours, busy, now, initial = emptySet<java.time.LocalDate>()) {
        syncDayLoads(tasks, hours, now, zone, busy).filter { it.due > it.free }.map { it.date }.toSet()
    }
    val all = remember(tasks, planned) { timelineRows(tasks, planned, zone) }
    val rows = all.filter { it.last >= from && it.first <= to }
    val load = remember(planned, from) { plannedPerDay(planned, from, SHOWN_DAYS, zone) }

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
        if (drag != TimelineDrag.START && dependentsOf(id, tasks).isNotEmpty()) asked = Asked(id, drag, days)
        else apply(id, drag, days, false)
    }

    asked?.let { ask ->
        val waiting = dependentsOf(ask.id, tasks)
        val alone = remember(ask, tasks) {
            becomingShort(tasks, timelineEdits(ask.id, ask.drag, ask.days, tasks, false, zone), hours, now, zone, busy)
        }
        val together = remember(ask, tasks) {
            becomingShort(tasks, timelineEdits(ask.id, ask.drag, ask.days, tasks, true, zone), hours, now, zone, busy)
        }
        AlertDialog(
            onDismissRequest = { asked = null },
            title = { Text("Move dependents too?") },
            text = {
                Column {
                    Text("Waiting for this: ${waiting.joinToString(", ") { it.title }}")
                    Text("Only this task. ${shortWords(alone)}", Modifier.padding(top = 8.dp))
                    Text("Dependents too. ${shortWords(together)}", Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = { asked = null; apply(ask.id, ask.drag, ask.days, true) }) {
                    Text("Move dependents too")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { asked = null }) { Text("Cancel") }
                    TextButton(onClick = { asked = null; apply(ask.id, ask.drag, ask.days, false) }) {
                        Text("Only this task")
                    }
                }
            },
        )
    }

    val dayPx = with(LocalDensity.current) { DAY_WIDTH.toPx() }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Timeline")
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { offset -= PAGE_DAYS }) { Text("Earlier") }
            TextButton(onClick = { offset = 0 }) { Text("Today") }
            TextButton(onClick = { offset += PAGE_DAYS }) { Text("Later") }
            Text("${from.format(DAY_FORMAT)} to ${to.format(DAY_FORMAT)}", Modifier.padding(start = 8.dp))
            if (all.size > rows.size) {
                Text("${all.size - rows.size} outside these dates", Modifier.padding(start = 16.dp),
                    style = MaterialTheme.typography.bodySmall)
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
        if (all.isEmpty()) Text("No task has a due date or planned time.", Modifier.padding(16.dp))
        Row(Modifier.fillMaxSize()) {
            val scroll = rememberScrollState()
            val across = rememberScrollState()
            val width: Dp = DAY_WIDTH * SHOWN_DAYS
            // The names and the bars scroll down together; only the bars scroll across.
            Row(Modifier.fillMaxSize().verticalScroll(scroll)) {
                Column(Modifier.width(NAME_WIDTH)) {
                    Box(Modifier.height(ROW_HEIGHT * 2))
                    rows.forEach { row ->
                        Text(row.task.title,
                            Modifier.height(ROW_HEIGHT).width(NAME_WIDTH).clickable { onOpenTask(row.task.id) }
                                .testTag("timeline-name-${row.task.id}").padding(horizontal = 8.dp, vertical = 4.dp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Box(Modifier.weight(1f).horizontalScroll(across)) {
                    Column(Modifier.width(width)) {
                        Row(Modifier.height(ROW_HEIGHT)) {
                            for (i in 0 until SHOWN_DAYS) {
                                val date = from.plusDays(i.toLong())
                                Text(date.dayOfMonth.toString(), Modifier.width(DAY_WIDTH),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (date == today) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        // Planned hours a day, red where what is due does not fit.
                        Row(Modifier.height(ROW_HEIGHT).testTag("timeline-load")) {
                            load.forEachIndexed { i, sum ->
                                val hoursPlanned = sum.toMinutes() / 60.0
                                val late = from.plusDays(i.toLong()) in over
                                Box(Modifier.width(DAY_WIDTH).fillMaxHeight().padding(1.dp).background(
                                    when {
                                        late -> MaterialTheme.colorScheme.errorContainer
                                        hoursPlanned > 0 -> MaterialTheme.colorScheme.secondaryContainer
                                        else -> MaterialTheme.colorScheme.surfaceVariant
                                    },
                                ), contentAlignment = Alignment.Center) {
                                    if (hoursPlanned > 0) {
                                        Text("${hoursPlanned.roundToInt()}", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        Box(Modifier.size(width, ROW_HEIGHT * rows.size)) {
                            val line = MaterialTheme.colorScheme.tertiary
                            Canvas(Modifier.size(width, ROW_HEIGHT * rows.size)) {
                                val height = ROW_HEIGHT.toPx()
                                val day = DAY_WIDTH.toPx()
                                val at = rows.withIndex().associate { it.value.task.id to it.index }
                                rows.forEachIndexed { i, row ->
                                    dependencyIds(row.task.dependenciesJson).forEach { before ->
                                        val j = at[before] ?: return@forEach
                                        val endX = (ChronoUnit.DAYS.between(from, rows[j].last) + 1) * day
                                        val startX = ChronoUnit.DAYS.between(from, row.first) * day
                                        val fromY = (j + 0.5f) * height
                                        val toY = (i + 0.5f) * height
                                        drawLine(line, Offset(endX, fromY), Offset(endX, toY), 1.5f)
                                        drawLine(line, Offset(endX, toY), Offset(startX, toY), 1.5f)
                                    }
                                }
                            }
                            rows.forEachIndexed { i, row ->
                                Bar(row, ChronoUnit.DAYS.between(from, row.first).toInt(),
                                    ChronoUnit.DAYS.between(from, row.last).toInt(),
                                    ChronoUnit.DAYS.between(from, today).toInt(),
                                    row.planned.map { ChronoUnit.DAYS.between(from, it).toInt() },
                                    ROW_HEIGHT * i, dragging?.takeIf { it.id == row.task.id }, dayPx,
                                    canDrag = commands != null && row.hasDue,
                                    onDrag = { drag, by -> dragging = Dragging(row.task.id, drag, by) },
                                    onDrop = { drag, by ->
                                        dragging = null
                                        drop(row.task.id, drag, (by / dayPx).roundToInt().toLong())
                                    },
                                    onCancel = { dragging = null })
                            }
                        }
                    }
                }
            }
        }
    }
}

private val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy")

private fun shortWords(titles: List<String>) =
    if (titles.isEmpty()) "Nothing becomes short." else "Would become short: ${titles.joinToString(", ")}"

/** One task's bar. Days are counted from the left edge and may lie outside what is shown. */
@Composable
private fun Bar(
    row: TimelineRow, first: Int, last: Int, today: Int, planned: List<Int>, top: Dp, dragging: Dragging?,
    dayPx: Float, canDrag: Boolean, onDrag: (TimelineDrag, Float) -> Unit, onDrop: (TimelineDrag, Float) -> Unit,
    onCancel: () -> Unit,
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
    val shownLeft = left.coerceIn(0, SHOWN_DAYS)
    val shownRight = (right + 1).coerceIn(0, SHOWN_DAYS)
    if (shownRight <= shownLeft) return
    val late = row.hasDue && last < today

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

    Box(
        Modifier.offset(DAY_WIDTH * shownLeft, top + 5.dp).size(DAY_WIDTH * (shownRight - shownLeft), ROW_HEIGHT - 10.dp)
            .background(
                if (late) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                RoundedCornerShape(4.dp),
            )
            .testTag("bar-${row.task.id}"),
    ) {
        planned.forEach { day ->
            if (day in shownLeft until shownRight) {
                Box(Modifier.offset(DAY_WIDTH * (day - shownLeft) + 3.dp, 6.dp).size(DAY_WIDTH - 6.dp, 6.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)))
            }
        }
        Box(Modifier.fillMaxSize().then(grip(TimelineDrag.MOVE)))
        if (canDrag && row.hasStart && left >= 0) {
            Box(Modifier.align(Alignment.CenterStart).width(HANDLE).fillMaxHeight()
                .background(MaterialTheme.colorScheme.outline).testTag("start-${row.task.id}")
                .then(grip(TimelineDrag.START)))
        }
        if (canDrag && right < SHOWN_DAYS) {
            Box(Modifier.align(Alignment.CenterEnd).width(HANDLE).fillMaxHeight()
                .background(MaterialTheme.colorScheme.outline).testTag("due-${row.task.id}")
                .then(grip(TimelineDrag.DUE)))
        }
    }
}
