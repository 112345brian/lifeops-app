package com.lifeops.briefing.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.lifeops.briefing.scheduling.readScript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** "Script": picks a file with the system picker. Script files have no one MIME type, so any may be chosen. */
@Composable
internal fun ScriptButton(onPicked: (String, ByteArray?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            var name = ""
            val bytes = withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) name = it.getString(0).orEmpty()
                    }
                    context.contentResolver.openInputStream(uri)?.use { it.readScript() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A provider may fail in its own way; the screen says it could not be read.
                    null
                }
            }
            onPicked(name, bytes)
        }
    }
    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Script") }
}
