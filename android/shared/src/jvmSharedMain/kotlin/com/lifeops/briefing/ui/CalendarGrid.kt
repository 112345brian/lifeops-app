package com.lifeops.briefing.ui

import com.lifeops.briefing.tags.TagInfo
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lifeops.briefing.calendar.*
import com.lifeops.briefing.scheduling.TimeSpan
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle as NameStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val GUTTER = 48.dp
/** How far one unit of a trackpad's sideways scroll carries the days. */
private val WHEEL_STEP = 64.dp
internal val MIN_HOUR = 32.dp
internal val MAX_HOUR = 144.dp

/** Green, orange and red of FlowSavvy's smart colouring. */
private val EVENT_COLOUR = Color(0xFF4C8DFF)
private val DONE_COLOUR = Color(0xFF8B8F96)
private val NOW_COLOUR = Urgency.LATE.fill

internal fun hexColour(text: String?): Color? =
    text?.removePrefix("#")?.takeIf { it.length == 6 }?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

internal fun itemColour(item: CalItem, tags: List<TagInfo> = emptyList()): Color {
    val task = item.task
    return when {
        item.done -> DONE_COLOUR
        task != null -> hexColour(task.colour)
            ?: tags.colourOf(task.tags)?.takeIf { item.urgency == Urgency.ON_TIME }?.let { Color(it) }
            ?: item.urgency.fill
        else -> item.event?.let { tags.colourOf(it.tags) }?.let { Color(it) }
            ?: item.event?.colour?.let { Color(it) } ?: EVENT_COLOUR
    }
}

private fun clock(at: Instant, zone: ZoneId, suffix: Boolean = true): String {
    val time = at.atZone(zone).toLocalTime()
    val hour = (time.hour + 11) % 12 + 1
    val minutes = if (time.minute == 0) "" else ":%02d".format(time.minute)
    return "$hour$minutes" + if (suffix) if (time.hour < 12) "am" else "pm" else ""
}

/** "9 - 10:30am", or both halves of the day when they differ. */
internal fun timeRange(span: TimeSpan, zone: ZoneId): String {
    val same = (span.start.atZone(zone).hour < 12) == (span.end.atZone(zone).hour < 12)
    return "${clock(span.start, zone, !same)} - ${clock(span.end, zone)}"
}

private data class Dragging(val item: CalItem, val span: TimeSpan)

/** What the grid reports; it changes nothing itself. */
internal class GridActions(
    val open: (CalItem) -> Unit,
    val tick: (CalItem) -> Unit,
    /** A block dragged or resized to a new time. */
    val drop: (CalItem, TimeSpan) -> Unit,
    val create: (TimeSpan) -> Unit,
    val page: (forward: Boolean, far: Boolean) -> Unit,
    val zoom: (Float) -> Unit,
    val canDrag: (CalItem) -> Boolean,
    /** The mouse came over a block, or left it. */
    val point: (CalItem, over: Boolean) -> Unit,
    val canDelete: (CalItem) -> Boolean,
    /** Asks to delete; nothing is deleted before that is confirmed. */
    val delete: (CalItem) -> Unit,
)

