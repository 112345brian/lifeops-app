package com.lifeops.briefing.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.PartsAutomations
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.rules.RulePreview
import com.lifeops.briefing.rules.RuleStore
import com.lifeops.briefing.rules.STARTER_SCRIPT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The one rule script: edit, test, save. */
@Composable
fun RulesScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { RuleStore(context) }
    var saved by remember { mutableStateOf(store.script) }
    var text by rememberSaveable { mutableStateOf(store.script ?: STARTER_SCRIPT) }
    var preview by remember { mutableStateOf<RulePreview?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // The run queued by Save went ahead while the prompt was still up.
        if (granted) LifeOpsComputeWorker.enqueueOnce(context)
    }

    fun save() {
        store.script = text
        saved = store.script
        preview = null
        // Actions run in the compute tick.
        LifeOpsComputeWorker.enqueueOnce(context)
        if (Build.VERSION.SDK_INT >= 33 && "notify" in text &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(modifier.fillMaxSize().statusBarsPadding().imePadding().verticalScroll(rememberScrollState())) {
        ScreenTitle("Rules")
        val problem = listOfNotNull(store.error.takeIf { saved != null }, store.problem.takeIf { saved != null })
        if (preview == null) problem.forEach { Message(it, error = true) }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it; preview = null },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, lineHeight = 18.sp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(min = 280.dp, max = 460.dp),
        )
        Row(Modifier.padding(12.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    preview = withContext(Dispatchers.IO) {
                        RoutineRules.preview(context, LifeOpsDatabase.getInstance(context), text)
                    }
                }
            }) { Text("Test") }
            Button(onClick = ::save, enabled = text != saved && text.isNotBlank()) { Text("Save") }
            TextButton(onClick = { confirmReset = true }) { Text("Reset") }
        }
        preview?.let { result ->
            result.error?.let { Message(it, error = true) }
            if (result.error == null) {
                result.routines.forEach { (title, state) -> Line(title, state) }
                if (result.nudges.isNotEmpty()) SectionLabel("Nudges")
                result.nudges.forEach { Message(it) }
                if (result.actions.isNotEmpty()) SectionLabel("Actions")
                result.actions.forEach { Message(it) }
            }
        }
        SectionLabel("Automations")
        PartsAutomations.Automation.values().forEach { automation ->
            var on by remember { mutableStateOf(PartsAutomations.enabled(context, automation)) }
            ToggleRow(automation.title, on, automation.detail) {
                on = it
                PartsAutomations.setEnabled(context, automation, it)
                if (it) LifeOpsComputeWorker.enqueueOnce(context)
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Delete your script?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    store.script = null
                    saved = null
                    text = STARTER_SCRIPT
                    preview = null
                    LifeOpsComputeWorker.enqueueOnce(context)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Message(text: String, error: Boolean = false) {
    Text(
        text,
        Modifier.padding(16.dp, 4.dp),
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun Line(title: String, state: String) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 6.dp)) {
        Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold)
        Text(state, fontWeight = FontWeight.SemiBold)
    }
}
