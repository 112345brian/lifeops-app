package com.lifeops.briefing.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.CalendarWatch
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.data.DeviceCalendar
import com.lifeops.briefing.data.PhoneCalendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The calendar switch and which calendars count. Permission is asked here only. */
@Composable
fun CalendarRow(context: Context) {
    val allowed = rememberOnResume { PhoneCalendar.hasPermission(context) }
    var on by remember { mutableStateOf(PhoneCalendar.isOn(context) && PhoneCalendar.hasPermission(context)) }
    var denied by remember { mutableStateOf(false) }
    var calendars by remember { mutableStateOf(emptyList<DeviceCalendar>()) }
    var excluded by remember { mutableStateOf(PhoneCalendar.excluded(context)) }
    LaunchedEffect(on) {
        calendars = if (on) withContext(Dispatchers.IO) { PhoneCalendar.calendars(context) } else emptyList()
    }
    fun set(value: Boolean) {
        on = value
        PhoneCalendar.setOn(context, value)
        CalendarWatch.sync(context)
        LifeOpsComputeWorker.enqueueOnce(context)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        allowed.value = granted
        if (granted) set(true)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch) { value ->
                if (value && !PhoneCalendar.hasPermission(context)) {
                    launcher.launch(Manifest.permission.READ_CALENDAR)
                } else {
                    set(value)
                }
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Show my events", Modifier.weight(1f), fontWeight = FontWeight.ExtraBold)
            if (allowed.value) GrantedMark(Modifier.padding(end = 12.dp))
            Switch(checked = on, onCheckedChange = null)
        }
        if (denied) {
            Text("Not allowed", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.fromParts("package", context.packageName, null)),
                )
            }) { Text("Open settings") }
        }
        calendars.forEach { calendar ->
            val counted = calendar.id !in excluded
            Row(
                Modifier.fillMaxWidth().toggleable(value = counted, role = Role.Checkbox) {
                    PhoneCalendar.setCounted(context, calendar.id, it)
                    excluded = PhoneCalendar.excluded(context)
                    LifeOpsComputeWorker.enqueueOnce(context)
                }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(calendar.name)
                    if (calendar.account.isNotEmpty() && calendar.account != calendar.name) {
                        Text(calendar.account, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Checkbox(checked = counted, onCheckedChange = null)
            }
        }
    }
}
