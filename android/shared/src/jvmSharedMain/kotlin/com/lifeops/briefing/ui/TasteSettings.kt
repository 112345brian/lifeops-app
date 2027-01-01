package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.taste.choices
import com.lifeops.briefing.taste.forgetting
import com.lifeops.briefing.taste.profile

/** The taste profile in [settings], in plain words, and the button that forgets it. */
@Composable
fun TasteSettings(settings: Map<String, String>, write: (Map<String, String>) -> Unit, modifier: Modifier = Modifier) {
    val made = choices(settings)
    Column(modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("What you usually do first", style = MaterialTheme.typography.titleMedium)
        Text(
            "Learned from how you reorder tasks. Suggested task orders follow it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val lines = profile(made)
        if (lines.isEmpty()) {
            Text(if (made.isEmpty()) "Nothing learned yet." else "Still learning. Keep reordering tasks.")
        }
        lines.forEach { Text(it) }
        if (made.isNotEmpty()) TextButton(onClick = { write(forgetting(settings)) }) { Text("Forget this") }
    }
}
