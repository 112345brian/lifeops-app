package com.lifeops.briefing.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.toPast
import com.lifeops.briefing.ACTION_ADD_TASK
import com.lifeops.briefing.PhoneBreakdowns
import com.lifeops.briefing.PhoneCloud
import com.lifeops.briefing.attach.cleanLink
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.toSync
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
        val sent = intent?.takeIf { it.action == Intent.ACTION_SEND }
        val shared = sharedTask(sent?.getCharSequenceExtra(Intent.EXTRA_TEXT), sent?.getCharSequenceExtra(Intent.EXTRA_SUBJECT))
        val files = sharedFiles(intent)
        val link = if (files.isEmpty()) sharedLink("${shared.notes}\n${shared.name}") else null
        // The tile, shortcut and widget open the form with nothing in it.
        if (shared.name.isEmpty() && files.isEmpty() && intent?.action != ACTION_ADD_TASK) return finish()
        ThemePref.load(this)
        val db = LifeOpsDatabase.getInstance(this)
        val repository = OwnedTaskRepository(db)
        setContent {
            LifeOpsTheme(darkTheme = ThemePref.isDark()) {
                val scope = rememberCoroutineScope()
                val tasks by db.ownedTaskDao().observeAll().collectAsState(initial = emptyList())
                var busy by remember { mutableStateOf(false) }
                var message by remember { mutableStateOf<String?>(null) }
                var attaching by remember { mutableStateOf(files.isNotEmpty()) }
                // What was typed is kept while the task list is looked at.
                val form = rememberSaveableStateHolder()
                val tags = rememberPhoneTags()
                // The same drawer as in the app: a swipe or Back asks before dropping what was typed.
                CompositionLocalProvider(LocalTags provides tags.tags) {
                    TaskDrawer(::finish) {
                        if (link != null && PhoneCloud.isOn(applicationContext)) {
                            TextButton(onClick = { attaching = !attaching }, Modifier.padding(horizontal = 16.dp)) {
                                Text(if (attaching) "New task instead" else "Attach link to a task")
                            }
                        }
                        if (attaching) {
                            var query by rememberSaveable { mutableStateOf("") }
                            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                                if (!PhoneCloud.isOn(applicationContext)) Text("Turn on sync to attach files.")
                                else {
                                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Search") })
                                    val open = attachable(tasks, query)
                                    if (open.isEmpty()) Text("No tasks", Modifier.padding(top = 16.dp))
                                    open.forEach { task ->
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
                                }
                            }
                        } else {
                            if (shared.notes.isNotEmpty()) {
                                Text(shared.notes, Modifier.padding(horizontal = 16.dp), maxLines = 2,
                                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            }
                            form.SaveableStateProvider("form") {
                                TaskEditor(null, busy, initialText = shared.name, past = tasks.map { it.toPast() },
                                    onBadInput = {}, onClose = ::finish,
                                    tagNames = allTagNames(tasks.map { it.toSync() }),
                                    canBreakDown = PhoneCloud.isOn(applicationContext), tasks = tasks,
                                    onEventAdded = {
                                        Toast.makeText(applicationContext, "Added", Toast.LENGTH_SHORT).show()
                                        finish()
                                    }) { draft ->
                                    message = null
                                    busy = true
                                    scope.launch {
                                        try {
                                            // Closing the sheet must not drop a save that has started.
                                            withContext(NonCancellable) {
                                                val made = createTask(applicationContext, repository, draft.withNotes(shared.notes))
                                                localTasksChanged(applicationContext)
                                                toastAdded(applicationContext, made.id)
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
                // A window of its own: an error cannot end up behind the sheet.
                message?.let { text ->
                    AlertDialog(
                        onDismissRequest = { message = null },
                        text = { Text(text, color = MaterialTheme.colorScheme.error) },
                        confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
                    )
                }
            }
        }
    }
}
