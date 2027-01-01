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
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import com.lifeops.briefing.AiUses
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.ai.AiKind
import com.lifeops.briefing.ai.DEFAULT_ANTHROPIC_MODEL
import com.lifeops.briefing.ai.DEFAULT_OPENAI_BASE_URL
import com.lifeops.briefing.ai.safeAiAddress

internal fun aiSummary(context: Context): String {
    val ai = WidgetConfigStore.getAiSettings(context)
    return when {
        !ai.ready -> "Not connected"
        ai.kind == AiKind.PLAN -> "My Claude plan"
        ai.kind == AiKind.ANTHROPIC -> "Anthropic"
        else -> "OpenAI-compatible"
    }
}

/** The model Refresh and the weekly digest ask, then what may use it on its own. */
@Composable
internal fun AiPage(context: Context) {
    var stored by remember { mutableStateOf(WidgetConfigStore.getAiSettings(context)) }
    var ai by remember { mutableStateOf(stored) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(AiKind.PLAN to "My Claude plan", AiKind.ANTHROPIC to "Anthropic", AiKind.OPENAI to "OpenAI-compatible").forEach { (kind, name) ->
                FilterChip(selected = ai.kind == kind, onClick = { ai = ai.copy(kind = kind) }, label = { Text(name) })
            }
        }
        if (ai.kind == AiKind.PLAN) {
            Text(
                if (ai.planUrl.isBlank() || ai.planToken.isBlank()) "Set the panel address and token first."
                else "Asked through your panel, while that computer is on.",
            )
        } else if (ai.kind == AiKind.ANTHROPIC) {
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
    var uses by remember { mutableStateOf(AiUses.load(context)) }
    Group("Used for") {
        ToggleRow("Weekly digest", uses.digest) {
            uses = uses.copy(digest = it)
            AiUses.save(context, uses)
        }
        ToggleRow("Categorize new payees", uses.payees, detail = "YNAB") {
            uses = uses.copy(payees = it)
            AiUses.save(context, uses)
        }
        ToggleRow("Daily briefing themes", uses.briefing) {
            uses = uses.copy(briefing = it)
            AiUses.save(context, uses)
        }
    }
}
