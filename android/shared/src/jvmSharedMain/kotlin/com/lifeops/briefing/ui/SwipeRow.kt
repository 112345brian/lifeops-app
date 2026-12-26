package com.lifeops.briefing.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Gmail-style swipe: right for done, left for skipped. The row springs back and
 * the caller redraws it from data, offering undo. Screen readers get the same
 * two actions by name. With neither action the content is shown as it is.
 */
@Composable
fun SwipeRow(
    modifier: Modifier = Modifier,
    onDone: (() -> Unit)? = null,
    onSkip: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (onDone == null && onSkip == null) {
        androidx.compose.foundation.layout.Box(modifier) { content() }
        return
    }
    val state = rememberSwipeToDismissBoxState()
    val done by rememberUpdatedState(onDone)
    val skip by rememberUpdatedState(onSkip)
    // Spring back before acting: the action can reorder the list, and a row
    // moved while still dismissed would stay stuck, or fire again.
    LaunchedEffect(state) {
        snapshotFlow { state.settledValue }.collect { value ->
            if (value == SwipeToDismissBoxValue.Settled) return@collect
            state.snapTo(SwipeToDismissBoxValue.Settled)
            if (value == SwipeToDismissBoxValue.StartToEnd) done?.invoke() else skip?.invoke()
        }
    }
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = onDone != null,
        enableDismissFromEndToStart = onSkip != null,
        modifier = modifier.semantics {
            customActions = listOfNotNull(
                onDone?.let { CustomAccessibilityAction("Done") { it(); true } },
                onSkip?.let { CustomAccessibilityAction("Skip") { it(); true } },
            )
        },
        backgroundContent = {
            // Nothing behind a row at rest, or it peeks out at the card corners.
            if (state.dismissDirection == SwipeToDismissBoxValue.Settled) return@SwipeToDismissBox
            val toDone = state.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            Row(
                Modifier.fillMaxSize()
                    .background(if (toDone) Color(0xFF1E6B45) else MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (toDone) Arrangement.Start else Arrangement.End,
            ) {
                Text(if (toDone) "✓ Done" else "Skip", color = Color.White, fontWeight = FontWeight.ExtraBold)
            }
        },
    ) { content() }
}
