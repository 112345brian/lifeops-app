package com.lifeops.briefing.ui

import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/** Whether every word of [query] is somewhere in a task's title, list or notes. */
fun matchesSearch(query: String, title: String, listName: String?, notes: String?): Boolean =
    query.split(Regex("\\s+")).filter { it.isNotEmpty() }.all { word ->
        listOf(title, listName, notes).any { it?.contains(word, ignoreCase = true) == true }
    }

/** Takes the focus when it appears, and again whenever [focus] changes. Esc closes. */
@Composable
fun SearchField(query: String, onQuery: (String) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier, focus: Int = 0) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(focus) { requester.requestFocus() }
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        modifier = modifier.focusRequester(requester).onPreviewKeyEvent {
            if (it.key != Key.Escape) return@onPreviewKeyEvent false
            if (it.type == KeyEventType.KeyDown) onClose()
            true
        },
        placeholder = { Text("Search") },
        singleLine = true,
        trailingIcon = { TextButton(onClick = onClose) { Text("✕") } },
    )
}
