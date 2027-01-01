package com.lifeops.briefing.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lifeops.briefing.data.Recurrence
import kotlin.math.roundToInt

/* Pieces of the item panel that the phone and the computer draw alike. */

/** The state of the task, above its title. */
@Composable
fun StatusPill(text: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.extraLarge) {
        Text(text, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
    }
}

/** The overflow menu. [autoIgnore] is null where the task does not repeat. Delete asks first. */
@Composable
fun PanelMenu(autoIgnore: Boolean?, onAutoIgnore: (Boolean) -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, Modifier.semantics { contentDescription = "More actions" }) { Text("\u22EE") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Duplicate") }, onClick = { open = false; onDuplicate() })
            if (autoIgnore != null) DropdownMenuItem(
                text = { Text(if (autoIgnore) "Turn auto-ignore off" else "Turn auto-ignore on") },
                onClick = { open = false; onAutoIgnore(!autoIgnore) },
            )
            DropdownMenuItem(text = { Text("Delete task") }, onClick = { open = false; confirming = true })
        }
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("Delete this task?") },
        text = { Text("It and its logged progress will be removed.") },
        confirmButton = { TextButton(onClick = { confirming = false; onDelete() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Keep") } },
    )
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** Fixed schedule or counted from done, and for the latter when the next one can be started.
 * Without a due date ([dated] false) every repeat counts from done and waits for its day. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HabitChoices(
    rule: Recurrence, start: NextStart, dated: Boolean, offerNotBefore: Boolean,
    onAfterDone: (Boolean) -> Unit, onStart: (NextStart) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (dated) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !rule.afterDone, onClick = { onAfterDone(false) }, label = { Text("On schedule") })
            FilterChip(selected = rule.afterDone, onClick = { onAfterDone(true) }, label = { Text("After done") })
        }
        if (dated && !rule.afterDone) return@Column
        Text(habitSentence(rule, start, dated), style = MaterialTheme.typography.bodySmall)
        if (dated) {
            Text("Next one can be started", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = start == NextStart.NEXT_DAY, onClick = { onStart(NextStart.NEXT_DAY) },
                    label = { Text("From the next day") })
                if (offerNotBefore) FilterChip(selected = start == NextStart.NOT_BEFORE,
                    onClick = { onStart(NextStart.NOT_BEFORE) }, label = { Text(notBeforeLabel(rule)) })
            }
        }
    }
}

/** The phone's panel: a drawer from the bottom. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDrawer(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        content()
    }
}

/** The computer's panel: 340 wide, over whatever is open, moved by its top edge. */
@Composable
fun FloatingPanel(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var moved by remember { mutableStateOf(Offset.Zero) }
        Surface(
            Modifier.offset { IntOffset(moved.x.roundToInt(), moved.y.roundToInt()) }.width(340.dp).padding(vertical = 24.dp),
            shape = MaterialTheme.shapes.large, shadowElevation = 8.dp,
        ) {
            Column {
                Box(Modifier.fillMaxWidth().height(16.dp).pointerInput(Unit) {
                    detectDragGestures { change, by -> change.consume(); moved += by }
                }, contentAlignment = Alignment.Center) {
                    Surface(Modifier.width(32.dp).height(4.dp), color = MaterialTheme.colorScheme.outlineVariant,
                        shape = MaterialTheme.shapes.extraSmall) {}
                }
                content()
            }
        }
    }
}
