package com.lifeops.briefing.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.RoutineStatus

/** Status strip and progress share the Signboard visual language. Tapping still opens the editor. */
@Composable
fun RoutineCard(title: String, cadence: String, timesPerWindow: Int, perDays: Int,
    status: RoutineStatus?, onEdit: (() -> Unit)? = null) {
    val due = status?.due == true
    val strip = if (due) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer
    val stripInk = if (due) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
            .then(if (onEdit != null) Modifier.clickable(onClickLabel = "Edit routine", onClick = onEdit) else Modifier),
        shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column {
            Surface(color = strip, contentColor = stripInk) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (status == null) "Loading" else if (due) "Due" else "On track", style = MaterialTheme.typography.labelLarge)
                    Text(cadence, style = MaterialTheme.typography.labelMedium)
                }
            }
            Column(Modifier.padding(14.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.height(10.dp))
                val progress = when (status) {
                    is RoutineStatus.Window -> status.timesThisWindow.toFloat() / timesPerWindow.coerceAtLeast(1)
                    is RoutineStatus.SinceLast -> (status.daysSinceLast ?: 0).toFloat() / perDays.coerceAtLeast(1)
                    null -> null
                }
                progress?.let {
                    LinearProgressIndicator(progress = { it.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(8.dp),
                        color = MaterialTheme.colorScheme.onSurface, trackColor = MaterialTheme.colorScheme.outlineVariant,
                        gapSize = 0.dp, drawStopIndicator = {})
                    Spacer(Modifier.height(8.dp))
                }
                Text(when (status) {
                    is RoutineStatus.Window -> "${status.timesThisWindow} of $timesPerWindow in this period"
                    is RoutineStatus.SinceLast -> status.daysSinceLast?.let { "Last done $it days ago" } ?: "Not logged yet"
                    null -> "Checking history"
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (onEdit != null) Text("Edit routine", style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
