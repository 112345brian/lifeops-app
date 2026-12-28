package com.lifeops.briefing.ui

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
    fun accept(proposal: Proposal, kept: List<ProposedStep>)
    fun reject(proposal: Proposal)
}

/** "Break down", what is attached, and the proposal waiting to be reviewed. The same on phone and computer. */
@Composable
fun BreakdownPanel(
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
            TextButton(onClick = actions::breakDown) { Text("Break down") }
            TextButton(onClick = { open = !open }) {
                Text(if (attachments.isEmpty()) "Attach" else "Attached (${attachments.size})")
            }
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
        proposal?.takeIf { it.state == ProposalState.PENDING }?.let { key(it.id) { ProposalReview(it, actions) } }
    }
}

private data class ProposalLine(val name: String, val minutes: String, val why: String, val claude: Long)

@Composable
private fun ProposalReview(proposal: Proposal, actions: BreakdownActions) {
    var lines by remember { mutableStateOf(proposal.steps.map { ProposalLine(it.name, "${it.minutes}", it.why, it.claude) }) }
    var answer by remember { mutableStateOf("") }
    val kept = lines.mapNotNull { line ->
        val minutes = line.minutes.trim().toLongOrNull()?.takeIf { it in 1..100_000 } ?: return@mapNotNull null
        ProposedStep(line.name.trim(), minutes, line.why, line.claude).takeIf { it.name.isNotEmpty() }
    }
    fun change(index: Int, line: ProposalLine) {
        lines = lines.mapIndexed { i, old -> if (i == index) line else old }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (lines.isNotEmpty()) {
            Text("Proposed · ${durationWords(kept.sumOf { it.minutes } * 60_000)}", style = MaterialTheme.typography.titleSmall)
        }
        lines.forEachIndexed { index, line ->
            // The name has its own row and wraps, so all of it can be read.
            OutlinedTextField(line.name, { change(index, line.copy(name = it.replace("\n", " "))) },
                modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(line.minutes, { change(index, line.copy(minutes = it)) }, singleLine = true,
                    label = { Text("Min") }, modifier = Modifier.width(112.dp))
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
            TextButton(enabled = kept.isNotEmpty(), onClick = { actions.accept(proposal, kept) }) { Text("Accept") }
            TextButton(onClick = { actions.reject(proposal) }) { Text("Reject") }
        }
    }
}
