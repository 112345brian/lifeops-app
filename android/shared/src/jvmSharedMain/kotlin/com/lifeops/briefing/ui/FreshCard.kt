package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role

/** For a task a repeating one waits for: whether each repeat gets a new copy of it. */
@Composable
fun FreshCard(fresh: Boolean, onChange: (Boolean) -> Unit) {
    FormCard {
        Row(
            Modifier.fillMaxWidth().toggleable(fresh, role = Role.Switch, onValueChange = onChange),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Fresh each repeat", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(fresh, onCheckedChange = null)
        }
    }
}
