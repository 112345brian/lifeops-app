package com.lifeops.briefing.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Rows that belong together, on one surface with a small label. */
@Composable
internal fun Group(label: String = "", content: @Composable ColumnScope.() -> Unit) {
    if (label.isNotEmpty()) {
        Text(
            label,
            Modifier.padding(start = 28.dp, top = 20.dp, bottom = 6.dp).semantics { heading() },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = if (label.isEmpty()) 8.dp else 0.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(vertical = 4.dp), content = content)
    }
}

private val ROW = Modifier.fillMaxWidth().heightIn(min = 52.dp)

@Composable
private fun Titled(title: String, detail: String, modifier: Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
        if (detail.isNotEmpty()) {
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A row that opens something: its value on the right, then an arrow. */
@Composable
internal fun NavRow(title: String, value: String, detail: String = "", onClick: () -> Unit) {
    Row(ROW.clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Titled(title, detail, Modifier.weight(1f))
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A setting that is on or off; [granted] ticks the Android permission behind it. */
@Composable
internal fun ToggleRow(title: String, on: Boolean, detail: String = "", granted: Boolean = false, set: (Boolean) -> Unit) {
    Row(
        ROW.toggleable(value = on, role = Role.Switch, onValueChange = set).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Titled(title, detail, Modifier.weight(1f))
        if (granted) GrantedMark(Modifier.padding(end = 12.dp))
        Switch(checked = on, onCheckedChange = null)
    }
}

@Composable
internal fun <T> ChoiceRow(title: String, choices: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Titled(title, "", Modifier)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { (value, name) ->
                FilterChip(selected = selected == value, onClick = { onPick(value) }, label = { Text(name) })
            }
        }
    }
}

/** For what cannot be taken back without setting it up again. */
@Composable
internal fun ConfirmDialog(title: String, detail: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(detail) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
