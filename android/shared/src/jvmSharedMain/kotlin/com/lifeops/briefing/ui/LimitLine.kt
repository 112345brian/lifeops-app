package com.lifeops.briefing.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.scheduling.words

/** What makes a task short; tapping it opens that setting. */
@Composable
fun LimitLine(limit: Limit, onClick: (Limit) -> Unit) {
    Text(limit.words, Modifier.clickable { onClick(limit) }.padding(vertical = 4.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline)
}
