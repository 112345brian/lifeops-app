package com.lifeops.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.data.Recurrence
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** The rest of what the add and edit forms save. Null leaves a field as it is. */
data class TaskExtras(
    val hours: String? = null,
    val wholeBlock: Boolean? = null,
    val minimumBlockMillis: Long? = null,
    val dropIfMissed: Boolean? = null,
    /** A repeat rule; blank for none. */
    val repeat: String? = null,
    val details: TaskDetails? = null,
)

/** [picked] for a task due at [deadline], keeping how early the [old] rule opened each one. */
internal fun repeatFor(picked: String, old: String?, deadline: Long?, zone: ZoneId): String? {
    if (picked.isBlank()) return null
    val rule = requireNotNull(Recurrence.parse(picked)) { "Unreadable repeat" }
    val day = deadline?.let { Instant.ofEpochMilli(it).atZone(zone).dayOfMonth }
    return rule.copy(
        dayOfMonth = if (rule.unit == Recurrence.Unit.MONTH) day ?: rule.dayOfMonth else null,
        leadMinutes = rule.leadMinutes ?: Recurrence.parse(old)?.leadMinutes,
    ).toJson()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> ChipChoice(label: String?, options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    Column {
        label?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, text) ->
                FilterChip(selected = selected == value, onClick = { onPick(value) }, label = { Text(text) })
            }
        }
    }
}

/** The same repeat choices as the phone's form. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RepeatFields(repeat: Recurrence?, hasDeadline: Boolean, onPick: (Recurrence?) -> Unit) {
    val units = listOf(
        null to "Once", (Recurrence.Unit.DAY to false) to "Daily", (Recurrence.Unit.DAY to true) to "Weekdays",
        (Recurrence.Unit.WEEK to false) to "Weekly", (Recurrence.Unit.MONTH to false) to "Monthly",
        (Recurrence.Unit.YEAR to false) to "Yearly",
    )
    ChipChoice("Repeat", units, repeat?.let { it.unit to it.weekdays }) { picked ->
        onPick(picked?.let { (unit, weekdays) -> Recurrence(1, unit, afterDone = repeat?.afterDone == true, weekdays = weekdays) })
    }
    val rule = repeat ?: return
    if (!rule.weekdays) {
        ChipChoice(null, listOf(1, 2, 3, 4, 6).map { it to if (it == 1) "Every" else "Every $it" }, rule.every) {
            onPick(rule.copy(every = it))
        }
    }
    if (rule.unit == Recurrence.Unit.WEEK) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DayOfWeek.values().forEach { day ->
                FilterChip(selected = day in rule.days, label = { Text(day.getDisplayName(TextStyle.SHORT, Locale.US)) },
                    onClick = { onPick(rule.copy(days = if (day in rule.days) rule.days - day else rule.days + day)) })
            }
        }
    }
    // Without a deadline there is no schedule to keep.
    if (hasDeadline) {
        ChipChoice(null, listOf(false to "On schedule", true to "After done"), rule.afterDone) { onPick(rule.copy(afterDone = it)) }
    }
}
