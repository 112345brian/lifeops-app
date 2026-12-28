package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.ai.RefreshState

/** The Refresh button, with a spinner while it runs and the reason when it failed. */
@Composable
fun RefreshControl(state: RefreshState, onRefresh: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state is RefreshState.Failed) {
            // Gives way to the button when the reason is long.
            Text(state.why, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
        }
        if (state == RefreshState.Running) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        TextButton(onClick = onRefresh, enabled = state != RefreshState.Running) { Text("Refresh") }
    }
}
