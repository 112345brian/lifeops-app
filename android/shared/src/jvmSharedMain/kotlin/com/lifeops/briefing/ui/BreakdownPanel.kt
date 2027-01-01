package com.lifeops.briefing.ui

import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilterChip
import com.lifeops.briefing.attach.fittedMinutes
import com.lifeops.briefing.attach.TOTAL
import com.lifeops.briefing.acceptedTotal
import com.lifeops.briefing.sync.SyncTask
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.attach.Attachment
import com.lifeops.briefing.attach.Proposal
import com.lifeops.briefing.attach.ProposalState
import com.lifeops.briefing.attach.ProposedStep
import com.lifeops.briefing.attach.cleanLink
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.sync.ASK_SILENCE_MS
import com.lifeops.briefing.sync.Ask
import com.lifeops.briefing.sync.AskState
import com.lifeops.briefing.sync.AskStatus
import com.lifeops.briefing.sync.askLine

/** The line under "Break down", and whether it is bad news. Null when there is nothing to say. */
data class BreakdownStatus(val text: String, val bad: Boolean)

fun breakdownStatus(ask: Ask?, status: AskStatus?, now: Long, watcherRunning: Boolean = true): BreakdownStatus? = when {
    ask == null || now - ask.at > 24 * 60 * 60_000L -> null
    // The proposal itself is the answer.
    status?.state == AskState.ANSWERED -> null
    status == null && !watcherRunning -> BreakdownStatus("Watcher not running on this computer.", true)
    status == null && now - ask.at >= ASK_SILENCE_MS -> BreakdownStatus("Computer off, or watcher not running.", true)
    else -> BreakdownStatus(askLine(ask, status, now), status?.state == AskState.FAILED)
}

/** One attachment as shown; [note] says where it is while it is not there yet. */
data class AttachmentRow(val attachment: Attachment, val note: String? = null)

interface BreakdownActions {
    fun breakDown()
    fun pickFiles()
    fun addLink(url: String)
    fun addNote(text: String)
    fun remove(id: String)
    fun accept(proposal: Proposal, kept: List<ProposedStep>, keepTotal: Boolean)
    fun askTotal()
    fun reject(proposal: Proposal)
}

