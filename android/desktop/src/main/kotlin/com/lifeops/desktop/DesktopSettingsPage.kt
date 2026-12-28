package com.lifeops.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.FlowSavvyClient
import com.lifeops.briefing.ai.safeAiAddress
import com.lifeops.briefing.scheduling.daysOffChanges
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.ui.AvailabilityEditor
import com.lifeops.briefing.ui.HourSetsEditor
import com.lifeops.briefing.ui.WorkHoursEditor
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(20.dp))
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
}

/** The phone's Settings, for what this computer holds. */
@Composable
internal fun SettingsPage(
    config: DesktopConfig, syncKey: String, onNewKey: () -> Unit, onSave: (DesktopConfig) -> Unit,
    shared: TaskList, onHours: (Map<String, String>) -> Unit,
) {
    Column(Modifier.verticalScroll(rememberScrollState()).widthIn(max = 560.dp)) {
        Section("Connections")
        if (syncKey.isNotEmpty()) PhoneRow(syncKey, onNewKey)
        FlowSavvyRows(config, onSave)
        Spacer(Modifier.height(16.dp))
        AiSettingsBlock(config.ai) { onSave(config.copy(ai = it)) }

        Section("Hours")
        val hours = config.workHours.including(shared.hourSets)
        AvailabilityEditor(shared.hourSets, LocalDate.now(), onHours) { pick -> DayOffField("Date", pick) }
        WorkHoursEditor(hours, LocalDate.now(), { changed ->
            onHours(daysOffChanges(hours.daysOff, changed.daysOff))
            onSave(config.copy(hoursPerDay = changed.perDay.toHours().toInt(),
                hoursByDay = changed.copy(daysOff = emptySet()).encode()))
        }) { pick -> DayOffField(onPick = pick) }
        HourSetsEditor(shared.hourSets, shared.tasks.mapNotNull { it.listName }.distinct().sorted(), LocalDate.now(),
            onHours) { pick -> DayOffField("Date", pick) }
    }
}

@Composable
private fun PhoneRow(syncKey: String, onNewKey: () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    var copyFailed by remember { mutableStateOf(false) }
    var replacing by remember(syncKey) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Phone", Modifier.weight(1f), fontWeight = FontWeight.Bold)
        TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide key" else "Show key") }
        TextButton(onClick = { copyFailed = !copySecret(syncKey) }) { Text(if (copyFailed) "Copy failed" else "Copy key") }
        TextButton(onClick = {
            if (replacing) onNewKey()
            replacing = !replacing
        }) { Text(if (replacing) "Revoke old key?" else "New key") }
    }
    if (shown) SelectionContainer { Text(syncKey, style = MaterialTheme.typography.bodyLarge) }
}

@Composable
private fun FlowSavvyRows(config: DesktopConfig, onSave: (DesktopConfig) -> Unit) {
    if (config.canReachFlowSavvy) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("FlowSavvy", Modifier.weight(1f), fontWeight = FontWeight.Bold)
            Text("Connected", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { onSave(config.copy(flowSavvyToken = "")) }) { Text("Disconnect") }
        }
        return
    }
    var token by remember { mutableStateOf("") }
    var address by remember { mutableStateOf(config.flowSavvyUrl) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Text("FlowSavvy", fontWeight = FontWeight.Bold)
    OutlinedTextField(token, { token = it }, label = { Text("Token") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(address, { address = it }, label = { Text("Address") }, singleLine = true,
        modifier = Modifier.fillMaxWidth())
    result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    Spacer(Modifier.height(8.dp))
    Button(enabled = token.isNotBlank() && address.isNotBlank() && !busy, onClick = {
        // The token travels in this address, so nothing but https is used.
        val typed = address.trim()
        val url = safeAiAddress(if ("://" in typed) typed else "https://$typed")
        if (url == null) {
            result = "Address must start with https://"
            return@Button
        }
        busy = true
        result = "Checking"
        scope.launch {
            result = try {
                withContext(Dispatchers.IO) {
                    FlowSavvyClient(url, token.trim()).listItems(mapOf("itemType" to "task", "completed" to false))
                }
                onSave(config.copy(flowSavvyUrl = url, flowSavvyToken = token.trim()))
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "FlowSavvy did not answer"
            }
            busy = false
        }
    }) { Text("Connect") }
}
