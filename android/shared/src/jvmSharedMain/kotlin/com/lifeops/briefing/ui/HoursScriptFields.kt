package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.scheduling.EXAMPLE_HOURS_SCRIPT
import com.lifeops.briefing.scheduling.HourSet
import com.lifeops.briefing.scheduling.HoursPreview
import com.lifeops.briefing.scheduling.MAX_SCRIPT_LENGTH
import com.lifeops.briefing.scheduling.hoursPreview
import com.lifeops.briefing.scheduling.rangesText
import com.lifeops.briefing.scheduling.scriptChange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A set's script, saved with its button, and what it gives over the next weeks. */
@Composable
internal fun ScriptFields(
    set: HourSet,
    daysOff: Set<LocalDate>,
    today: LocalDate,
    onChange: (Map<String, String>) -> Unit,
) {
    val stored = set.script.orEmpty()
    var open by remember(set.id) { mutableStateOf(false) }
    var text by remember(set.id, stored) { mutableStateOf(stored) }
    // Off the UI thread, since a script may run until it is stopped.
    val preview by produceState<HoursPreview?>(null, set, daysOff, today, text, open) {
        if (!open && text.isBlank()) {
            value = null
            return@produceState
        }
        delay(300)
        value = withContext(Dispatchers.Default) { hoursPreview(set.copy(script = text), daysOff, today) }
    }
    Column {
        TextButton(onClick = { open = !open }) { Text(if (stored.isEmpty()) "Script" else "Script (on)") }
        preview?.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (!open) return@Column
        OutlinedTextField(
            text, { text = it.take(MAX_SCRIPT_LENGTH) },
            placeholder = { Text("function hours(day)") },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            minLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )
        Row {
            if (text != stored) TextButton(onClick = { onChange(scriptChange(set.id, text)) }) { Text("Save") }
            if (text.isBlank()) TextButton(onClick = { text = EXAMPLE_HOURS_SCRIPT }) { Text("Example") }
            if (stored.isNotEmpty()) {
                TextButton(onClick = { text = ""; onChange(scriptChange(set.id, "")) }) { Text("Remove") }
            }
        }
        preview?.let { shown ->
            // Every week of a weekday that ever has hours, so a skipped one reads "Off".
            val weekdays = shown.days.filter { it.ranges.isNotEmpty() }.mapTo(mutableSetOf()) { it.date.dayOfWeek }
            shown.days.filter { it.date.dayOfWeek in weekdays }.forEach { day ->
                Row {
                    Text(day.date.format(DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)), Modifier.width(96.dp))
                    Text(rangesText(day.ranges).ifEmpty { "Off" })
                }
            }
        }
    }
}
