package com.lifeops.briefing.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.CalendarWatch
import com.lifeops.briefing.FirstRun
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.data.PhoneCalendar
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

/** Asked once on a new install. [onDone] after Start or Skip. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hours by rememberSaveable { mutableStateOf(3) }
    // Bit n is the weekday n + 1; all seven to start with.
    var days by rememberSaveable { mutableStateOf(0b1111111) }
    var calendar by remember { mutableStateOf(PhoneCalendar.hasPermission(context) && PhoneCalendar.isOn(context)) }
    var saving by remember { mutableStateOf(false) }
    fun allowed() {
        calendar = true
        PhoneCalendar.setOn(context, true)
        CalendarWatch.sync(context)
        LifeOpsComputeWorker.enqueueOnce(context)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) allowed() }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Set up", style = MaterialTheme.typography.headlineLarge)
            Text("Hours a day", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedButton({ hours-- }, Modifier.semantics { contentDescription = "Fewer hours" }, enabled = hours > 1) { Text("−") }
                Text("$hours h", style = MaterialTheme.typography.titleLarge)
                OutlinedButton({ hours++ }, Modifier.semantics { contentDescription = "More hours" }, enabled = hours < 16) { Text("+") }
            }
            Text("Days", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DayOfWeek.entries.forEach { day ->
                    val bit = 1 shl day.ordinal
                    FilterChip(selected = days and bit != 0, onClick = { days = days xor bit },
                        label = { Text(day.getDisplayName(TextStyle.SHORT, Locale.US)) })
                }
            }
            Text("Calendar", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(
                onClick = { if (PhoneCalendar.hasPermission(context)) allowed() else ask.launch(Manifest.permission.READ_CALENDAR) },
                enabled = !calendar,
            ) { Text(if (calendar) "Allowed" else "Allow access") }
            Button(
                onClick = {
                    saving = true
                    scope.launch {
                        FirstRun.save(context, hours, DayOfWeek.entries.filter { days and (1 shl it.ordinal) != 0 }.toSet())
                        onDone()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = days != 0 && !saving,
            ) { Text("Start") }
            TextButton({ FirstRun.done(context); onDone() }, Modifier.fillMaxWidth()) { Text("Skip") }
        }
    }
}
