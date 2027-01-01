package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.Field
import com.lifeops.briefing.Suggestion

/** One tap takes an offer. Breaking down waits for Add, so it stays picked until then. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SuggestionChips(
    suggestions: List<Suggestion>,
    breakingDown: Boolean,
    onBreakDown: (Boolean) -> Unit,
    onTake: (Suggestion) -> Unit,
) {
    if (suggestions.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        suggestions.forEach { offer ->
            if (offer.field == Field.BREAKDOWN) {
                FilterChip(selected = breakingDown, onClick = { onBreakDown(!breakingDown) }, label = { Text(offer.label) })
            } else {
                AssistChip(onClick = { onTake(offer) }, label = { Text(offer.label) })
            }
        }
    }
}
