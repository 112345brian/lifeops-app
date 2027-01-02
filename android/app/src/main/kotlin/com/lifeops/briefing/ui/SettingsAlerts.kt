package com.lifeops.briefing.ui

import com.lifeops.briefing.TonightNotice
import androidx.compose.runtime.rememberCoroutineScope
import android.Manifest
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.ui.platform.LocalContext
import java.util.Calendar
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.lifeops.briefing.CalendarWatch
import com.lifeops.briefing.LifeOpsCalendar
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.ReminderOutputs
import com.lifeops.briefing.ReminderSettings
import com.lifeops.briefing.data.DeviceCalendar
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.scheduling.COMING_UP_CHOICES
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun openAppSettings(context: Context) = context.startActivity(
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.fromParts("package", context.packageName, null)),
)

private fun comingUpLabel(days: Int) = if (days == 1) "1 day" else "$days days"

/** How far ahead the "Coming up" list on Today and the widgets looks. */
@Composable
internal fun ComingUpGroup(context: Context) {
    var days by remember { mutableStateOf(PhoneCalendar.comingUpDays(context)) }
    Group {
        ChoiceRow("Coming up shows the next", COMING_UP_CHOICES.map { it to comingUpLabel(it) }, days) {
            days = it
            PhoneCalendar.setComingUpDays(context, it)
            // Widgets show what the last tick worked out.
            LifeOpsComputeWorker.enqueueOnce(context)
        }
    }
}

/** Events read from the phone's calendar, and reminders written to it. Permission is asked on switching on. */
@Composable
internal fun CalendarGroup(context: Context, onOpenCalendars: () -> Unit) {
    val readAllowed = rememberOnResume { PhoneCalendar.hasPermission(context) }
    var show by remember { mutableStateOf(PhoneCalendar.isOn(context)) }
    var readDenied by remember { mutableStateOf(false) }
    var calendars by remember { mutableStateOf(emptyList<DeviceCalendar>()) }
    val showing = show && readAllowed.value
    LaunchedEffect(showing) {
        calendars = if (showing) withContext(Dispatchers.IO) { PhoneCalendar.calendars(context) } else emptyList()
    }
    fun setShow(value: Boolean) {
        show = value
        PhoneCalendar.setOn(context, value)
        CalendarWatch.sync(context)
        LifeOpsComputeWorker.enqueueOnce(context)
    }
    val askRead = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        readDenied = !granted
        readAllowed.value = granted
        if (granted) setShow(true)
    }

    val writeAllowed = rememberOnResume { LifeOpsCalendar.hasPermission(context) }
    var write by remember { mutableStateOf(ReminderSettings.calendar(context)) }
    var removeFinished by remember { mutableStateOf(ReminderSettings.removeFinished(context)) }
    var writeDenied by remember { mutableStateOf(false) }
    fun setWrite(value: Boolean) {
        write = value
        ReminderSettings.setCalendar(context, value)
        syncReminders(context)
    }
    val askWrite = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val granted = LifeOpsCalendar.hasPermission(context)
        writeDenied = !granted
        writeAllowed.value = granted
        if (granted) setWrite(true)
    }

    Group("Calendar") {
        ToggleRow("Show events", showing, detail = if (readDenied) "Blocked by Android" else "", granted = readAllowed.value) {
            when {
                !it || readAllowed.value -> setShow(it)
                readDenied -> openAppSettings(context)
                else -> askRead.launch(Manifest.permission.READ_CALENDAR)
            }
        }
        if (showing) {
            val excluded = PhoneCalendar.excluded(context)
            NavRow("Calendars", "${calendars.count { it.id !in excluded }} of ${calendars.size}", onClick = onOpenCalendars)
        }
        TaskCalendarRow(context)
        val writing = write && writeAllowed.value
        ToggleRow("Add reminders", writing, detail = if (writeDenied) "Blocked by Android" else "", granted = writeAllowed.value) {
            when {
                !it || writeAllowed.value -> setWrite(it)
                writeDenied -> openAppSettings(context)
                else -> askWrite.launch(LifeOpsCalendar.PERMISSIONS)
            }
        }
        if (writing) {
            ToggleRow("Remove when done", removeFinished) {
                removeFinished = it
                ReminderSettings.setRemoveFinished(context, it)
                syncReminders(context)
            }
        }
    }
}

private fun syncReminders(context: Context) {
    val app = context.applicationContext
    // Outlives the screen: leaving Settings must not leave the calendar half done.
    CoroutineScope(Dispatchers.IO).launch { ReminderOutputs.sync(app) }
    LifeOpsComputeWorker.enqueueOnce(context)
}

