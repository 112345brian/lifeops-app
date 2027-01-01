package com.lifeops.desktop

import com.lifeops.briefing.ui.HourChips
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.namesSets
import com.lifeops.briefing.sync.RoutineEdit
import com.lifeops.briefing.ui.ClockButton
import com.lifeops.briefing.ui.DatePick
import java.time.LocalDate
import java.time.LocalTime

/** One routine's window and start date, changed here and applied on the phone. */
@Composable
internal fun RoutineWindowRow(
    title: String, sets: HourSets, window: String, notBefore: String, onOpen: (() -> Unit)? = null,
    onSave: (String, String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var typedWindow by remember(window, editing) { mutableStateOf(window) }
    var typedStart by remember(notBefore, editing) { mutableStateOf(notBefore) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, if (onOpen == null) Modifier else Modifier.clickable(onClickLabel = "Edit $title", onClick = onOpen),
                    style = MaterialTheme.typography.titleSmall)
                // Sets that are all gone restrict nothing.
                val shown = if (namesSets(window)) sets.picked(window).joinToString(", ") { it.name } else window
                Text(listOf(shown.ifBlank { "Any time" }, notBefore.replace('T', ' ')).filter { it.isNotBlank() }
                    .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { editing = !editing }) { Text(if (editing) "Cancel" else "Edit") }
        }
        if (editing) {
            HourChips(sets, typedWindow, { typedWindow = it }, hasDefault = false)
            Row(verticalAlignment = Alignment.CenterVertically) {
                val start = RoutineGate.parseTime(typedStart)
                Text("Not before")
                DatePick(start?.toLocalDate()?.toString() ?: "Pick a date", start?.toLocalDate() ?: LocalDate.now()) {
                    typedStart = stamp(it, start?.toLocalTime() ?: LocalTime.MIDNIGHT)
                }
                if (start != null) {
                    ClockButton(start.toLocalTime()) { typedStart = stamp(start.toLocalDate(), it) }
                    TextButton(onClick = { typedStart = "" }) { Text("Clear") }
                }
            }
            TextButton(onClick = {
                onSave(typedWindow, typedStart)
                editing = false
            }) { Text("Save") }
        }
    }
}

/** The form a typed start date had. */
private fun stamp(date: LocalDate, time: LocalTime) = "$date $time"
