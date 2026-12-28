package com.lifeops.briefing.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.ai.AiKind
import com.lifeops.briefing.ai.DEFAULT_ANTHROPIC_MODEL
import com.lifeops.briefing.ai.DEFAULT_OPENAI_BASE_URL
import com.lifeops.briefing.ai.safeAiAddress

/** The model Refresh and the weekly digest ask, with its own Save. */
@Composable
internal fun AiConnection(expanded: Boolean, onToggle: () -> Unit) {
    val context = LocalContext.current
    var stored by remember { mutableStateOf(WidgetConfigStore.getAiSettings(context)) }
    var ai by remember { mutableStateOf(stored) }
    Connection("AI model", stored.ready, expanded, onToggle) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(AiKind.ANTHROPIC to "Anthropic", AiKind.OPENAI to "OpenAI-compatible").forEach { (kind, name) ->
                FilterChip(selected = ai.kind == kind, onClick = { ai = ai.copy(kind = kind) }, label = { Text(name) })
            }
        }
        if (ai.kind == AiKind.ANTHROPIC) {
            Field("API key", ai.anthropicKey, { ai = ai.copy(anthropicKey = it) }, secret = true)
            Field("Model", ai.anthropicModel, { ai = ai.copy(anthropicModel = it) }, help = DEFAULT_ANTHROPIC_MODEL)
        } else {
            Field("API key", ai.openAiKey, { ai = ai.copy(openAiKey = it) }, secret = true)
            Field("Address", ai.openAiBaseUrl, { ai = ai.copy(openAiBaseUrl = it) },
                help = DEFAULT_OPENAI_BASE_URL, keyboard = KeyboardType.Uri)
            Field("Model", ai.openAiModel, { ai = ai.copy(openAiModel = it) })
        }
        if (ai != stored) {
            Button(onClick = {
                val address = ai.openAiBaseUrl.trim()
                if (address.isNotEmpty() && safeAiAddress(address) == null) {
                    Toast.makeText(context, "Address must start with https://", Toast.LENGTH_LONG).show()
                } else {
                    val trimmed = ai.copy(
                        anthropicKey = ai.anthropicKey.trim(), anthropicModel = ai.anthropicModel.trim(),
                        openAiKey = ai.openAiKey.trim(), openAiBaseUrl = address, openAiModel = ai.openAiModel.trim(),
                    )
                    WidgetConfigStore.saveAiSettings(context, trimmed)
                    ai = trimmed
                    stored = trimmed
                    Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
                }
            }) { Text("Save") }
        }
    }
}
