package com.lifeops.briefing.ui

import android.Manifest
import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.LaunchedEffect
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
import com.lifeops.briefing.Pick
import com.lifeops.briefing.SetupAnswers
import com.lifeops.briefing.data.PhoneCalendar
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * What the app is for, then only what those picks need. Asked once on a new
 * install, and again from Settings ([rerun]). [onDone] when finished or left.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupScreen(rerun: Boolean = false, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var before by remember { mutableStateOf<SetupAnswers?>(null) }
    // Bit n is Pick n, and weekday n + 1.
    var picked by rememberSaveable { mutableStateOf(-1) }
    var hours by rememberSaveable { mutableStateOf(3) }
    var days by rememberSaveable { mutableStateOf(0b1111111) }
    var second by rememberSaveable { mutableStateOf(false) }
    var ynab by rememberSaveable { mutableStateOf(false) }
    var categories by rememberSaveable { mutableStateOf(false) }
    var calendar by remember { mutableStateOf(PhoneCalendar.hasPermission(context) && PhoneCalendar.isOn(context)) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val now = FirstRun.current(context)
        // Not again after a rotation, which would undo the taps.
        if (picked < 0) {
            picked = now.picks.sumOf { 1 shl it.ordinal }
            hours = now.hours
            days = now.days.sumOf { 1 shl it.ordinal }
        }
        before = now
    }
    val from = before ?: return
    val picks = Pick.entries.filter { picked and (1 shl it.ordinal) != 0 }.toSet()
    val tasks = Pick.TASKS in picks
    val money = Pick.MONEY in picks
    fun allowed() {
        calendar = true
        PhoneCalendar.setOn(context, true)
        CalendarWatch.sync(context)
        LifeOpsComputeWorker.enqueueOnce(context)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) allowed() }
    fun finish() {
        saving = true
        scope.launch {
            val chosen = DayOfWeek.entries.filter { days and (1 shl it.ordinal) != 0 }.toSet()
            FirstRun.save(context, from, SetupAnswers(picks, hours, chosen))
            onDone()
        }
    }
    fun leave() {
        FirstRun.done(context)
        onDone()
    }
    if (second) BackHandler { if (categories) categories = false else if (ynab) ynab = false else second = false }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (ynab) {
                TextButton({ if (categories) categories = false else ynab = false }) { Text("‹ Back") }
                if (categories) CategoriesPage(context) else YnabPage(context) { categories = true }
            } else if (!second) {
                Text("What will you use?", style = MaterialTheme.typography.headlineLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pick.entries.forEach { pick ->
                        FilterChip(
                            selected = pick in picks,
                            onClick = { picked = picked xor (1 shl pick.ordinal) },
                            label = { Text(pick.label) },
                            // Money in use is dropped by disconnecting it, not by a tick here.
                            enabled = !(pick == Pick.MONEY && FirstRun.moneyConnected(context)),
                        )
                    }
                }
                Button({ if (tasks || money) second = true else finish() }, Modifier.fillMaxWidth(), enabled = !saving) {
                    Text(if (tasks || money) "Next" else "Start")
                }
                TextButton(::leave, Modifier.fillMaxWidth()) { Text(if (rerun) "Cancel" else "Skip") }
            } else {
                Text("Set up", style = MaterialTheme.typography.headlineLarge)
                if (tasks) {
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
                }
                if (money) {
                    Text("Money", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton({ ynab = true }) {
                        Text(if (FirstRun.moneyConnected(context)) "YNAB connected" else "Connect YNAB")
                    }
                }
                Button(::finish, Modifier.fillMaxWidth(), enabled = !saving && (!tasks || days != 0)) { Text("Start") }
                TextButton({ second = false }, Modifier.fillMaxWidth()) { Text("Back") }
            }
        }
    }
}
