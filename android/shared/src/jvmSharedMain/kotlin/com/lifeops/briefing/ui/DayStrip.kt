package com.lifeops.briefing.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.scheduling.DAY_MINUTES
import com.lifeops.briefing.scheduling.DailyHours
import com.lifeops.briefing.scheduling.dragged
import com.lifeops.briefing.scheduling.fromMinute
import com.lifeops.briefing.scheduling.grabAt
import com.lifeops.briefing.scheduling.touched
import com.lifeops.briefing.scheduling.untilMinute

/** How near an edge a drag has to begin to take hold of it. */
private val EDGE_REACH = 12.dp

/**
 * One day from midnight to midnight, its hours filled. A finger or the mouse
 * drawn along it adds hours, or moves the edge it began on. Only a sideways drag
 * is taken, so that a swipe up or down still scrolls the page. Everything done
 * here can also be done with the buttons beside it.
 *
 * [carried] is how far into this day the day before's hours run. [onDragging]
 * hears the range being made, and null when the drag is over.
 */
@Composable
internal fun DayStrip(
    ranges: List<DailyHours>,
    carried: Int,
    tag: String,
    description: String,
    onDragging: (DailyHours?) -> Unit,
    onChange: (List<DailyHours>) -> Unit,
) {
    var preview by remember { mutableStateOf<List<DailyHours>?>(null) }
    val latest by rememberUpdatedState(ranges)
    val changed by rememberUpdatedState(onChange)
    val dragging by rememberUpdatedState(onDragging)
    val colors = MaterialTheme.colorScheme
    Column {
        Canvas(
            Modifier.fillMaxWidth().height(48.dp)
                .testTag(tag)
                .semantics { contentDescription = description }
                .pointerHoverIcon(PointerIcon.Crosshair)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                        val perPx = DAY_MINUTES.toFloat() / size.width
                        val before = latest
                        // From where the finger went down, not from where it had moved enough to count.
                        val grab = grabAt(before, down.position.x * perPx, EDGE_REACH.toPx() * perPx)
                        var result = before
                        fun move(x: Float) {
                            result = dragged(before, grab, x * perPx)
                            preview = result
                            dragging(touched(result, grab))
                        }
                        val first = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                            ?: return@awaitEachGesture
                        move(first.position.x)
                        val finished = horizontalDrag(first.id) {
                            move(it.position.x)
                            it.consume()
                        }
                        preview = null
                        dragging(null)
                        if (finished && result != before.sortedBy { it.start }) changed(result)
                    }
                },
        ) {
            val perMinute = size.width / DAY_MINUTES
            val corner = CornerRadius(4.dp.toPx())
            drawRoundRect(colors.surfaceVariant, cornerRadius = corner)
            for (hour in 3 until 24 step 3) {
                val x = hour * 60 * perMinute
                drawLine(colors.outline.copy(alpha = 0.4f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            }
            fun block(from: Int, until: Int, alpha: Float) = drawRoundRect(
                colors.primary.copy(alpha = alpha), Offset(from * perMinute, 0f),
                Size((until - from) * perMinute, size.height), corner,
            )
            if (carried > 0) block(0, carried, 0.4f)
            (preview ?: ranges).forEach { range ->
                val until = minOf(range.untilMinute, DAY_MINUTES)
                block(range.fromMinute, until, 1f)
                // A grip inside each edge that can be dragged.
                val inset = 4.dp.toPx()
                if ((until - range.fromMinute) * perMinute > inset * 4) {
                    val edges = listOfNotNull(
                        range.fromMinute * perMinute + inset,
                        if (range.untilMinute <= DAY_MINUTES) until * perMinute - inset else null,
                    )
                    edges.forEach {
                        drawLine(colors.onPrimary, Offset(it, size.height * 0.3f), Offset(it, size.height * 0.7f), 2.dp.toPx())
                    }
                }
            }
        }
        // Where the quarters of the day fall. The strip's own description says its hours.
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
            listOf("12 AM", "6 AM", "12 PM", "6 PM").forEach {
                Text(it, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
        }
    }
}
