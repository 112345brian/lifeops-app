package com.lifeops.briefing.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.LifeOpsCalendar
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.ReminderOutputs
import com.lifeops.briefing.TaskCalendarSync
import com.lifeops.briefing.calendar.CALENDAR_OWNER_KEY
import com.lifeops.briefing.calendar.DEFAULT_CALENDAR_KEY
import com.lifeops.briefing.calendar.NO_CALENDAR
import com.lifeops.briefing.calendar.ONE_BLOCK_KEY
import com.lifeops.briefing.calendar.TAG_CALENDAR_KEY
import com.lifeops.briefing.calendar.refHash
import com.lifeops.briefing.calendar.refName
import com.lifeops.briefing.data.CopyCalendar
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.tags.allTags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The phone's calendars that can be written to, read off the main thread. */
@Composable
private fun rememberWritableCalendars(allowed: Boolean): List<CopyCalendar> {
    val context = LocalContext.current.applicationContext
    val calendars by produceState(emptyList<CopyCalendar>(), allowed) {
        value = withContext(Dispatchers.IO) {
            PhoneCalendar.copyCalendars(context).orEmpty().filter { it.writable }.distinctBy { it.hash }
        }
    }
    return calendars
}

private fun label(calendar: CopyCalendar, all: List<CopyCalendar>) =
    if (calendar.account == calendar.name || all.count { it.name == calendar.name } < 2) calendar.name
    else "${calendar.name} · ${calendar.account}"

/** A setting that names a calendar: [plain] choices, then the calendars. */
@Composable
private fun CalendarPickRow(
    title: String, value: String, plain: List<Pair<String, String>>, calendars: List<CopyCalendar>,
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val shown = plain.firstOrNull { it.first == value }?.second
        ?: calendars.firstOrNull { it.hash == refHash(value) }?.let { label(it, calendars) }
        ?: "${refName(value)} (not on this phone)"
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(shown, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            (plain + calendars.map { it.ref to label(it, calendars) }).forEach { (ref, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onPick(ref) })
            }
        }
    }
}

/** A task's own calendar, on its screen; absent until the calendar may be written. */
@Composable
internal fun TaskCalendarCard(choice: String?, onChange: (String?) -> Unit) {
    val context = LocalContext.current
    val allowed = LifeOpsCalendar.hasPermission(context)
    val calendars = rememberWritableCalendars(allowed)
    if (calendars.isEmpty()) return
    CalendarPickRow(
        "Calendar", choice.orEmpty(), listOf("" to "Default", NO_CALENDAR to "Don't sync"), calendars,
    ) { onChange(it.ifEmpty { null }) }
}

/** "Sync tasks to" in Settings: the default, and each tag's own. */
@Composable
internal fun TaskCalendarRow(context: Context) {
    val app = context.applicationContext
    val db = remember(app) { LifeOpsDatabase.getInstance(app) }
    val stored by remember(db) { db.hourSettingDao().observeAll().map { rows -> rows.associate { it.key to it.value } } }
        .collectAsState(initial = emptyMap())
    val tags by remember(db) { db.ownedTaskDao().observeAll().map { rows -> rows.flatMap { it.tags } } }
        .collectAsState(initial = emptyList())
    val allowed = rememberOnResume { LifeOpsCalendar.hasPermission(context) }
    var open by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val granted = LifeOpsCalendar.hasPermission(context)
        allowed.value = granted
        denied = !granted
        open = granted
    }
    val calendars = rememberWritableCalendars(allowed.value)
    val chosen = stored[DEFAULT_CALENDAR_KEY].orEmpty()
    val summary = when {
        denied -> "Blocked by Android"
        chosen.isEmpty() -> "Off"
        else -> calendars.firstOrNull { it.hash == refHash(chosen) }?.let { label(it, calendars) } ?: refName(chosen)
    }
    NavRow("Sync tasks to", summary) { if (allowed.value) open = true else ask.launch(LifeOpsCalendar.PERMISSIONS) }
    fun choose(key: String, value: String) {
        // Outlives the screen: leaving Settings must not leave a calendar half done.
        CoroutineScope(Dispatchers.IO).launch {
            TaskCalendarSync.choose(db, key, value)
            ReminderOutputs.sync(app)
            LifeOpsComputeWorker.enqueueOnce(app)
        }
    }
    if (!stored[CALENDAR_OWNER_KEY].isNullOrEmpty()) {
        ToggleRow("Book one block at a time", stored[ONE_BLOCK_KEY] == "true") {
            choose(ONE_BLOCK_KEY, if (it) "true" else "")
        }
    }
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } },
        title = { Text("Sync tasks to") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CalendarPickRow("Default", chosen, listOf("" to "Off"), calendars) { choose(DEFAULT_CALENDAR_KEY, it) }
                allTags(stored, tags).forEach { tag ->
                    CalendarPickRow(
                        tag.name, stored[TAG_CALENDAR_KEY + tag.name].orEmpty(),
                        listOf("" to "Default", NO_CALENDAR to "Don't sync"), calendars,
                    ) { choose(TAG_CALENDAR_KEY + tag.name, it) }
                }
                Text(
                    "Changes made to the copies in your calendar are overwritten.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        },
    )
}
