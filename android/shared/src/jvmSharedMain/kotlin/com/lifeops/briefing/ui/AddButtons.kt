package com.lifeops.briefing.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Starts listening for a voice command; null where there is no voice, as on the computer. */
val LocalVoiceCommand = staticCompositionLocalOf<(() -> Unit)?> { null }

/** The click of every add control: a tap adds, and holding it starts a voice command. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.addClickable(onAdd: () -> Unit): Modifier {
    val voice = LocalVoiceCommand.current
    val haptics = LocalHapticFeedback.current
    return combinedClickable(
        role = Role.Button,
        onLongClickLabel = voice?.let { "Voice command" },
        onLongClick = voice?.let { listen ->
            {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                listen()
            }
        },
        // Felt once, above, however the long press was asked for.
        hapticFeedbackEnabled = false,
        onClick = onAdd,
    )
}

/** The round add button. Material's own takes no long press. */
@Composable
fun AddFab(label: String, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = FloatingActionButtonDefaults.shape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shadowElevation = 6.dp,
    ) {
        Box(Modifier.size(56.dp).addClickable(onAdd), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Add, contentDescription = label)
        }
    }
}
