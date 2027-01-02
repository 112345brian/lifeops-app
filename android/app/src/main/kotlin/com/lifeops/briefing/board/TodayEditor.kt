package com.lifeops.briefing.board

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Which parts Today shows and in what order. Each change is kept as it is made. */
@Composable
fun TodayEditor(board: Board, onChange: (Board) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val places = remember { BoardStore.places(context).map { it.name }.ifEmpty { listOf("Home") } }
    // Fields keep their own text, so they are made again when parts change places.
    var generation by remember { mutableIntStateOf(0) }

    // What a removal or a reset took away, until the next change.
    var undo by remember { mutableStateOf<Board?>(null) }

    fun save(scenes: List<Scene>) {
        undo = null
        val next = board.copy(scenes = scenes)
        BoardStore.saveToday(context, next)
        onChange(next)
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.statusBarsPadding().navigationBarsPadding().imePadding()) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Edit Overview", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    undo?.let { before ->
                        TextButton(onClick = { generation++; save(before.scenes) }) { Text("Undo") }
                    }
                    TextButton(onClick = onClose) { Text("Done") }
                }
              Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                  verticalArrangement = Arrangement.spacedBy(8.dp)) {
                key(generation) {
                    board.scenes.forEachIndexed { index, scene ->
                        Part(
                            scene, places, index, board.scenes.lastIndex,
                            onChange = { save(board.scenes.replaced(index, it)) },
                            onMove = { by -> generation++; save(board.scenes.moved(index, by)) },
                            onRemove = {
                                generation++
                                save(board.scenes.filterIndexed { i, _ -> i != index })
                                undo = board
                            },
                        )
                        HorizontalDivider()
                    }
                }
                AddPart { kind ->
                    generation++
                    save(board.scenes + Scene(kind.todayLabel, blocks = listOf(Block(kind.start()))))
                }
                TextButton(onClick = {
                    generation++
                    undo = board
                    BoardStore.resetToday(context)
                    onChange(BoardStore.today(context))
                }) { Text("Reset to default") }
              }
            }
        }
    }
}

/** What is likely wanted on Today; the rest is behind "More". */
private val COMMON = listOf(
    BlockKind.AGENDA, BlockKind.TASKS, BlockKind.HABITS, BlockKind.MONEY, BlockKind.GYM, BlockKind.COMING_UP,
)

/** Today's names for them, where a widget's would mislead. */
private val BlockKind.todayLabel: String
    get() = when (this) {
        BlockKind.TASKS -> "Filtered tasks"
        BlockKind.HABITS -> "Routines"
        else -> label
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddPart(add: (BlockKind) -> Unit) {
    var more by rememberSaveable { mutableStateOf(false) }
    Text("Add a block", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        (if (more) COMMON + (BlockKind.entries - COMMON.toSet()) else COMMON).forEach { kind ->
            FilterChip(false, { add(kind) }, label = { Text(kind.todayLabel) })
        }
        TextButton(onClick = { more = !more }) { Text(if (more) "Less" else "More") }
    }
}

@Composable
private fun Part(
    scene: Scene,
    places: List<String>,
    index: Int,
    last: Int,
    onChange: (Scene) -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val block = scene.blocks.firstOrNull() ?: return
    val name = block.title.ifBlank { scene.name }
    fun set(next: Block) = onChange(scene.copy(blocks = scene.blocks.replaced(0, next)))
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { open = !open }, Modifier.weight(1f)) {
                Text(if (open) "▾  $name" else "▸  $name", Modifier.fillMaxWidth())
            }
            TextButton(onClick = { onMove(-1) }, enabled = index > 0) {
                Text("↑", Modifier.semantics { contentDescription = "Move $name up" })
            }
            TextButton(onClick = { onMove(1) }, enabled = index < last) {
                Text("↓", Modifier.semantics { contentDescription = "Move $name down" })
            }
            Switch(scene.enabled, { onChange(scene.copy(enabled = it)) },
                Modifier.semantics { contentDescription = "Show $name" })
        }
        if (!open) return@Column
        StringField("Heading", block.title, { set(block.copy(title = it)) })
        BlockFields(block, places, ::set, onToday = true)
        ConditionEditor(block.showIf, places, "Always") { set(block.copy(showIf = it)) }
        TextButton(onClick = onRemove) { Text("Remove") }
    }
}
