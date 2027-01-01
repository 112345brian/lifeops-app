package com.lifeops.desktop

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/** A change that could not be saved; [retry] tries it again, where that is safe. */
class Unsaved(val message: String, val retry: (() -> Unit)?)

@Composable
internal fun UnsavedLines(unsaved: List<Unsaved>, onDismiss: (Unsaved) -> Unit) {
    unsaved.forEach { failed ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(failed.message, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
            failed.retry?.let { retry ->
                IconButton(onClick = { onDismiss(failed); retry() }) { Icon(Icons.Default.Refresh, contentDescription = "Try again") }
            }
            IconButton(onClick = { onDismiss(failed) }) { Icon(Icons.Default.Close, contentDescription = "Dismiss") }
        }
    }
}
