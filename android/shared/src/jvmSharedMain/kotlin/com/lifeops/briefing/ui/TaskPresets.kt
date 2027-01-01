package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.durationWords

/* The choices a task form offers, the same on the phone and the computer. */

/** A repeat picked by name, as (unit, weekdays only); null does not repeat. */
val REPEAT_PRESETS: List<Pair<Pair<Recurrence.Unit, Boolean>?, String>> = listOf(
    null to "Does not repeat", (Recurrence.Unit.DAY to false) to "Daily", (Recurrence.Unit.DAY to true) to "Weekdays",
    (Recurrence.Unit.WEEK to false) to "Weekly", (Recurrence.Unit.MONTH to false) to "Monthly",
    (Recurrence.Unit.YEAR to false) to "Yearly",
)

/** Lengths offered for a task, in minutes. */
val DURATION_PRESETS = listOf(15L, 30L, 45L, 60L, 90L, 120L, 180L)

/** Lengths offered for the shortest block, in minutes. */
val BLOCK_PRESETS = listOf(15L, 30L, 60L)

private const val MAX_MINUTES = 525_600L

/** Typed hours and minutes as minutes, a blank one counting as none; null for
 * anything but a whole length from a minute to a year. */
fun typedMinutes(hours: String, minutes: String): Long? {
    fun number(text: String) = text.trim().ifEmpty { "0" }.toLongOrNull()?.takeIf { it in 0..MAX_MINUTES }
    val total = (number(hours) ?: return null) * 60 + (number(minutes) ?: return null)
    return total.takeIf { it in 1..MAX_MINUTES }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DurationDialog(minutes: Long, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    var h by remember { mutableStateOf("${minutes / 60}") }
    var m by remember { mutableStateOf("${minutes % 60}") }
    val total = typedMinutes(h, m)
    val number = KeyboardOptions(keyboardType = KeyboardType.Number)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Duration") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(h, { h = it }, label = { Text("h") }, singleLine = true,
                        keyboardOptions = number, modifier = Modifier.weight(1f))
                    OutlinedTextField(m, { m = it }, label = { Text("m") }, singleLine = true,
                        keyboardOptions = number, modifier = Modifier.weight(1f))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DURATION_PRESETS.forEach {
                        FilterChip(selected = it == total, onClick = { onPick(it) }, label = { Text(durationWords(it * 60_000)) })
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = total != null, onClick = { onPick(total!!) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