/** Which of the phone's calendars count. */
@Composable
internal fun CalendarsPage(context: Context) {
    var calendars by remember { mutableStateOf(emptyList<DeviceCalendar>()) }
    var excluded by remember { mutableStateOf(PhoneCalendar.excluded(context)) }
    LaunchedEffect(Unit) { calendars = withContext(Dispatchers.IO) { PhoneCalendar.calendars(context) } }
    Group {
        calendars.forEach { calendar ->
            val counted = calendar.id !in excluded
            Row(
                Modifier.fillMaxWidth().toggleable(value = counted, role = Role.Checkbox) {
                    PhoneCalendar.setCounted(context, calendar.id, it)
                    excluded = PhoneCalendar.excluded(context)
                    LifeOpsComputeWorker.enqueueOnce(context)
                }.padding(horizontal = 16.dp, vertical = 8.dp),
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

/** Notifications, and the location behind the weather. */
@Composable
internal fun AlertsGroup(context: Context) {
    var notify by remember { mutableStateOf(ReminderSettings.notify(context)) }
    val notifyAllowed = rememberOnResume { NotificationManagerCompat.from(context).areNotificationsEnabled() }
    var notifyRefused by remember { mutableStateOf(false) }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifyAllowed.value = NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (!it) notifyRefused = true
    }

    // Weather reports run in the background, so only "all the time" counts as allowed.
    val foreground = rememberOnResume { hasLocation(context) }
    val always = rememberOnResume { hasBackgroundLocation(context) }
    var refused by remember { mutableStateOf(false) }
    val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        always.value = hasBackgroundLocation(context)
        // Android stops asking after two refusals.
        if (!ok) refused = true
    }
    val first = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        foreground.value = hasLocation(context)
        always.value = hasBackgroundLocation(context)
        if (!foreground.value) refused = true
    }

    Group("Alerts") {
        ToggleRow(
            "Notifications", notify && notifyAllowed.value,
            detail = if (notify && !notifyAllowed.value) "Blocked by Android" else "",
            granted = notifyAllowed.value,
        ) {
            notify = it
            ReminderSettings.setNotify(context, it)
            syncReminders(context)
            if (it && !notifyAllowed.value) {
                // Before Android 13, or once refused, only system settings can turn them on.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifyRefused) {
                    askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                    )
                }
            }
        }
        var budget by remember { mutableStateOf(TonightNotice.on(context)) }
        var amount by remember { mutableStateOf(TonightNotice.amount(context)) }
        val scope = rememberCoroutineScope()
        ToggleRow("Event budget", budget && notifyAllowed.value) {
            budget = it
            TonightNotice.setOn(context, it)
            scope.launch { TonightNotice.sync(context.applicationContext) }
            if (it && !notifyAllowed.value && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (budget) ToggleRow("Amount in notification", amount) {
            amount = it
            TonightNotice.setAmount(context, it)
            scope.launch { TonightNotice.sync(context.applicationContext) }
        }
        QuietHoursRows(context)
        val value = if (always.value) "Always" else if (foreground.value) "While using" else "Off"
        NavRow("Weather location", value) {
            when {
                always.value || refused -> openAppSettings(context)
                !foreground.value -> first.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                )
                // Android 11+ answers this with its own settings page.
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
    }
}

/** No reminder is posted in these hours; it comes when they end. */
@Composable
private fun QuietHoursRows(context: Context) {
    var quiet by remember { mutableStateOf(ReminderSettings.quiet(context)) }
    var start by remember { mutableStateOf(ReminderSettings.quietStart(context)) }
    var end by remember { mutableStateOf(ReminderSettings.quietEnd(context)) }
    val activity = LocalContext.current
    val clock = DateFormat.is24HourFormat(activity)
    fun label(minutes: Int) = DateFormat.getTimeFormat(activity).format(
        Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, minutes / 60)
            set(Calendar.MINUTE, minutes % 60)
        }.time,
    )
    fun pick(minutes: Int, set: (Int) -> Unit) =
        TimePickerDialog(activity, { _, h, m -> set(h * 60 + m) }, minutes / 60, minutes % 60, clock).show()
    fun save() {
        ReminderSettings.setQuietHours(context, start, end)
        syncReminders(context)
    }

    ToggleRow("Quiet hours", quiet) {
        quiet = it
        ReminderSettings.setQuiet(context, it)
        syncReminders(context)
    }
    if (quiet) {
        NavRow("From", label(start)) { pick(start) { start = it; save() } }
        NavRow("Until", label(end)) { pick(end) { end = it; save() } }
    }
}
