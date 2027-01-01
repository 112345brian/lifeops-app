package com.lifeops.briefing.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

/** The furthest a row ever moves, and how far it has to for letting go to act. */
internal val SWIPE_LIMIT = 128.dp
internal val SWIPE_TRIGGER = 64.dp

/** Where a row sits when the finger has travelled [raw]: with it at first, then
 * less and less, and never as far as [limit]. */
internal fun resisted(raw: Float, limit: Float): Float = limit * raw / (abs(raw) + limit)

/**
 * Gmail-style swipe: right for done, left for skipped. The row resists, springs
 * back and the caller redraws it from data, offering undo. Screen readers get the
 * same two actions by name. [shape] is the content's, so what shows behind it has
 * the same corners. With neither action the content is shown as it is.
 */
@Composable
fun SwipeRow(
    modifier: Modifier = Modifier,
    onDone: (() -> Unit)? = null,
    onSkip: (() -> Unit)? = null,
    shape: Shape = RectangleShape,
    content: @Composable () -> Unit,
) {
    if (onDone == null && onSkip == null) {
        Box(modifier) { content() }
        return
    }
    val done by rememberUpdatedState(onDone)
    val skip by rememberUpdatedState(onSkip)
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val limit = with(LocalDensity.current) { SWIPE_LIMIT.toPx() }
    val trigger = with(LocalDensity.current) { SWIPE_TRIGGER.toPx() }
    /** The finger's travel, not the row's. */
    var raw by remember { mutableFloatStateOf(0f) }
    fun offset() = resisted(raw, limit)

    val drag = rememberDraggableState { delta ->
        val was = abs(offset()) >= trigger
        raw = (raw + delta).coerceIn(
            if (skip == null) 0f else Float.NEGATIVE_INFINITY,
            if (done == null) 0f else Float.POSITIVE_INFINITY,
        )
        // A tick as the swipe passes the point where letting go will act.
        if (!was && abs(offset()) >= trigger) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
    }
    Box(
        modifier
            .semantics {
                customActions = listOfNotNull(
                    onDone?.let { CustomAccessibilityAction("Done") { it(); true } },
                    onSkip?.let { CustomAccessibilityAction("Skip") { it(); true } },
                )
            }
            .draggable(drag, Orientation.Horizontal, onDragStopped = {
                val at = offset()
                val action = when {
                    at >= trigger -> done
                    at <= -trigger -> skip
                    else -> null
                }
                scope.launch {
                    // Back first: the action can reorder the list under the row.
                    Animatable(raw).animateTo(0f) { raw = value }
                    action?.invoke()
                }
            }),
    ) {
        // Nothing behind a row at rest, or it peeks out at the card corners.
        if (raw != 0f) {
            val toDone = raw > 0
            Row(
                Modifier.matchParentSize()
                    .clip(shape)
                    .background(if (toDone) Color(0xFF1E6B45) else MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (toDone) Arrangement.Start else Arrangement.End,
            ) {
                Text(if (toDone) "✓ Done" else "Skip",
                    color = if (toDone) Color.White else MaterialTheme.colorScheme.onSecondaryContainer,
                    fontWeight = FontWeight.ExtraBold)
            }
        }
        Box(Modifier.graphicsLayer { translationX = offset() }, propagateMinConstraints = true) { content() }
    }
}
