package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.ai.OrderProposal
import com.lifeops.briefing.ai.orderStamp
import com.lifeops.briefing.sync.SyncTask
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Propose order": [ask] gets a proposal for the tasks as [listed] now, off the
 * main thread. Only [decide] changes anything, and one worked out from tasks
 * since changed cannot be accepted.
 */
@Composable
fun ProposeOrder(
    listed: List<SyncTask>,
    ask: (List<SyncTask>) -> OrderProposal?,
    decide: (OrderProposal, accepted: Boolean) -> Unit,
) {
    var asking by remember { mutableStateOf(false) }
    var proposal by remember { mutableStateOf<OrderProposal?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val now by rememberUpdatedState(listed)
    // With fewer than two tasks there is no order to propose, so nothing is offered.
    if (listed.size > 1) TextButton(enabled = !asking, onClick = {
        asking = true
        failed = null
        val given = now
        scope.launch {
            try {
                proposal = withContext(Dispatchers.IO) { ask(given) }
                if (proposal == null) failed = "No order proposed"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = e.message ?: "No order proposed"
            } finally {
                asking = false
            }
        }
    }) { Text(if (asking) "Proposing…" else "Propose order") }
    failed?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    proposal?.let { offered ->
        val stale = offered.stamp != orderStamp(listed)
        val titles = listed.associate { it.id to it.title }
        val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.US).withZone(ZoneId.systemDefault())
        AlertDialog(
            // Closed without an answer: nothing changed, nothing learned.
            onDismissRequest = { proposal = null },
            title = { Text("Proposed order") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    offered.cannotFit.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (stale) Text("Out of date", color = MaterialTheme.colorScheme.error)
                    if (offered.changes.isEmpty()) Text("No change")
                    offered.order.forEachIndexed { index, id -> Text("${index + 1}. ${titles[id].orEmpty()}") }
                    if (offered.today.isNotEmpty()) Text("Today", style = MaterialTheme.typography.titleMedium)
                    offered.today.forEach { (id, span) ->
                        Text("${clock.format(span.start)} – ${clock.format(span.end)}  ${titles[id].orEmpty()}")
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !stale && offered.changes.isNotEmpty(), onClick = {
                    proposal = null
                    decide(offered, true)
                }) { Text("Accept") }
            },
            dismissButton = {
                TextButton(onClick = {
                    proposal = null
                    if (!stale && offered.changes.isNotEmpty()) decide(offered, false)
                }) { Text("Deny") }
            },
        )
    }
}
