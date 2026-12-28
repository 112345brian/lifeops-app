package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.availability.WeeklyWindows
import com.lifeops.briefing.availability.Window
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.namesSets
import com.lifeops.briefing.sync.RoutineEdit
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale
import org.json.JSONObject

/** The routine's weekly window and start date, kept in its constraints. A rule
 * with several windows is typed in the advanced view and left alone here. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AvailabilityFields(constraintsJson: String, sets: HourSets, onChange: (String) -> Unit) {
    val json = if (constraintsJson.isBlank()) {
        JSONObject()
    } else {
        runCatching { JSONObject(constraintsJson) }.getOrNull() ?: return
    }
    fun write(key: String, value: String?) {
        val next = JSONObject(json.toString())
        if (value == null) next.remove(key) else next.put(key, value)
        // So that an older change made on the computer does not replace this one.
        next.put(RoutineEdit.EDITED_AT, System.currentTimeMillis())
        onChange(next.toString())
    }
    val text = json.optString(RoutineGate.WINDOW)
    val windows = WeeklyWindows.read(text)?.windows.orEmpty()
    val window = windows.singleOrNull()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Window", style = MaterialTheme.typography.labelLarge)
        // Picked scheduling hours are the window; days and times are for when none is.
        val picked = if (namesSets(text)) sets.picked(text).map { it.id } else emptyList()
        if (sets.pools.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                sets.pools.forEach { set ->
                    FilterChip(
                        selected = set.id in picked,
                        onClick = { write(RoutineGate.WINDOW, sets.toggled(text, set.id).ifEmpty { null }) },
                        label = { Text(set.name) },
                    )
                }
            }
        }
        if (picked.isNotEmpty()) {
            // Nothing more to say.
        } else if (windows.size > 1) {
            Text(text, style = MaterialTheme.typography.bodySmall)
        } else {
            fun save(next: Window) =
                write(RoutineGate.WINDOW, if (next.days.isEmpty()) null else WeeklyWindows(listOf(next)).text())
            val from = window?.from ?: LocalTime.of(18, 0)
            val to = window?.to ?: LocalTime.of(7, 0)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DayOfWeek.values().forEach { day ->
                    val on = window?.days?.contains(day) == true
                    FilterChip(
                        selected = on,
                        onClick = {
                            val days = window?.days.orEmpty()
                            save(Window(if (on) days - day else days + day, from, to))
                        },
                        label = { Text(day.getDisplayName(TextStyle.SHORT, Locale.US)) },
                    )
                }
            }
            if (window != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TimeButton(window.from) { save(window.copy(from = it)) }
                    Text("to")
                    TimeButton(window.to) { save(window.copy(to = it)) }
                }
            }
        }
        val notBefore = RoutineGate.parseTime(json.optString(RoutineGate.NOT_BEFORE))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DateButton(notBefore?.toLocalDate(), "Not before") {
                write(RoutineGate.NOT_BEFORE, it.atTime(notBefore?.toLocalTime() ?: LocalTime.MIDNIGHT).toString())
            }
            if (notBefore != null) {
                TimeButton(notBefore.toLocalTime()) {
                    write(RoutineGate.NOT_BEFORE, notBefore.toLocalDate().atTime(it).toString())
                }
                TextButton(onClick = { write(RoutineGate.NOT_BEFORE, null) }) { Text("Clear") }
            }
        }
    }
}
