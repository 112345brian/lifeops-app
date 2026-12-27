package com.lifeops.briefing.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.Pomodoro

/** The switch and, when on, the lengths in minutes. */
@Composable
fun PomodoroRow() {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(Pomodoro.settings(context)) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().toggleable(value = settings.on, role = Role.Switch) {
                settings = settings.copy(on = it)
                Pomodoro.save(context, settings)
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Pomodoro", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(checked = settings.on, onCheckedChange = null)
        }
        if (!settings.on) return@Column
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            @Composable
            fun RowScope.Field(label: String, value: Int, set: (Int) -> Unit) {
                var text by remember { mutableStateOf("$value") }
                OutlinedTextField(text, {
                    text = it
                    it.toIntOrNull()?.takeIf { number -> number > 0 }?.let(set)
                }, label = { Text(label) }, singleLine = true, modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            fun save(next: com.lifeops.briefing.PomodoroSettings) {
                settings = next
                Pomodoro.save(context, next)
            }
            Field("Work", settings.work) { save(settings.copy(work = it)) }
            Field("Break", settings.rest) { save(settings.copy(rest = it)) }
            Field("Long", settings.longRest) { save(settings.copy(longRest = it)) }
            Field("Every", settings.every) { save(settings.copy(every = it)) }
        }
        if (!Pomodoro.exactAllowed(context)) {
            TextButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")))
            }) { Text("Allow on-time alarms") }
        }
    }
}
