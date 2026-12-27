package com.lifeops.briefing.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.toPast
import com.lifeops.briefing.localTasksChanged
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One line from what another app shared; a link follows its page title. */
internal fun sharedTaskText(text: CharSequence?, subject: CharSequence?): String {
    fun line(value: CharSequence?) = value?.toString().orEmpty().replace("\u0000", "").replace(Regex("\\s+"), " ").trim()
    val body = line(text)
    val heading = line(subject)
    val joined = when {
        body.isEmpty() -> heading
        heading.isEmpty() || heading in body -> body
        body.startsWith("http://") || body.startsWith("https://") -> "$heading $body"
        else -> body
    }
    return joined.take(500).trim()
}

/** Share target: a filled add sheet. Nothing is saved until Add is pressed. */
class ShareActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = intent?.takeIf { it.action == Intent.ACTION_SEND }?.let {
            sharedTaskText(it.getCharSequenceExtra(Intent.EXTRA_TEXT), it.getCharSequenceExtra(Intent.EXTRA_SUBJECT))
        }.orEmpty()
        if (shared.isEmpty()) return finish()
        ThemePref.load(this)
        val db = LifeOpsDatabase.getInstance(this)
        val repository = OwnedTaskRepository(db)
        setContent {
            LifeOpsTheme(darkTheme = ThemePref.isDark()) {
                val scope = rememberCoroutineScope()
                val tasks by db.ownedTaskDao().observeAll().collectAsState(initial = emptyList())
                var busy by remember { mutableStateOf(false) }
                var message by remember { mutableStateOf<String?>(null) }
                ModalBottomSheet(
                    onDismissRequest = { finish() },
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        TaskEditor(null, busy, initialText = shared, past = tasks.map { it.toPast() }, onBadInput = { message = it }) { draft ->
                            busy = true
                            scope.launch {
                                try {
                                    // Closing the sheet must not drop a save that has started.
                                    withContext(NonCancellable) {
                                        repository.create(draft.title, draft.minutes * 60_000, System.currentTimeMillis(),
                                            draft.deadlineEpochMillis, draft.priority, draft.recurrence, draft.kind,
                                            draft.estimateGuessed, draft.options)
                                        localTasksChanged(applicationContext)
                                    }
                                    finish()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    message = e.message ?: "Couldn't save the task."
                                    busy = false
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
