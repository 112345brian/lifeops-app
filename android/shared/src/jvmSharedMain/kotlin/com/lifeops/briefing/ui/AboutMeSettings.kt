package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.ai.ABOUT_KEY
import com.lifeops.briefing.ai.ABOUT_MAX
import com.lifeops.briefing.ai.aboutText
import com.lifeops.briefing.ai.cleanAbout

/** "About me", read by whatever plans the user's work. Saved on Save, and on leaving the page. */
@Composable
fun AboutMeSettings(settings: Map<String, String>, write: (Map<String, String>) -> Unit, modifier: Modifier = Modifier) {
    val saved = aboutText(settings)
    // Keyed on what is saved, so that a change from another device shows.
    var typed by remember(saved) { mutableStateOf(saved) }
    val save = rememberUpdatedState {
        if (cleanAbout(typed) != saved) write(mapOf(ABOUT_KEY to cleanAbout(typed)))
    }
    DisposableEffect(Unit) { onDispose { save.value() } }
    Column(modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("About me", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            typed, { typed = it.take(ABOUT_MAX) }, Modifier.fillMaxWidth(),
            placeholder = { Text("What you do, what matters, when you work best") }, minLines = 3,
        )
        if (cleanAbout(typed) != saved) TextButton(onClick = { save.value() }) { Text("Save") }
    }
}
