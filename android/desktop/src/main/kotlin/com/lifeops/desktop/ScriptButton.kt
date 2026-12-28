package com.lifeops.desktop

import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import com.lifeops.briefing.scheduling.readScript
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.IOException

/** "Script": picks a file with the system's file dialog. */
@Composable
internal fun ScriptButton(onPicked: (String, ByteArray?) -> Unit) {
    OutlinedButton(onClick = {
        val dialog = FileDialog(null as Frame?, "Script", FileDialog.LOAD)
        dialog.isVisible = true
        val file = dialog.file?.let { File(dialog.directory, it) }
        dialog.dispose()
        if (file != null) {
            val bytes = try {
                file.inputStream().use { it.readScript() }
            } catch (e: IOException) {
                null
            }
            onPicked(file.name, bytes)
        }
    }) { Text("Script") }
}