@Composable
internal fun DayHeaders(days: List<LocalDate>, pan: DayPan, today: LocalDate, onDay: (LocalDate) -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        Spacer(Modifier.width(GUTTER))
        PanViewport(pan, Modifier.weight(1f)) {
            Row(Modifier.panned(pan, days.size)) {
                days.forEach { day ->
                    key(day) {
                        Column(Modifier.weight(1f).clickable { onDay(day) }.padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            val here = day == today
                            Text(day.dayOfWeek.getDisplayName(NameStyle.SHORT, Locale.US), style = MaterialTheme.typography.labelSmall,
                                color = if (here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            Box(Modifier.size(28.dp).clip(CircleShape)
                                .background(if (here) MaterialTheme.colorScheme.primary else Color.Transparent),
                                contentAlignment = Alignment.Center) {
                                Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.labelLarge,
                                    color = if (here) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
                            }
                            DayCostMark(day)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AllDayRow(
    days: List<LocalDate>, pan: DayPan, items: List<CalItem>, zone: ZoneId,
    /** How many auto-ignored tasks are due on each day. */
    ignored: Map<LocalDate, Int>, onIgnored: (LocalDate) -> Unit, onOpen: (CalItem) -> Unit,
) {
    val bars = remember(items, days) { allDayBars(items, days, zone) }
    if (days.any { it in ignored }) Row(Modifier.fillMaxWidth()) {
        Spacer(Modifier.width(GUTTER))
        PanViewport(pan, Modifier.weight(1f)) {
            Row(Modifier.panned(pan, days.size)) {
                days.forEach { day ->
                    Box(Modifier.weight(1f).padding(horizontal = 1.dp), contentAlignment = Alignment.Center) {
                        ignored[day]?.let {
                            Text("$it ignored", style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                                    .clickable { onIgnored(day) }.padding(horizontal = 6.dp, vertical = 2.dp))
                        }
                    }
                }
            }
        }
    }
    if (bars.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 90.dp)) {
        val width = (maxWidth - GUTTER) / pan.shown
        PanViewport(pan, Modifier.padding(start = GUTTER)) {
            Box(Modifier.panned(pan, days.size).height(22.dp * (bars.maxOf { it.row } + 1).coerceAtMost(4))) {
                bars.filter { it.row < 4 }.forEach { bar ->
                    val colour = itemColour(bar.item, LocalTags.current)
                    Box(Modifier.offset(x = width * bar.first, y = 22.dp * bar.row)
                        .width(width * (bar.last - bar.first + 1)).height(21.dp).padding(horizontal = 1.dp)
                        .clip(RoundedCornerShape(4.dp)).background(colour.copy(alpha = 0.3f))
                        .clickable { onOpen(bar.item) }.padding(horizontal = 6.dp),
                        contentAlignment = Alignment.CenterStart) {
                        Text(bar.item.title, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Two fingers spread or pinched vertically. One finger is left to scrolling. */
private suspend fun PointerInputScope.pinch(onZoom: (Float) -> Unit) = awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    var last = 0f
    do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val down = event.changes.filter { it.pressed }
        if (down.size >= 2) {
            val gap = abs(down[0].position.y - down[1].position.y)
            if (last > 40f && gap > 40f) onZoom(gap / last)
            last = gap
            down.forEach { it.consume() }
        } else last = 0f
    } while (event.changes.any { it.pressed })
}

/** The width of one day column, for a pointer area that spans the gutter and the days. */
private fun PointerInputScope.columnPx(pan: DayPan): Float = (size.width - GUTTER.toPx()) / pan.shown

/**
 * Sideways scrolling moves through the days: a notch of a wheel by a day (a
 * week in week view), a trackpad as far as it is swiped. With ctrl or cmd the
 * wheel zooms.
 */
private suspend fun PointerInputScope.wheel(pan: DayPan, onPage: (Boolean, Boolean) -> Unit, onZoom: (Float) -> Unit): Unit =
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type != PointerEventType.Scroll) continue
            val delta = event.changes.fold(Offset.Zero) { sum, it -> sum + it.scrollDelta }
            val keys = event.keyboardModifiers
            if (keys.isCtrlPressed || keys.isMetaPressed) {
                if (delta.y != 0f) onZoom(if (delta.y < 0) 1.1f else 1 / 1.1f)
                event.changes.forEach { it.consume() }
                continue
            }
            val x = if (keys.isShiftPressed && delta.x == 0f) delta.y else delta.x
            if (x == 0f || (!keys.isShiftPressed && abs(x) < abs(delta.y))) continue
            // A wheel reports whole notches; a trackpad reports fractions.
            if (!pan.moving && abs(x) >= 1f && x == x.roundToInt().toFloat()) onPage(x > 0, false)
            else pan.wheel(-x * WHEEL_STEP.toPx() / this@wheel.columnPx(pan))
            event.changes.forEach { it.consume() }
        }
    }

/** Dragging with the middle button moves through the days, over blocks as over empty grid. */
private suspend fun PointerInputScope.middleDrag(pan: DayPan): Unit = awaitPointerEventScope {
    while (true) {
        var event = awaitPointerEvent(PointerEventPass.Initial)
        if (event.type != PointerEventType.Press || !event.buttons.isTertiaryPressed) continue
        event.changes.forEach { it.consume() }
        val column = this@middleDrag.columnPx(pan)
        pan.start()
        while (event.buttons.isTertiaryPressed) {
            event = awaitPointerEvent(PointerEventPass.Initial)
            event.changes.forEach {
                pan.drag(it.positionChange().x / column)
                it.consume()
            }
        }
        pan.release()
    }
}

/** A finger swiped sideways takes the days with it, and they settle when it lifts. */
private suspend fun PointerInputScope.swipe(pan: DayPan) {
    val speed = VelocityTracker()
    detectHorizontalDragGestures(
        onDragStart = { speed.resetTracking(); pan.start() },
        onDragEnd = { pan.release(speed.calculateVelocity().x / columnPx(pan)) },
        // A second finger, for a pinch, takes the gesture over.
        onDragCancel = { pan.release() },
    ) { change, amount ->
        change.consume()
        speed.addPosition(change.uptimeMillis, change.position)
        pan.drag(amount / columnPx(pan))
    }
}

/** A drag that on a touch screen starts with a long press, so that a swipe still scrolls. */
private suspend fun PointerInputScope.drag(
    touch: Boolean, start: (Offset) -> Unit, move: (Offset) -> Unit, end: (dropped: Boolean) -> Unit,
) {
    if (touch) {
        detectDragGesturesAfterLongPress(start, { end(true) }, { end(false) }) { change, amount ->
            change.consume(); move(amount)
        }
    } else {
        detectDragGestures(start, { end(true) }, { end(false) }) { change, amount -> change.consume(); move(amount) }
    }
}

/**
 * The hours of [days] with their blocks. [open] is when tasks may be scheduled
 * on each day (null: not shaded), [touch] picks long press to drag and swipe to
 * change days.
 */
@Composable
internal fun HourGrid(
    /** The days drawn: those shown, and [DayPan.buffer] more on each side while moving. */
    days: List<LocalDate>,
    pan: DayPan,
    items: List<CalItem>,
    now: Instant,
    zone: ZoneId,
    open: Map<LocalDate, List<TimeSpan>>?,
    hourHeight: Dp,
    scroll: ScrollState,
    touch: Boolean,
    actions: GridActions,
    modifier: Modifier = Modifier,
) {
    val act by rememberUpdatedState(actions)
    var dragging by remember { mutableStateOf<Dragging?>(null) }
    var drawing by remember { mutableStateOf<TimeSpan?>(null) }
    val timed = remember(items) { timed(items) }
    val line = MaterialTheme.colorScheme.outlineVariant
    val shade = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
    val accent = MaterialTheme.colorScheme.primary
    val today = now.atZone(zone).toLocalDate()
    val nowMinute = now.atZone(zone).toLocalTime().toSecondOfDay() / 60

    BoxWithConstraints(modifier.fillMaxWidth().pointerInput(pan) {
        wheel(pan, { forward, far -> act.page(forward, far) }, { act.zoom(it) })
    }.pointerInput(pan) { middleDrag(pan) }) {
        val density = LocalDensity.current
        val width = (maxWidth - GUTTER) / pan.shown
        val widthPx = with(density) { width.toPx() }
        val hourPx = with(density) { hourHeight.toPx() }
        val viewPx = with(density) { maxHeight.toPx() }
        fun minuteAt(y: Float) = (y / hourPx * 60).roundToInt()
        fun dp(minutes: Int) = hourHeight * (minutes / 60f)

        val swiping = if (!touch) Modifier else Modifier.pointerInput(pan) { swipe(pan) }
            .pointerInput(Unit) { pinch { act.zoom(it) } }

        Box(Modifier.fillMaxSize().then(swiping).verticalScroll(scroll)) {
            Box(Modifier.fillMaxWidth().height(hourHeight * 24)) {
                for (hour in 1..23) {
                    Text("${(hour + 11) % 12 + 1} ${if (hour < 12) "AM" else "PM"}", fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.offset(y = hourHeight * hour.toFloat() - 8.dp).padding(start = 4.dp))
                }
                PanViewport(pan, Modifier.padding(start = GUTTER).fillMaxSize()) {
                    Box(Modifier.panned(pan, days.size).fillMaxHeight()) {
                        days.forEachIndexed { column, day -> key(day) {
                            val dayStart = day.atStartOfDay(zone).toInstant()
                            Box(Modifier.offset(x = width * column).width(width).fillMaxHeight()
                                .drawBehind {
                                    // A day whose hours are not worked out yet is left unshaded.
                                    open?.get(day)?.let { spans ->
                                        // Shade what is outside the scheduling hours.
                                        var from = 0
                                        fun minute(at: Instant) =
                                            ((at.epochSecond - dayStart.epochSecond) / 60).toInt().coerceIn(0, DAY_MINUTES)
                                        for (span in spans) {
                                            val to = minute(span.start)
                                            if (to > from) drawRect(shade, Offset(0f, from / 60f * hourPx), Size(size.width, (to - from) / 60f * hourPx))
                                            from = maxOf(from, minute(span.end))
                                        }
                                        if (from < DAY_MINUTES) drawRect(shade, Offset(0f, from / 60f * hourPx), Size(size.width, (DAY_MINUTES - from) / 60f * hourPx))
                                    }
                                    for (hour in 0..24) drawLine(line, Offset(0f, hour * hourPx), Offset(size.width, hour * hourPx))
                                    drawLine(line, Offset.Zero, Offset(0f, size.height))
                                }
                                .pointerInput(day, hourPx) {
                                    detectTapGestures { act.create(drawn(day, minuteAt(it.y) / 30 * 30, minuteAt(it.y) / 30 * 30, zone)) }
                                }
                                .pointerInput(day, hourPx, touch) {
                                    var first = 0
                                    var y = 0f
                                    drag(
                                        touch,
                                        start = { y = it.y; first = minuteAt(y); drawing = drawn(day, first, first, zone) },
                                        move = { y += it.y; drawing = drawn(day, first, minuteAt(y), zone) },
                                        end = { dropped -> drawing?.takeIf { dropped }?.let { act.create(it) }; drawing = null },
                                    )
                                })
                        } }

                        days.forEachIndexed { column, day ->
                            val placed = remember(timed, day) { dayLayout(timed, day, zone) }
                            placed.forEach { piece ->
                                key(piece.item.key, day) {
                                    val slot = width / piece.columns
                                    Block(
                                        piece, zone, hourHeight, touch,
                                        faded = dragging?.item?.key == piece.item.key,
                                        draggable = act.canDrag(piece.item),
                                        modifier = Modifier.offset(x = width * column + slot * piece.column, y = dp(piece.start))
                                            .width(slot * piece.span).height(dp(piece.end - piece.start)),
                                        onOpen = { act.open(piece.item) },
                                        onPoint = { act.point(piece.item, it) },
                                        onDelete = if (act.canDelete(piece.item)) ({ act.delete(piece.item) }) else null,
                                        onMove = { total ->
                                            val across = (total.x / widthPx).roundToInt()
                                            dragging = Dragging(piece.item, moved(piece.item.span, across, minuteAt(total.y), zone))
                                        },
                                        onResize = { total -> dragging = Dragging(piece.item, resized(piece.item.span, minuteAt(total), zone)) },
                                        onEnd = { dropped ->
                                            dragging?.takeIf { dropped }?.let { act.drop(it.item, it.span) }
                                            dragging = null
                                        },
                                    )
                                }
                            }
                        }

                        // The ticks are drawn over all the blocks: inside one, a short block would
                        // squash the touch area, and the next block would cover it.
                        days.forEachIndexed { column, day ->
                            val placed = remember(timed, day) { dayLayout(timed, day, zone) }
                            placed.forEach { piece ->
                                val item = piece.item
                                if (item.task != null && !item.preview && dragging?.item?.key != item.key) key(item.key, day) {
                                    val slot = width / piece.columns
                                    val height = dp(piece.end - piece.start)
                                    // Centred on the mark's place inside the block.
                                    val x = width * column + slot * piece.column + TICK_X
                                    val y = dp(piece.start) + when {
                                        height < TINY_BLOCK -> height / 2
                                        height < SHORT_BLOCK -> TICK_Y_SHORT
                                        else -> TICK_Y
                                    }
                                    Box(Modifier.offset(x = x - TICK_TARGET / 2, y = y - TICK_TARGET / 2)) {
                                        RoundCheck(item.done, itemColour(item), "Done: ${item.title}", enabled = true,
                                            compact = true, target = TICK_TARGET) { act.tick(item) }
                                    }
                                }
                            }
                        }

                        val ghost = dragging?.span ?: drawing
                        if (ghost != null) {
                            val ghostItem = CalItem("ghost", dragging?.item?.title ?: "", ghost)
                            days.forEachIndexed { column, day ->
                                dayLayout(listOf(ghostItem), day, zone).forEach { piece ->
                                    Box(Modifier.offset(x = width * column, y = dp(piece.start))
                                        .width(width).height(dp(piece.end - piece.start)).padding(1.dp)
                                        .clip(RoundedCornerShape(6.dp)).background(accent.copy(alpha = 0.25f))
                                        .border(1.dp, accent, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp)) {
                                        Text(timeRange(ghost, zone), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    }
                                }
                            }
                        }

                        val todayColumn = days.indexOf(today)
                        if (todayColumn >= 0) {
                            Box(Modifier.offset(x = width * todayColumn - 4.dp, y = dp(nowMinute) - 4.dp)
                                .size(8.dp).clip(CircleShape).background(NOW_COLOUR))
                            Box(Modifier.offset(x = width * todayColumn, y = dp(nowMinute) - 1.dp)
                                .width(width).height(2.dp).background(NOW_COLOUR))
                        }
                    }
                }
            }
        }

        // What is scrolled out of sight, per day.
        if (!pan.moving) days.forEachIndexed { column, day ->
            val placed = remember(timed, day) { dayLayout(timed, day, zone) }
            val top = scroll.value / hourPx * 60
            val bottom = (scroll.value + viewPx) / hourPx * 60
            val above = placed.count { it.end <= top }
            val below = placed.count { it.start >= bottom }
            @Composable
            // At the right of its column: titles start at the left, and are not covered.
            fun hint(text: String, y: Dp) = Box(Modifier.offset(x = GUTTER + width * column, y = y).width(width)
                .padding(end = 2.dp), contentAlignment = Alignment.CenterEnd) {
                Text(text, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(accent).padding(horizontal = 6.dp))
            }
            if (above > 0) hint("↑ $above", 2.dp)
            if (below > 0) hint("↓ $below", maxHeight - 20.dp)
        }
    }
}

private val SHORT_BLOCK = 34.dp
/** Too low for the usual line of text: a quarter hour at the usual zoom. */
private val TINY_BLOCK = 18.dp
private val TICK_TARGET = 48.dp
/** The centre of a block's tick, from the block's own top left. */
private val TICK_X = 20.dp
private val TICK_Y = 15.dp
private val TICK_Y_SHORT = 12.dp

@Composable
private fun Block(
    piece: Placed,
    zone: ZoneId,
    hourHeight: Dp,
    touch: Boolean,
    faded: Boolean,
    draggable: Boolean,
    modifier: Modifier,
    onOpen: () -> Unit,
    onPoint: (Boolean) -> Unit,
    onDelete: (() -> Unit)?,
    onMove: (Offset) -> Unit,
    onResize: (Float) -> Unit,
    onEnd: (Boolean) -> Unit,
) {
    val item = piece.item
    val colour = itemColour(item, LocalTags.current)
    val move by rememberUpdatedState(onMove)
    val resize by rememberUpdatedState(onResize)
    val end by rememberUpdatedState(onEnd)
    val point by rememberUpdatedState(onPoint)
    var menu by remember { mutableStateOf(false) }
    val alpha = when {
        faded -> 0.1f
        item.done || item.preview -> 0.14f
        else -> 0.28f
    }
    val height = hourHeight * ((piece.end - piece.start) / 60f)
    Box(modifier.padding(horizontal = 1.dp, vertical = 0.5.dp).clip(RoundedCornerShape(6.dp))
        .background(MaterialTheme.colorScheme.surface).background(colour.copy(alpha = alpha))
        .drawBehind { drawRect(lerp(colour, Color.Black, 0.25f), size = Size(3.dp.toPx(), size.height)) }
        .pointerInput(item.key) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    when {
                        event.type == PointerEventType.Enter -> point(true)
                        event.type == PointerEventType.Exit -> point(false)
                        event.type == PointerEventType.Press && event.buttons.isSecondaryPressed -> {
                            event.changes.forEach { it.consume() }
                            menu = true
                        }
                    }
                }
            }
        }
        .clickable(onClick = onOpen)
        .then(if (!draggable) Modifier else Modifier.pointerInput(item.key, item.span, touch, hourHeight) {
            var total = Offset.Zero
            drag(touch, { total = Offset.Zero }, { total += it; move(total) }, { end(it) })
        })) {
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Details") }, onClick = { menu = false; onOpen() })
            onDelete?.let { delete -> DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; delete() }) }
        }
        val short = height < SHORT_BLOCK
        val tiny = height < TINY_BLOCK
        Column(Modifier.padding(start = 7.dp, end = 3.dp, top = if (short) 0.dp else 3.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                // A later occurrence cannot be ticked; the others' ticks are drawn by the grid.
                if (item.preview && item.task != null) {
                    RoundCheck(item.done, colour, "Done: ${item.title}", enabled = false, compact = true) {}
                } else if (item.task != null) {
                    Spacer(Modifier.size(24.dp))
                }
                Text(item.title, style = MaterialTheme.typography.labelMedium,
                    fontSize = if (tiny) 10.sp else TextUnit.Unspecified, lineHeight = if (tiny) 11.sp else 15.sp,
                    maxLines = if (short) 1 else ((height - 20.dp) / 15.dp).toInt().coerceAtLeast(1),
                    overflow = TextOverflow.Ellipsis,
                    textDecoration = if (item.done) TextDecoration.LineThrough else null)
            }
            if (!short) Text(timeRange(item.span, zone), fontSize = 10.sp, maxLines = 1,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // A locked task is marked.
        if (item.pinned && !item.done) Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(5.dp).clip(CircleShape).background(colour))
        if (draggable && !piece.after) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(if (touch) 12.dp else 7.dp)
                .pointerInput(item.key, item.span, touch, hourHeight) {
                    var total = 0f
                    drag(touch, { total = 0f }, { total += it.y; resize(total) }, { end(it) })
                })
        }
    }
}
