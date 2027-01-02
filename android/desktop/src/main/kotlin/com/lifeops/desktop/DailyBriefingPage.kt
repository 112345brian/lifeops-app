package com.lifeops.desktop

import androidx.compose.runtime.collectAsState
import com.lifeops.briefing.sync.writeAtomically
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.ai.AiProvider
import com.lifeops.briefing.ai.provider
import com.lifeops.briefing.daily.DailyBriefing
import com.lifeops.briefing.daily.DailyBriefingView
import com.lifeops.briefing.daily.HttpDownload
import com.lifeops.briefing.daily.NewsFile
import com.lifeops.briefing.daily.NewsSettings
import com.lifeops.briefing.daily.edited
import com.lifeops.briefing.daily.NewsSettingsView
import com.lifeops.briefing.daily.agenda
import com.lifeops.briefing.daily.historyFromJson
import com.lifeops.briefing.daily.historyToJson
import com.lifeops.briefing.daily.makeBriefing
import com.lifeops.briefing.daily.refreshProblem
import com.lifeops.briefing.daily.webReader
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.including
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** This computer's briefing files, beside its settings. */
internal class DesktopBriefingStore(
    private val dir: File = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "LifeOps"),
    private val cipher: SecretCipher = systemCipher,
) : NewsFile {
    companion object {
        /** Moves whenever any store here writes the news settings, so that an open page rereads. */
        val changes = MutableStateFlow(0)
    }

    // Not while a store here replaces the file: Windows fails a read made during the rename.
    private fun read(name: String) = synchronized(DesktopBriefingStore::class.java) {
        File(dir, name).takeIf { it.isFile }?.readText()
    }

    private fun write(name: String, text: String) {
        dir.mkdirs()
        // Sync writes from its own thread while the page reads.
        writeAtomically(File(dir, name), text)
    }

    var settings: NewsSettings
        get() = NewsSettings.fromJson(read("briefing-settings.json"))
        private set(value) = write("briefing-settings.json", value.toJson())

    // The page and the sync each have their own store on the same files.
    override fun update(change: (NewsSettings) -> NewsSettings) = synchronized(DesktopBriefingStore::class.java) {
        val old = settings
        val next = change(old)
        if (next != old) {
            settings = next
            changes.update { it + 1 }
        }
    }

    /** Keeps what the screen changed from [before] to [after]. */
    fun edit(before: NewsSettings, after: NewsSettings) =
        update { it.edited(before, after, System.currentTimeMillis()) }

    var aiOn: Boolean
        get() = read("briefing-ai") == "on"
        set(value) = write("briefing-ai", if (value) "on" else "off")

    var guardianKey: String
        get() = read("briefing-guardian-key")?.let { runCatching { cipher.decrypt(it) }.getOrNull() }.orEmpty()
        set(value) = write("briefing-guardian-key", if (value.isBlank()) "" else cipher.encrypt(value))

    var latest: DailyBriefing?
        get() = DailyBriefing.fromJson(read("briefing.json"))
        set(value) = write("briefing.json", value?.toJson().orEmpty())

    var history
        get() = historyFromJson(read("briefing-history.json"))
        set(value) = write("briefing-history.json", historyToJson(value))
}

/** Made when asked; the computer delivers nothing on a schedule. */
@Composable
internal fun DailyBriefingPage(config: DesktopConfig, shared: TaskList, snapshot: PhoneSnapshot?) {
    val store = remember { DesktopBriefingStore() }
    var briefing by remember { mutableStateOf(store.latest) }
    var settings by remember { mutableStateOf(store.settings) }
    var aiOn by remember { mutableStateOf(store.aiOn) }
    var sources by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // A sync may bring settings and nothing else.
    val changed by DesktopBriefingStore.changes.collectAsState()
    LaunchedEffect(changed) { settings = store.settings }

    fun refresh() {
        busy = true
        problem = null
        scope.launch {
            try {
                briefing = withContext(Dispatchers.IO) {
                    val now = Instant.now()
                    val zone = ZoneId.systemDefault()
                    val mine = agenda(
                        shared.tasks, snapshot?.calendar.orEmpty(), config.workHours.including(shared.hourSets),
                        snapshot?.busyTime().orEmpty(), now, zone,
                    )
                    val model = if (aiOn && config.ai.ready) {
                        runCatching { config.ai.provider(readTimeoutMs = 90_000) }
                            .getOrElse { failure -> AiProvider { _, _ -> throw failure } }
                    } else null
                    val reader = webReader(
                        HttpDownload, store.guardianKey, now,
                        weekly = now.atZone(zone).dayOfWeek == settings.weeklyDay,
                    )
                    val made = makeBriefing(settings, mine, reader, store.history, model, now, zone)
                    store.history = made.history
                    store.latest = made.briefing
                    made.briefing
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = refreshProblem(e)
            }
            busy = false
        }
    }

    Column(Modifier.verticalScroll(rememberScrollState()).widthIn(max = 720.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(Page.BRIEFING.label, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { sources = !sources }) { Text(if (sources) "‹ Briefing" else "Sources") }
        }
        if (sources) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(aiOn, { aiOn = it; store.aiOn = it })
                Text("AI themes")
            }
            NewsSettingsView(
                settings,
                onChange = { store.edit(settings, it); settings = store.settings },
                guardianKey = remember { store.guardianKey },
                onGuardianKey = { store.guardianKey = it },
                delivery = false,
            )
        } else if (briefing == null) {
            // The shared view's empty state explains its button; here there is only the state and the button.
            Text("No briefing yet", Modifier.padding(vertical = 12.dp))
            Button(onClick = ::refresh, enabled = !busy) { Text(if (busy) "Loading" else "Make briefing") }
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        } else {
            DailyBriefingView(briefing, busy, ::refresh, problem = problem)
        }
    }
}
