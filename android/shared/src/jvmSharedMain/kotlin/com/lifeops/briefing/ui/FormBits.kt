package com.lifeops.briefing.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/* Small pieces the phone's and the computer's task forms share. */

/** Tints a value the typed line filled in. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadTint(read: Boolean, content: @Composable RowScope.() -> Unit) {
    val tint = if (read) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.25f) else Color.Transparent
    FlowRow(Modifier.background(tint, MaterialTheme.shapes.medium)) { content() }
}

private val UndoIcon: ImageVector by lazy {
    materialIcon("Filled.Undo") {
        materialPath {
            moveTo(12.5f, 8f)
            curveToRelative(-2.65f, 0f, -5.05f, 0.99f, -6.9f, 2.6f)
            lineTo(2f, 7f)
            verticalLineToRelative(9f)
            horizontalLineToRelative(9f)
            lineToRelative(-3.62f, -3.62f)
            curveToRelative(1.39f, -1.16f, 3.16f, -1.88f, 5.12f, -1.88f)
            curveToRelative(3.54f, 0f, 6.55f, 2.31f, 7.6f, 5.5f)
            lineToRelative(2.37f, -0.78f)
            curveTo(21.08f, 11.03f, 17.15f, 8f, 12.5f, 8f)
            close()
        }
    }
}

/** The name field's control that stops the line being read, or starts again; null when not [shown]. */
fun asTypedToggle(shown: Boolean, asTyped: Boolean, onToggle: () -> Unit): (@Composable () -> Unit)? {
    if (!shown) return null
    return {
        IconToggleButton(checked = asTyped, onCheckedChange = { onToggle() }) {
            Icon(UndoIcon, contentDescription = "Keep as typed")
        }
    }
}

@Composable
fun CloseButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.Default.Close, contentDescription = "Close") }
}

/** "Every [n] weeks", with a step each way. */
@Composable
fun EveryStepper(every: Int, unit: String, onChange: (Int) -> Unit) {
    var typed by remember(every) { mutableStateOf("$every") }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Every", Modifier.weight(1f))
        IconButton(enabled = every > 1, onClick = { onChange(every - 1) },
            modifier = Modifier.semantics { contentDescription = "Decrease" }) {
            Text("\u2212", style = MaterialTheme.typography.titleLarge)
        }
        OutlinedTextField(typed, { text ->
            typed = text
            text.toIntOrNull()?.takeIf { it in 1..1000 }?.let(onChange)
        }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(80.dp).semantics { contentDescription = "Every" })
        IconButton(enabled = every < 1000, onClick = { onChange(every + 1) }) {
            Icon(Icons.Default.Add, contentDescription = "Increase")
        }
        Text(if (every == 1) unit else "${unit}s")
    }
}

/** How many times in those days, for a repeat counted in days; 1 is an ordinary repeat. */
@Composable
fun TimesStepper(times: Int, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Times", Modifier.weight(1f))
        IconButton(enabled = times > 1, onClick = { onChange(times - 1) },
            modifier = Modifier.semantics { contentDescription = "Fewer times" }) {
            Text("\u2212", style = MaterialTheme.typography.titleLarge)
        }
        Text("$times")
        IconButton(enabled = times < 999, onClick = { onChange(times + 1) }) {
            Icon(Icons.Default.Add, contentDescription = "More times")
        }
    }
}
