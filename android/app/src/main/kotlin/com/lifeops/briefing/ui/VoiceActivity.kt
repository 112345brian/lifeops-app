package com.lifeops.briefing.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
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
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.voice.Dictation
import com.lifeops.briefing.voice.Heard
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Opens on "What matters now" instead of listening. */
const val ACTION_WHAT_NOW = "com.lifeops.briefing.WHAT_NOW"

/**
 * Say or type a command. Any app, assistant or side key may open this, so nothing is
 * taken from the intent but which of the two screens to show: a change needs the
 * user's own words or tap, and nothing is handed back to the caller. Speech is
 * turned into words on the phone, and no audio is kept.
 */
class VoiceActivity : ComponentActivity() {
    private val dictation by lazy { Dictation(this) }
    /** Listening while [Heard.Partial]; null when not. */
    private var hearing by mutableStateOf<Heard?>(null)

    override fun onStop() {
        super.onStop()
        // Nothing listens off screen.
        dictation.close()
        if (hearing is Heard.Partial) hearing = null
    }

    override fun onDestroy() {
        dictation.close()
        super.onDestroy()
    }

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
                    // Typing or tapping instead ends the listening.
                    dictation.close()
                    hearing = null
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

                fun start() {
                    if (busy) return
                    reply = null
                    heard = ""
                    hearing = Heard.Partial("")
                    scope.launch {
                        // Task names, so the recognizer can spell them.
                        val names = LifeOpsDatabase.getInstance(applicationContext).ownedTaskDao().getAll()
                            .filter { !it.completed }.map { it.title }
                        // Closed or left while the names were read.
                        if (hearing == null) return@launch
                        dictation.listen(names) { result ->
                            if (result is Heard.Said) {
                                hearing = null
                                heard = result.text
                                run { actions.handle(result.text) }
                            } else {
                                hearing = result
                            }
                        }
                    }
                }

                // Asked for the first time something is to be heard.
                val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    if (granted) start() else hearing = Heard.Failed("Microphone is off")
                }

                fun listen() {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
                    else permission.launch(Manifest.permission.RECORD_AUDIO)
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
                        when (val now = hearing) {
                            is Heard.Partial -> {
                                Text(now.text.ifEmpty { "Listening" }, style = MaterialTheme.typography.titleMedium)
                                TextButton(onClick = { dictation.stop() }) { Text("Done") }
                            }
                            is Heard.Failed -> {
                                Text(now.why, style = MaterialTheme.typography.titleMedium)
                                // Android's own offline speech, fetched only on this tap.
                                if (now.needsLanguage) TextButton(onClick = {
                                    dictation.downloadLanguage()
                                    hearing = null
                                }) { Text("Download") }
                            }
                            else -> {}
                        }
                        reply?.let { shown ->
                            Text(shown.text, style = MaterialTheme.typography.titleMedium)
                            shown.choices.forEach { choice ->
                                TextButton(enabled = !busy, onClick = { run(choice.run) }) { Text(choice.label) }
                            }
                            if (shown.canUndo) TextButton(enabled = !busy, onClick = { run { actions.undo() } }) { Text("Undo") }
                            shown.taskId?.let { id ->
                                TextButton(enabled = !busy, onClick = {
                                    startActivity(openTaskIntent(this@VoiceActivity, id))
                                    finish()
                                }) { Text("Edit") }
                            }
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
                            Button(enabled = !busy && hearing !is Heard.Partial, onClick = { listen() }) { Text("Speak") }
                            TextButton(enabled = !busy, onClick = { run { actions.matters() } }) { Text("What now") }
                        }
                    }
                }
            }
        }
    }
}
