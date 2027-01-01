package com.lifeops.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.ai.AiKind
import com.lifeops.briefing.ai.AiSettings
import com.lifeops.briefing.ai.DEFAULT_ANTHROPIC_MODEL
import com.lifeops.briefing.ai.DEFAULT_OPENAI_BASE_URL
import com.lifeops.briefing.ai.safeAiAddress

private const val LOCAL_PANEL = "http://127.0.0.1:8765"

/** The model Refresh asks. The keys are stored encrypted, like the FlowSavvy token. */
@Composable
internal fun AiSettingsBlock(saved: AiSettings, onSave: (AiSettings) -> Unit) {
    var ai by remember(saved) { mutableStateOf(saved) }
    var problem by remember(saved) { mutableStateOf<String?>(null) }

    @Composable
    fun field(label: String, value: String, placeholder: String = "", secret: Boolean = false, change: (String) -> Unit) {
        OutlinedTextField(value, change, label = { Text(label) }, singleLine = true,
            placeholder = { Text(placeholder) },
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth())
    }

    Text("AI", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(AiKind.PLAN to "My Claude plan", AiKind.ANTHROPIC to "Anthropic", AiKind.OPENAI to "OpenAI-compatible").forEach { (kind, name) ->
            FilterChip(selected = ai.kind == kind, onClick = { ai = ai.copy(kind = kind) }, label = { Text(name) })
        }
    }
    if (ai.kind == AiKind.PLAN) {
        field("Panel address", ai.planUrl, LOCAL_PANEL) { ai = ai.copy(planUrl = it) }
        field("Panel token (WEB_TOKEN)", ai.planToken, secret = true) { ai = ai.copy(planToken = it) }
    } else if (ai.kind == AiKind.ANTHROPIC) {
        field("API key", ai.anthropicKey, secret = true) { ai = ai.copy(anthropicKey = it) }
        field("Model", ai.anthropicModel, DEFAULT_ANTHROPIC_MODEL) { ai = ai.copy(anthropicModel = it) }
    } else {
        field("API key", ai.openAiKey, secret = true) { ai = ai.copy(openAiKey = it) }
        field("Address", ai.openAiBaseUrl, DEFAULT_OPENAI_BASE_URL) { ai = ai.copy(openAiBaseUrl = it) }
        field("Model", ai.openAiModel) { ai = ai.copy(openAiModel = it) }
    }
    problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    Spacer(Modifier.height(8.dp))
    Button(enabled = ai != saved, onClick = {
        val address = ai.openAiBaseUrl.trim()
        val panel = ai.planUrl.trim().ifEmpty { if (ai.kind == AiKind.PLAN) LOCAL_PANEL else "" }
        if (listOf(address, panel).any { it.isNotEmpty() && safeAiAddress(it) == null }) {
            problem = "Address must start with https://"
        } else {
            onSave(ai.copy(
                anthropicKey = ai.anthropicKey.trim(), anthropicModel = ai.anthropicModel.trim(),
                openAiKey = ai.openAiKey.trim(), openAiBaseUrl = address, openAiModel = ai.openAiModel.trim(),
                planUrl = panel, planToken = ai.planToken.trim(),
            ))
        }
    }) { Text("Save") }
    if (ai == saved) {
        Text("Change something above to save.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