/** "Break down", what is attached, and the proposal waiting to be reviewed. The same on phone and computer. */
@Composable
fun BreakdownPanel(
    task: SyncTask,
    attachments: List<AttachmentRow>,
    proposal: Proposal?,
    status: BreakdownStatus?,
    /** A few words about an attachment that could not be added. */
    problem: String?,
    actions: BreakdownActions,
) {
    var open by remember { mutableStateOf(false) }
    var entry by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            IconButton(onClick = actions::breakDown) { Icon(FormIcons.Split, contentDescription = "Break down") }
            IconButton(onClick = { open = !open }) {
                Icon(FormIcons.Attach, contentDescription = "Attachments")
            }
            if (attachments.isNotEmpty()) Text("${attachments.size}", Modifier.align(Alignment.CenterVertically))
        }
        if (open) {
            attachments.forEach { row ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(listOfNotNull(row.attachment.label, row.note).joinToString(" · "), Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { actions.remove(row.attachment.id) }) { Text("Remove") }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(entry, { entry = it }, label = { Text("Link or note") }, modifier = Modifier.weight(1f))
                TextButton(enabled = entry.isNotBlank(), onClick = {
                    if (cleanLink(entry) != null) actions.addLink(entry.trim()) else actions.addNote(entry.trim())
                    entry = ""
                }) { Text("Add") }
            }
            TextButton(onClick = actions::pickFiles) { Text("Add file") }
            Text("Stored unencrypted", style = MaterialTheme.typography.bodySmall)
        }
        problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        status?.let {
            Text(it.text, style = MaterialTheme.typography.bodyMedium,
                color = if (it.bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
        proposal?.takeIf { it.state == ProposalState.PENDING }?.let { key(it.id) { ProposalReview(task, it, actions) } }
    }
}

private data class ProposalLine(val name: String, val minutes: String, val why: String, val claude: Long)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProposalReview(task: SyncTask, proposal: Proposal, actions: BreakdownActions) {
    if (proposal.shape == TOTAL) {
        TotalReview(proposal, actions)
        return
    }
    // A total the user gave is kept unless they take Claude's.
    var keep by remember { mutableStateOf(!task.estimateGuessed) }
    var lines by remember { mutableStateOf(proposal.steps.map { ProposalLine(it.name, "${it.minutes}", it.why, it.claude) }) }
    var answer by remember { mutableStateOf("") }
    val kept = lines.mapNotNull { line ->
        val minutes = line.minutes.trim().toLongOrNull()?.takeIf { it in 1..100_000 } ?: return@mapNotNull null
        ProposedStep(line.name.trim(), minutes, line.why, line.claude).takeIf { it.name.isNotEmpty() }
    }
    fun change(index: Int, line: ProposalLine) {
        lines = lines.mapIndexed { i, old -> if (i == index) line else old }
    }
    val fitted = fittedMinutes(task, kept, keep)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (kept.isNotEmpty()) {
            val mine = acceptedTotal(task)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = keep, onClick = { keep = true }, label = {
                    Text("${if (task.estimateGuessed) "Default" else "Yours"} ${durationWords(mine)}")
                })
                FilterChip(selected = !keep, onClick = { keep = false }, label = {
                    Text("Claude ${durationWords(fittedMinutes(task, kept, false).sum() * 60_000)}")
                })
            }
            // More steps than the total has room for.
            if (keep && fitted.sum() * 60_000 > mine) {
                Text("Needs ${durationWords(fitted.sum() * 60_000)}", style = MaterialTheme.typography.bodySmall)
            }
        }
        var shown = 0
        lines.forEachIndexed { index, line ->
            val valid = line.name.isNotBlank() && line.minutes.trim().toLongOrNull()?.let { it in 1..100_000 } == true
            val share = if (valid) fitted.getOrNull(shown++) else null
            // The name has its own row and wraps, so all of it can be read.
            OutlinedTextField(line.name, { change(index, line.copy(name = it.replace("\n", " "))) },
                modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(line.minutes, { change(index, line.copy(minutes = it)) }, singleLine = true,
                    label = { Text("Min") }, modifier = Modifier.width(112.dp))
                if (keep && share != null) Text("→ ${durationWords(share * 60_000)}")
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { lines = lines.filterIndexed { i, _ -> i != index } }) { Text("✕") }
            }
            if (line.why.isNotEmpty()) Text(line.why, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { lines = lines + ProposalLine("", "30", "", 0) }) { Text("Add step") }
        if (proposal.questions.isNotEmpty()) {
            proposal.questions.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            OutlinedTextField(answer, { answer = it }, label = { Text("Answer") }, modifier = Modifier.fillMaxWidth())
            TextButton(enabled = answer.isNotBlank(), onClick = {
                actions.addNote("${proposal.questions.joinToString(" ")} Answer: ${answer.trim()}".take(2000))
                actions.breakDown()
                answer = ""
            }) { Text("Send") }
        }
        Row {
            TextButton(enabled = kept.isNotEmpty(), onClick = { actions.accept(proposal, kept, keep) }) { Text("Accept") }
            TextButton(onClick = { actions.reject(proposal) }) { Text("Reject") }
        }
    }
}

@Composable
private fun TotalReview(proposal: Proposal, actions: BreakdownActions) {
    val step = proposal.steps.firstOrNull() ?: return
    Column {
        Text("Claude ${durationWords(step.minutes * 60_000)}", style = MaterialTheme.typography.titleSmall)
        if (step.why.isNotEmpty()) Text(step.why, style = MaterialTheme.typography.bodySmall)
        Row {
            TextButton(onClick = { actions.accept(proposal, proposal.steps, false) }) { Text("Use") }
            TextButton(onClick = { actions.reject(proposal) }) { Text("Reject") }
        }
    }
}

/** Asks Claude for the task's total; nothing changes until the answer is taken. */
@Composable
fun AskTotal(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = "Ask Claude for a total" }) {
        Text("✨", color = MaterialTheme.colorScheme.primary)
    }
}
