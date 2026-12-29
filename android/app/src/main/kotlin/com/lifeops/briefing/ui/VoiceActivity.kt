package com.lifeops.briefing.ui

import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.VoiceActions
import com.lifeops.briefing.VoiceReply
import com.lifeops.briefing.addTaskIntent
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Opens on "What matters now" instead of listening. */
const val ACTION_WHAT_NOW = "com.lifeops.briefing.WHAT_NOW"

/**
 * Say or type a command. Any app, assistant or side key may open this, so nothing is
 * taken from the intent but which of the two screens to show: a change needs the
 * user's own words or tap, and nothing is handed back to the caller.
 */
class VoiceActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Taps through another app's overlay are ignored.
        window.decorView.filterTouchesWhenObscured = true
        val showNow = intent?.action == ACTION_WHAT_NOW
        ThemePref.load(this)
        val actions = VoiceActions(applicationContext)
        setContent {
            LifeOpsTheme(darkTheme = ThemePref.isDark()) {
                val scope = rememberCoroutineScope()
                var reply by remember { mutableStateOf<VoiceReply?>(null) }
                var heard by rememberSaveable { mutableStateOf("") }
                var typed by rememberSaveable { mutableStateOf("") }
                var busy by remember { mutableStateOf(false) }

                fun run(work: suspend () -> VoiceReply) {
                    if (busy) return
                    busy = true
                    scope.launch {
                        reply = try {
                            // Closing the sheet must not leave a change half made.
                            withContext(NonCancellable) { work() }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w("VoiceActivity", "command failed", e)
                            VoiceReply(e.message ?: "Couldn't do that")
                        }
                        busy = false
                    }
                }

                val recognizer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                    val said = it.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                    if (it.resultCode == RESULT_OK && said != null) {
                        heard = said
                        run { actions.handle(said) }
                    }
                }

                fun listen() {
                    val ask = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    try {
                        recognizer.launch(ask)
                    } catch (e: android.content.ActivityNotFoundException) {
                        reply = VoiceReply("No speech recognizer. Type instead.")
                    }
                }

                // Once, not again after a rotation.
                var opened by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    if (showNow) run { actions.matters() } else if (!opened) listen()
                    opened = true
                }

                fun send() {
                    val line = typed.trim()
                    if (line.isEmpty()) return
                    heard = line
                    typed = ""
                    run { actions.handle(line) }
                }

                ModalBottomSheet(
                    onDismissRequest = { finish() },
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                ) {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (heard.isNotEmpty()) Text(heard, style = MaterialTheme.typography.bodySmall)
                        reply?.let { shown ->
                            Text(shown.text, style = MaterialTheme.typography.titleMedium)
                            shown.choices.forEach { choice ->
                                TextButton(enabled = !busy, onClick = { run(choice.run) }) { Text(choice.label) }
                            }
                            if (shown.canUndo) TextButton(enabled = !busy, onClick = { run { actions.undo() } }) { Text("Undo") }
                            if (shown.addForm) TextButton(onClick = {
                                startActivity(addTaskIntent(this@VoiceActivity))
                                finish()
                            }) { Text("Add task") }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                typed, { typed = it }, Modifier.weight(1f), singleLine = true,
                                label = { Text("Command") },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = { send() }),
                            )
                            TextButton(enabled = !busy && typed.isNotBlank(), onClick = { send() }) { Text("Go") }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = !busy, onClick = { listen() }) { Text("Speak") }
                            TextButton(enabled = !busy, onClick = { run { actions.matters() } }) { Text("What now") }
                        }
                    }
                }
            }
        }
    }
}
