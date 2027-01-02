package com.lifeops.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lifeops.briefing.board.WIDGETS_FILE_TEMPLATE
import com.lifeops.briefing.board.readBoards
import java.awt.Desktop
import java.io.File

/** What the file says now, in words; a mistake in it is named here and nothing is sent. */
internal fun widgetsStatus(file: File): String = if (!file.isFile) {
    "No file yet. The phone shows the schedules made on it."
} else try {
    val count = readBoards(file.readText()).size
    if (count == 0) "The file has no boards. The phone shows the schedules made on it."
    else "Reads fine: $count ${if (count == 1) "board" else "boards"}. Sent at the next sync."
} catch (e: Exception) {
    "Not sent: ${e.message}"
}

/** Settings for widgets.yaml, which is edited in the user's own editor. */
@Composable
internal fun WidgetsPane(encrypted: Boolean, file: File = File(TaskStore.defaultStateDir(), WIDGETS_FILE)) {
    var looked by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf("") }
    Text("Scheduled widgets")
    Text(file.path, style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = {
        problem = runCatching {
            if (!file.exists()) {
                file.parentFile.mkdirs()
                file.writeText(WIDGETS_FILE_TEMPLATE)
            }
            Desktop.getDesktop().edit(file)
        }.exceptionOrNull()?.let { "Could not open it: open the file above in your editor" }.orEmpty()
        looked++
    }) { Text("Edit file") }
    Text(remember(looked) { widgetsStatus(file) })
    TextButton(onClick = { looked++ }) { Text("Check again") }
    if (!encrypted) {
        Text("Not sent: the sync key does not encrypt. Make a new key under Connections.",
            color = MaterialTheme.colorScheme.error)
    }
    if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
}
