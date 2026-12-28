package com.lifeops.briefing.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.lifeops.briefing.PhoneRefresh
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.ai.RefreshState

/** Shown only once a model's key is set. [onReloaded] reads the screen's data again. */
@Composable
internal fun RefreshButton(modifier: Modifier = Modifier, onReloaded: () -> Unit = {}) {
    val context = LocalContext.current
    val ai = remember { WidgetConfigStore.getAiSettings(context) }
    if (!ai.ready) return
    val state by PhoneRefresh.refresher.state.collectAsState()
    // An answer and a failure both come after the data was read again.
    LaunchedEffect(state) { if (state is RefreshState.Done || state is RefreshState.Failed) onReloaded() }
    // Read again at the press, in case the key changed since.
    RefreshControl(state, { PhoneRefresh.start(context, WidgetConfigStore.getAiSettings(context)) }, modifier)
}
