package com.lifeops.desktop

import com.lifeops.briefing.sync.SyncTask
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import com.lifeops.briefing.attach.Attachment
import com.lifeops.briefing.attach.Proposal
import com.lifeops.briefing.attach.cleanLink
import com.lifeops.briefing.ui.AttachmentRow
import com.lifeops.briefing.ui.BreakdownActions
import com.lifeops.briefing.ui.BreakdownPanel
import com.lifeops.briefing.ui.BreakdownStatus
import com.lifeops.briefing.ui.breakdownStatus
import java.awt.FileDialog
import java.awt.Frame
import java.awt.datatransfer.DataFlavor
import java.io.File

/** What the window shows about attachments and proposals, read from disk. */
data class DesktopBreakdowns(
    val attachments: Map<String, List<Attachment>> = emptyMap(),
    /** Tasks with a file still on its way from the phone. */
    val pending: Set<String> = emptySet(),
    val proposals: Map<String, Proposal> = emptyMap(),
    val statuses: Map<String, BreakdownStatus> = emptyMap(),
)

fun loadBreakdowns(dir: File, now: Long): DesktopBreakdowns {
    val store = AttachmentStore(dir)
    val attachments = store.all().groupBy { it.task }
    val answers = loadStatuses(dir).associateBy { it.id }
    val running = watcherRunning(dir)
    val statuses = readAsks(dir).filter { it.breakdown && it.task != null }.sortedBy { it.at }.associateBy { it.task!! }
        .mapNotNull { (task, ask) -> breakdownStatus(ask, answers[ask.id], now, running)?.let { task to it } }.toMap()
    return DesktopBreakdowns(
        attachments, attachments.keys.filter(store::pending).toSet(), store.proposals().associateBy { it.task }, statuses,
    )
}

/** [problem] is the task whose last file could not be attached, and why. */
class DesktopBreakdownHost(
    val data: DesktopBreakdowns,
    val actions: (String) -> BreakdownActions,
    val addFiles: (String, List<File>) -> Unit,
    val problem: Pair<String, String>? = null,
)

@Composable
fun DesktopBreakdown(shown: SyncTask, host: DesktopBreakdownHost) {
    val task = shown.id
    val data = host.data
    BreakdownPanel(
        shown,
        data.attachments[task].orEmpty()
            .map { AttachmentRow(it, "Arriving".takeIf { _ -> task in data.pending && it.size > 0 }) },
        data.proposals[task], data.statuses[task], host.problem?.takeIf { it.first == task }?.second, host.actions(task),
    )
}

/** Blocks until the dialog closes. */
fun chooseFiles(): List<File> {
    val dialog = FileDialog(null as Frame?, "Attach", FileDialog.LOAD)
    dialog.isMultipleMode = true
    dialog.isVisible = true
    return dialog.files.toList()
}

/** Files or a link dropped on a task are attached to it. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun attachmentDrop(task: String, host: DesktopBreakdownHost): Modifier {
    val latest by rememberUpdatedState(host)
    val target = remember(task) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val dropped = event.awtTransferable
                if (dropped.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    val files = (dropped.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<File>()
                    latest.addFiles(task, files)
                    return true
                }
                val link = (dropped.getTransferData(DataFlavor.stringFlavor) as? String)?.let(::cleanLink) ?: return false
                latest.actions(task).addLink(link)
                return true
            }
        }
    }
    return Modifier.dragAndDropTarget(
        shouldStartDragAndDrop = {
            it.awtTransferable.run {
                isDataFlavorSupported(DataFlavor.javaFileListFlavor) || isDataFlavorSupported(DataFlavor.stringFlavor)
            }
        },
        target = target,
    )
}
