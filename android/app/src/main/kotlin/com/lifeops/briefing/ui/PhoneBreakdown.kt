package com.lifeops.briefing.ui

import com.lifeops.briefing.sync.SyncTask
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.lifeops.briefing.PhoneAsks
import com.lifeops.briefing.PhoneBreakdowns
import com.lifeops.briefing.PhoneCloud
import com.lifeops.briefing.Resources
import com.lifeops.briefing.attach.Proposal
import com.lifeops.briefing.attach.ProposalState
import com.lifeops.briefing.attach.ProposedStep
import com.lifeops.briefing.STEPS
import com.lifeops.briefing.ai.applyDraft
import com.lifeops.briefing.attach.acceptProposal
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.localTasksChanged
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** "Break down" on a task. Claude runs on the computer, so this needs sync. */
@Composable
internal fun PhoneBreakdown(shown: SyncTask, repository: OwnedTaskRepository) {
    val task = shown.id
    val context = LocalContext.current
    if (!PhoneCloud.isOn(context)) return
    val scope = rememberCoroutineScope()
    val resources by PhoneBreakdowns.all(context).collectAsState()
    val asks by PhoneAsks.all(context).collectAsState()
    val last = asks.orEmpty().lastOrNull { it.ask.task == task && it.ask.breakdown }
    var problem by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(last) {
        while (last != null && last.status?.finished != true) {
            now = System.currentTimeMillis()
            delay(10_000)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch { problem = PhoneBreakdowns.addFiles(context, task, uris) }
    }
    val current = resources ?: Resources()
    val actions = object : BreakdownActions {
        override fun breakDown() {
            scope.launch { PhoneAsks.send(context, task, breakdown = true) }
        }
        // Everything is offered; what cannot be read is refused with a reason.
        override fun pickFiles() = picker.launch(arrayOf("*/*"))
        override fun addLink(url: String) = PhoneBreakdowns.addLink(context, task, url)
        override fun addNote(text: String) = PhoneBreakdowns.addNote(context, task, text)
        override fun remove(id: String) = PhoneBreakdowns.remove(context, task, id)
        override fun askTotal() {
            scope.launch { PhoneAsks.send(context, task, breakdown = true, estimate = true) }
        }
        override fun accept(proposal: Proposal, kept: List<ProposedStep>, keepTotal: Boolean) {
            scope.launch {
                try {
                    if (proposal.shape == STEPS) {
                        repository.changeTree { applyDraft(it, task, proposal.id, kept, keepTotal) }
                    } else {
                        repository.change(task) { acceptProposal(it, proposal.shape, kept, keepTotal) }
                    }
                    PhoneBreakdowns.decide(context, proposal, ProposalState.ACCEPTED)
                    problem = null
                    localTasksChanged(context)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    problem = e.message ?: "Could not save"
                }
            }
        }
        override fun reject(proposal: Proposal) = PhoneBreakdowns.decide(context, proposal, ProposalState.REJECTED)
    }
    BreakdownPanel(
        shown,
        current.rows(task), current.proposal(task),
        breakdownStatus(last?.ask, last?.status, maxOf(now, System.currentTimeMillis())), problem, actions,
    )
}
