package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.sync.RoutineEdit
import java.time.LocalTime
import org.json.JSONObject

/** The routine's scheduling hours and start date, kept in its constraints. */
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

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Window", style = MaterialTheme.typography.labelLarge)
        HourChips(sets, json.optString(RoutineGate.WINDOW), { write(RoutineGate.WINDOW, it.ifEmpty { null }) },
            hasDefault = false)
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
