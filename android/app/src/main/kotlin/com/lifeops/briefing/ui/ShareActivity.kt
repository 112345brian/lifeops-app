package com.lifeops.briefing.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.material3.TextButton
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
import com.lifeops.briefing.ACTION_ADD_TASK
import com.lifeops.briefing.PhoneBreakdowns
import com.lifeops.briefing.PhoneCloud
import com.lifeops.briefing.attach.cleanLink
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

/** The files another app shared, if it shared any rather than text. */
@Suppress("DEPRECATION")
internal fun sharedFiles(intent: Intent?): List<Uri> = when (intent?.action) {
    // Safe calls: an action compared with a Java constant does not smart-cast the intent.
    Intent.ACTION_SEND -> listOfNotNull(intent?.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
    Intent.ACTION_SEND_MULTIPLE -> intent?.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
    else -> emptyList()
}

/** The first web link in shared text. */
internal fun sharedLink(text: String): String? = Regex("https?://\\S+").find(text)?.value?.let(::cleanLink)

/**
 * Share target: a filled add sheet, or for a file the task to attach it to. Nothing
 * is saved until Add or a task is pressed.
 */
class ShareActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = intent?.takeIf { it.action == Intent.ACTION_SEND }?.let {
            sharedTaskText(it.getCharSequenceExtra(Intent.EXTRA_TEXT), it.getCharSequenceExtra(Intent.EXTRA_SUBJECT))
        }.orEmpty()
        val files = sharedFiles(intent)
        val link = if (files.isEmpty()) sharedLink(shared) else null
        // The tile, shortcut and widget open the form with nothing in it.
        if (shared.isEmpty() && files.isEmpty() && intent?.action != ACTION_ADD_TASK) return finish()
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
                        var attaching by remember { mutableStateOf(files.isNotEmpty()) }
                        if (link != null && PhoneCloud.isOn(applicationContext)) {
                            TextButton(onClick = { attaching = !attaching }) {
                                Text(if (attaching) "New task instead" else "Attach link to a task")
                            }
                        }
                        if (attaching) {
                            if (!PhoneCloud.isOn(applicationContext)) Text("Turn on sync to attach files.")
                            else tasks.filter { !it.completed }.forEach { task ->
                                TextButton(enabled = !busy, onClick = {
                                    busy = true
                                    scope.launch {
                                        // The files are only readable while this screen lives.
                                        val problem = withContext(NonCancellable) {
                                            if (link != null) {
                                                PhoneBreakdowns.addLink(applicationContext, task.id, link)
                                                null
                                            } else {
                                                PhoneBreakdowns.addFiles(applicationContext, task.id, files)
                                            }
                                        }
                                        if (problem == null) finish() else {
                                            message = problem
                                            busy = false
                                        }
                                    }
                                }) { Text(task.title) }
                            }
                            return@Column
                        }
                        TaskEditor(null, busy, initialText = shared, past = tasks.map { it.toPast() }, onBadInput = { message = it },
                            lists = tasks.mapNotNull { it.listName }.distinct().sorted(), tasks = tasks,
                            onEventAdded = ::finish) { draft ->
                            message = null
                            busy = true
                            scope.launch {
                                try {
                                    // Closing the sheet must not drop a save that has started.
                                    withContext(NonCancellable) {
                                        val made = repository.create(draft.title, draft.minutes * 60_000,
                                            System.currentTimeMillis(), draft.deadlineEpochMillis, draft.priority,
                                            draft.recurrence, draft.kind, draft.estimateGuessed, draft.options)
                                        draft.waitsFor?.takeIf { it.isNotEmpty() }?.let { repository.setDependencies(made.id, it) }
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
