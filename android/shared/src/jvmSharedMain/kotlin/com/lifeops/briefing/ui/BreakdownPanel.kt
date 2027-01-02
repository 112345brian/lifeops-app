package com.lifeops.briefing.ui

import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilterChip
import com.lifeops.briefing.STEPS
import com.lifeops.briefing.ai.draftMinutes
import com.lifeops.briefing.ai.draftTotal
import com.lifeops.briefing.ai.keyed
import com.lifeops.briefing.ai.moved
import com.lifeops.briefing.ai.namedDraft
import com.lifeops.briefing.ai.outline
import com.lifeops.briefing.ai.withStep
import com.lifeops.briefing.ai.withoutBranch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import kotlin.math.abs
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

private const val MAX_INDENT = 4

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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProposalReview(task: SyncTask, proposal: Proposal, actions: BreakdownActions) {
    if (proposal.shape == TOTAL) {
        TotalReview(proposal, actions)
        return
    }
    // A total the user gave is kept unless they take Claude's.
    var keep by remember { mutableStateOf(!task.estimateGuessed) }
    val tree = proposal.shape == STEPS
    var steps by remember { mutableStateOf(keyed(proposal.steps)) }
    // What is in each minutes field; blank is no estimate.
    var typed by remember {
        mutableStateOf(steps.associate { it.id to if (it.minutes > 0) "${it.minutes}" else "" })
    }
    var answer by remember { mutableStateOf("") }
    val edited = steps.map { step ->
        step.copy(name = step.name.trim(), minutes = typed[step.id].orEmpty().trim().toLongOrNull()?.takeIf { it in 1..100_000 } ?: 0)
    }
    // Counted items each need a time; a step of a list may share its parent's.
    val kept = namedDraft(edited).filter { tree || it.minutes > 0 }
    // A blank name must not take its parts with it unnoticed.
    val ready = kept.isNotEmpty() && edited.none { node -> node.name.isEmpty() && edited.any { it.parent == node.id } }
    val fitted = draftMinutes(task, kept, keep)
    val parents = steps.mapTo(mutableSetOf()) { it.parent }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (kept.isNotEmpty()) {
            val mine = acceptedTotal(task)
            val drafted = draftTotal(kept, draftMinutes(task, kept, false)) * 60_000
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = keep, onClick = { keep = true }, label = {
                    Text("${if (task.estimateGuessed) "Default" else "Yours"} ${durationWords(mine)}")
                })
                FilterChip(selected = !keep, onClick = { keep = false }, label = {
                    Text("Claude ~${durationWords(drafted)}")
                })
            }
            if (!task.estimateGuessed && drafted != mine) {
                Text("Draft ${durationWords(abs(drafted - mine))} ${if (drafted > mine) "over" else "under"}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            // More steps than the total has room for.
            val needed = draftTotal(kept, fitted) * 60_000
            if (keep && needed > mine) {
                Text("Needs ${durationWords(needed)}", style = MaterialTheme.typography.bodySmall)
            }
        }
        outline(steps).forEach { (step, depth) ->
            key(step.id) {
                val text = typed[step.id].orEmpty()
                val share = fitted[step.id]
                // Deeper than this keeps the same indent, so that a phone has room for the fields.
                Column(Modifier.padding(start = 16.dp * minOf(depth, MAX_INDENT))) {
                    // The name has its own row and wraps, so all of it can be read.
                    OutlinedTextField(step.name, { name ->
                        steps = steps.map { if (it.id == step.id) it.copy(name = name.replace("\n", " ")) else it }
                    }, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        val guess = step.claude > 0 && text == "${step.claude}"
                        OutlinedTextField(text, { typed = typed + (step.id to it) }, singleLine = true,
                            label = { Text(if (guess) "Min (guess)" else "Min") }, modifier = Modifier.width(120.dp))
                        // What it comes to, where the field does not say: a share, a fitted figure or a sum.
                        if (share != null && (keep || text.isBlank() || step.id in parents)) {
                            Text("→ ${if (text.isBlank()) "~" else ""}${durationWords(share * 60_000)}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.weight(1f))
                        if (tree) StepMenu(
                            step.name,
                            add = {
                                steps = withStep(steps, step.id)
                            },
                            move = { steps = moved(steps, step.id, it) },
                        )
                        IconButton(onClick = { steps = withoutBranch(steps, step.id) }) {
                            Icon(Icons.Default.Close, contentDescription = "Remove ${step.name}".trim())
                        }
                    }
                    if (step.why.isNotEmpty()) Text(step.why, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        TextButton(onClick = { steps = withStep(steps, "") }) { Text("Add step") }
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
            TextButton(enabled = ready, onClick = { actions.accept(proposal, kept, keep) }) { Text("Accept") }
            TextButton(onClick = { actions.reject(proposal) }) { Text("Reject") }
        }
    }
}

@Composable
private fun StepMenu(name: String, add: () -> Unit, move: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = "More for $name".trim())
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Add subtask") }, onClick = { open = false; add() })
            DropdownMenuItem(text = { Text("Move up") }, onClick = { open = false; move(-1) })
            DropdownMenuItem(text = { Text("Move down") }, onClick = { open = false; move(1) })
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
