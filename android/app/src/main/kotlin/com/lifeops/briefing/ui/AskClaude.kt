package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.lifeops.briefing.PhoneAsks
import com.lifeops.briefing.PhoneCloud
import com.lifeops.briefing.sync.askLine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The button, and what became of the last request about [task], or about the plan when null. */
@Composable
internal fun AskClaude(task: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    if (!PhoneCloud.isOn(context)) return
    val scope = rememberCoroutineScope()
    val asks by PhoneAsks.all(context).collectAsState()
    val last = asks.orEmpty().lastOrNull { it.ask.task == task && !it.ask.breakdown }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(last) {
        while (last != null && last.status?.finished != true) {
            now = System.currentTimeMillis()
            delay(10_000)
        }
    }
    Column(modifier) {
        TextButton(onClick = { scope.launch { PhoneAsks.send(context, task) } }) { Text("Ask Claude") }
        // An answer older than a day is stale.
        last?.takeIf { System.currentTimeMillis() - it.ask.at < 24 * 60 * 60 * 1000L }?.let {
            Text(askLine(it.ask, it.status, maxOf(now, System.currentTimeMillis())), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
