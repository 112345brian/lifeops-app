package com.lifeops.briefing.ui

import androidx.compose.material3.HorizontalDivider
import androidx.core.app.NotificationManagerCompat
import android.os.Build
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
    val calendarAllowed = rememberOnResume { LifeOpsCalendar.hasPermission(context) }
    val notifyAllowed = rememberOnResume { NotificationManagerCompat.from(context).areNotificationsEnabled() }
    var refused by remember { mutableStateOf(false) }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifyAllowed.value = NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (!it) refused = true
    }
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
        calendarAllowed.value = granted
        if (granted) setCalendar(true)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        SwitchRow("Put deadlines and routines in calendar", calendar, granted = calendarAllowed.value) {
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
        HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outlineVariant)
        if (!notifyAllowed.value) PermissionRow("Allow notifications", false, "Allow") {
            // Before Android 13, or once refused, only system settings can turn them on.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !refused) {
                askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
        }
        SwitchRow("Notifications", notify, granted = notifyAllowed.value) {
            notify = it
            ReminderSettings.setNotify(context, it)
            apply()
        }
    }
}

@Composable
private fun SwitchRow(title: String, on: Boolean, granted: Boolean = false, set: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = set).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), fontWeight = FontWeight.ExtraBold)
        if (granted) GrantedMark(Modifier.padding(end = 12.dp))
        Switch(checked = on, onCheckedChange = null)
    }
}
