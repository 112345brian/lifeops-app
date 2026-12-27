package com.lifeops.briefing.ui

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.LifeOpsCalendar
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.ReminderOutputs
import com.lifeops.briefing.ReminderSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Notifications and the LifeOps calendar, each on its own. Calendar permission is asked on switching on. */
@Composable
fun ReminderRows(context: Context) {
    var notify by remember { mutableStateOf(ReminderSettings.notify(context)) }
    var calendar by remember {
        mutableStateOf(ReminderSettings.calendar(context) && LifeOpsCalendar.hasPermission(context))
    }
    var removeFinished by remember { mutableStateOf(ReminderSettings.removeFinished(context)) }
    var denied by remember { mutableStateOf(false) }
    fun apply() {
        val app = context.applicationContext
        // Outlives the screen: leaving Settings must not leave the calendar half done.
        CoroutineScope(Dispatchers.IO).launch { ReminderOutputs.sync(app) }
        LifeOpsComputeWorker.enqueueOnce(context)
    }
    fun setCalendar(value: Boolean) {
        calendar = value
        ReminderSettings.setCalendar(context, value)
        apply()
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val granted = LifeOpsCalendar.hasPermission(context)
        denied = !granted
        if (granted) setCalendar(true)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        SwitchRow("Notifications", notify) {
            notify = it
            ReminderSettings.setNotify(context, it)
            apply()
        }
        SwitchRow("Add to calendar", calendar) {
            if (it && !LifeOpsCalendar.hasPermission(context)) launcher.launch(LifeOpsCalendar.PERMISSIONS)
            else setCalendar(it)
        }
        if (calendar) {
            SwitchRow("Remove finished events", removeFinished) {
                removeFinished = it
                ReminderSettings.setRemoveFinished(context, it)
                apply()
            }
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
    }
}

@Composable
private fun SwitchRow(title: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = set).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), fontWeight = FontWeight.ExtraBold)
        Switch(checked = on, onCheckedChange = null)
    }
}
