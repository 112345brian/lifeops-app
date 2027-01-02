package com.lifeops.briefing.daily

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.ui.ClockButton
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

@Composable
private fun Heading(text: String) {
    Spacer(Modifier.height(20.dp))
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun LinkLine(text: String, url: String) {
    val handler = LocalUriHandler.current
    Text(
        text,
        Modifier.fillMaxWidth().clickable { runCatching { handler.openUri(url) } }
            .heightIn(min = 48.dp).wrapContentHeight().padding(vertical = 4.dp),
        style = MaterialTheme.typography.bodyMedium,
        // primary is the text's own colour in the light theme.
        color = MaterialTheme.colorScheme.secondary,
        textDecoration = TextDecoration.Underline,
    )
}

@Composable
private fun Digest(digest: NewsDigest) {
    Note(digest.countLine())
    digest.stories.forEach { story ->
        Column(Modifier.padding(top = 12.dp)) {
            Text(story.title, style = MaterialTheme.typography.titleSmall)
            story.synthesis?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            story.links.forEach { LinkLine("${it.outlet}: ${it.title}", it.url) }
        }
    }
    if (digest.notable.isNotEmpty()) {
        Heading("Notable")
        digest.notable.forEach {
            val kind = if (it.kind == "link") "" else "${it.kind.replaceFirstChar(Char::uppercase)}: "
            LinkLine("$kind${it.link.title} (${it.link.outlet})", it.link.url)
        }
    }
}

/** "Friday, January 1"; whatever is not a date is shown as it is. */
private fun dayWords(date: String) = runCatching {
    LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US))
}.getOrDefault(date)

/** The whole briefing; the caller scrolls it. */
@Composable
fun DailyBriefingView(
    briefing: DailyBriefing?, busy: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier,
    /** Why the last refresh failed; see [refreshProblem]. */
    problem: String? = null,
) {
    Column(modifier.fillMaxWidth()) {
        Button(onClick = onRefresh, enabled = !busy) { Text(if (busy) "Loading" else "Refresh") }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (briefing == null) {
            Note("No briefing yet. Refresh reads your sources and makes one.")
            return@Column
        }
        Note(dayWords(briefing.date))
        listOf("Today" to briefing.agenda.today, "This week" to briefing.agenda.week, "Habits due" to briefing.agenda.habits)
            .filter { it.second.isNotEmpty() }
            .forEach { (title, lines) ->
                Heading(title)
                lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        briefing.weekly?.let {
            Heading("The week's news")
            Digest(it)
        }
        Heading("News")
        if (briefing.news.countLine().isEmpty()) Note("No news from the last 36 hours") else Digest(briefing.news)
        Spacer(Modifier.height(12.dp))
        if (briefing.failed.isNotEmpty()) Note("Couldn't load: ${briefing.failed.joinToString(", ")}")
        briefing.aiProblem?.let { Note("AI grouping unavailable: $it") }
        val shown = listOfNotNull(briefing.news, briefing.weekly)
        fun quotes(outlet: String) =
            shown.any { d -> d.stories.any { outlet in it.sources } || d.notable.any { it.link.outlet == outlet } }
        if (quotes("Wikipedia")) {
            LinkLine(
                "Wikipedia text: Portal:Current events, CC BY-SA 4.0",
                "https://en.wikipedia.org/wiki/Portal:Current_events",
            )
        }
        if (quotes("Kagi News")) {
            LinkLine("Kagi News: AI-written summaries, CC BY-NC 4.0", "https://news.kagi.com")
        }
    }
}

@Composable
private fun Toggle(title: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = set).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null)
    }
}

/** Sources, feeds and times. [delivery] is false where nothing is delivered on a schedule. */
@Composable
fun NewsSettingsView(
    settings: NewsSettings,
    onChange: (NewsSettings) -> Unit,
    guardianKey: String,
    onGuardianKey: (String) -> Unit,
    delivery: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (delivery) {
            Toggle("Deliver daily", settings.deliver) { onChange(settings.copy(deliver = it)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Time")
                ClockButton(LocalTime.of(settings.minuteOfDay / 60, settings.minuteOfDay % 60)) {
                    onChange(settings.copy(minuteOfDay = it.hour * 60 + it.minute))
                }
            }
        }
        Toggle("Sync news settings", settings.syncOn) { onChange(settings.copy(syncOn = it)) }
        TextButton(onClick = { onChange(settings.copy(weeklyDay = settings.weeklyDay.plus(1))) }) {
            Text("Weekly roundup: ${settings.weeklyDay.getDisplayName(TextStyle.FULL, Locale.US)}")
        }
        Heading("Sources")
        settings.sources().forEach { source ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Toggle(source.name, source.on) { onChange(settings.switched(source.id, it)) }
                }
                if (source.added) TextButton(onClick = { onChange(settings.removed(source.id)) }) { Text("Remove") }
            }
        }
        val shared = settings.widgetSources
        Toggle("Widgets use the briefing's sources", shared == null) { same ->
            onChange(settings.copy(widgetSources = if (same) null else settings.widgetFeeds().map { it.id }.toSet()))
        }
        TextButton(onClick = { onChange(settings.copy(widgetSources = setOf("kagi"))) }) {
            Text("Widgets: Kagi News only")
        }
        if (shared != null) settings.sources().forEach { source ->
            Toggle("In widgets: ${source.name}", source.id in shared) { on ->
                onChange(settings.copy(widgetSources = if (on) shared + source.id else shared - source.id))
            }
        }
        Note("Kagi News: AI-written summaries, CC BY-NC 4.0")
        var key by remember(guardianKey) { mutableStateOf(guardianKey) }
        OutlinedTextField(
            key, { key = it; onGuardianKey(it.trim()) }, Modifier.fillMaxWidth(),
            label = { Text("Guardian API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
        )
        var address by remember { mutableStateOf("") }
        var name by remember { mutableStateOf("") }
        var refused by remember { mutableStateOf(false) }
        Heading("Add a feed")
        OutlinedTextField(address, { address = it; refused = false }, Modifier.fillMaxWidth(), label = { Text("RSS or Atom address") }, singleLine = true, isError = refused)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
        Button(enabled = address.isNotBlank(), onClick = {
            val added = settings.withFeed(address, name)
            if (added == null) {
                refused = true
            } else {
                onChange(added)
                address = ""
                name = ""
            }
        }) { Text("Add") }
        if (refused) Note("Not a new web address")
        var word by remember { mutableStateOf("") }
        Heading("Muted words")
        settings.muted.sorted().forEach { muted ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(muted, Modifier.weight(1f))
                TextButton(onClick = { onChange(settings.unmute(muted)) }) { Text("Remove") }
            }
        }
        OutlinedTextField(word, { word = it }, Modifier.fillMaxWidth(), label = { Text("Word or phrase") }, singleLine = true)
        Button(enabled = word.isNotBlank(), onClick = {
            onChange(settings.mute(word))
            word = ""
        }) { Text("Mute") }
    }
}

