package com.lifeops.desktop

import com.lifeops.briefing.ui.AboutMeSettings
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.sync.isEncryptedSyncKey
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.FilterChip
import com.lifeops.briefing.ui.TasteSettings
import com.lifeops.briefing.ui.ScriptDocs
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.Role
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
import androidx.compose.runtime.MutableState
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
import com.lifeops.briefing.scheduling.COMING_UP_CHOICES
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.ui.HoursScreen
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

/** The pages of the Settings list; the phone's, less what this computer has nothing of. */
private enum class Pane(val title: String) {
    CONNECTIONS("Connections"), CALENDARS("Calendars"), EVENTS("Events and tasks"), HOURS("Scheduling hours"),
    APPEARANCE("Appearance"), WIDGETS("Phone widgets"), ADVANCED("Advanced"), IMPORT("Import and export")
}

/** The phone's Settings, for what this computer holds. */
@Composable
internal fun SettingsPage(
    config: DesktopConfig, syncKey: String, onNewKey: () -> Unit, onSave: (DesktopConfig) -> Unit,
    shared: TaskList, onHours: (Map<String, String>) -> Unit,
    /** Routine titles with their windows, to say what a set is used by. */
    routines: List<Pair<String, String?>> = emptyList(),
    openHours: String? = null, onOpenHours: (String?) -> Unit = {}, show: Limit? = null,
    /** The phone's last data, which holds the only calendar there is here. */
    snapshot: PhoneSnapshot? = null,
    syncStatus: String = "Not synced yet",
    /** Hours changed and not yet saved; held by the window so that leaving the page loses none. */
    hoursDraft: MutableState<Map<String, String>> = remember { mutableStateOf(emptyMap()) },
) {
    var docs by remember { mutableStateOf(false) }
    if (docs) {
        Column(Modifier.verticalScroll(rememberScrollState()).widthIn(max = 720.dp)) {
            TextButton(onClick = { docs = false }) { Text("‹ Settings") }
            ScriptDocs()
        }
        return
    }
    var pane by remember { mutableStateOf(if (show != null || openHours != null) Pane.HOURS else Pane.CONNECTIONS) }
    Row {
        Column(Modifier.width(180.dp).padding(end = 16.dp)) {
            Pane.entries.forEach {
                val chosen = it == pane
                Text(
                    it.title,
                    Modifier.fillMaxWidth().selectable(selected = chosen, role = Role.Tab) { pane = it }
                        .padding(vertical = 10.dp),
                    fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                    color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        // A scroll position per page, so that each opens at its top.
        key(pane) {
            // Fields stay narrow; hours take the width, list left and set right.
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())
                .widthIn(max = if (pane == Pane.HOURS) 1000.dp else 560.dp)) {
                when (pane) {
                    Pane.CONNECTIONS -> {
                        Spacer(Modifier.height(8.dp))
                        if (syncKey.isNotEmpty()) PhoneRow(syncKey, syncStatus, onNewKey)
                        FlowSavvyRows(config, onSave)
                        Spacer(Modifier.height(16.dp))
                        AiSettingsBlock(config.ai) { onSave(config.copy(ai = it)) }
                    }
                    Pane.CALENDARS -> {
                        Section("Coming up shows the next")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            COMING_UP_CHOICES.forEach {
                                FilterChip(selected = config.comingUpDays == it,
                                    onClick = { onSave(config.copy(comingUpDays = it)) },
                                    label = { Text(if (it == 1) "1 day" else "$it days") })
                            }
                        }
                        CalendarRows(snapshot)
                    }
                    Pane.APPEARANCE -> {
                        Section("Theme")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ThemeChoice.entries.forEach {
                                FilterChip(selected = config.theme == it, onClick = { onSave(config.copy(theme = it)) },
                                    label = { Text(it.name) })
                            }
                        }
                    }
                    Pane.IMPORT -> ImportExportPane(shared.tasks)
                    Pane.WIDGETS -> WidgetsPane(isEncryptedSyncKey(syncKey))
                    Pane.ADVANCED -> OutlinedButton(onClick = { docs = true }) { Text("Script docs") }
                    Pane.EVENTS -> {
                        AboutMeSettings(shared.stored, onHours)
                        TasteSettings(shared.stored, onHours)
                    }
                    Pane.HOURS -> HoursScreen(
                        hours = config.workHours.including(shared.hourSets),
                        tasks = shared.tasks.filter { !it.completed }.map { it.title to it.hoursSpec },
                        routines = routines,
                        today = LocalDate.now(),
                        open = openHours,
                        onOpen = onOpenHours,
                        onChange = onHours,
                        pickScript = { ScriptButton(it) },
                        show = show,
                        draft = hoursDraft,
                    )
                }
            }
        }
    }
}

/** What the phone's calendar sends here. It is switched on and off on the phone. */
@Composable
private fun CalendarRows(snapshot: PhoneSnapshot?) {
    Section("Events come from your phone's calendar")
    when {
        snapshot == null -> Text("No phone data yet. Add the key from Connections to your phone.")
        !snapshot.calendarOn -> Text("Your phone is not sharing its calendar. On the phone: Settings, Calendars, Show events.")
        else -> {
            Text(if (snapshot.calendar.size == 1) "1 event in the next two weeks."
                else "${snapshot.calendar.size} events in the next two weeks.")
            val writable = snapshot.calendars.filter { it.writable }
            if (writable.isNotEmpty()) {
                Section("This computer can add events to")
                writable.forEach { Text(it.name, Modifier.padding(vertical = 4.dp)) }
            }
        }
    }
}

@Composable
private fun PhoneRow(syncKey: String, syncStatus: String, onNewKey: () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    var copyFailed by remember { mutableStateOf(false) }
    var replacing by remember(syncKey) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Phone", Modifier.weight(1f), fontWeight = FontWeight.Bold)
        TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide key" else "Show key") }
        TextButton(onClick = { copyFailed = !copyPrivately(syncKey) }) { Text(if (copyFailed) "Copy failed" else "Copy key") }
        TextButton(onClick = {
            if (replacing) onNewKey()
            replacing = !replacing
        }) { Text(if (replacing) "Revoke old key?" else "New key") }
    }
    Text(syncStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!isEncryptedSyncKey(syncKey)) Text("Not encrypted · money not synced", color = MaterialTheme.colorScheme.error)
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
    OutlinedTextField(address, { address = it }, label = { Text("Address") }, singleLine = true,
        modifier = Modifier.fillMaxWidth())
    OutlinedTextField(token, { token = it }, label = { Text("Token") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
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
