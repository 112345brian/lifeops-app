package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.BriefingState

/** The categories behind a money figure: those that add up to it, and the rest. */
data class MoneyBreakdown(val counted: List<Pair<String, Int>>, val others: List<Pair<String, Int>>)

/** [total] is the figure on the tile. What the categories do not explain is the money set aside for plans. */
fun moneyBreakdown(briefing: BriefingState, total: Int): MoneyBreakdown {
    val names = briefing.moneyCounted.map { it.lowercase() }.toSet()
    val (counted, others) = briefing.ynabCategoryBalances.map { it.name to it.dollars }
        .partition { it.first.lowercase() in names }
    val rest = total - counted.sumOf { it.second }
    return MoneyBreakdown(if (counted.isEmpty() || rest == 0) counted else counted + ("Planned" to rest), others)
}

@Composable
fun MoneyCategoriesDialog(briefing: BriefingState, total: Int, onDismiss: () -> Unit) {
    val (counted, others) = moneyBreakdown(briefing, total)

    @Composable
    fun line(name: String, dollars: Int, bold: Boolean = false) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, Modifier.weight(1f).padding(end = 12.dp), fontWeight = FontWeight.Bold.takeIf { bold })
            Text(formatMoney(dollars), fontWeight = FontWeight.Black.takeIf { bold },
                color = if (dollars < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Left to spend") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (counted.isNotEmpty()) {
                    counted.forEach { line(it.first, it.second) }
                    HorizontalDivider()
                    line("Total", total, bold = true)
                    if (others.isNotEmpty()) {
                        Text("Other", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
                    }
                }
                others.forEach { line(it.first, it.second) }
            }
        },
    )
}
