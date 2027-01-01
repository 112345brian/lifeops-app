package com.lifeops.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.lifeops.briefing.ai.AiSettings
import com.lifeops.briefing.ai.provider
import com.lifeops.briefing.ui.CostHost

/** The costs on this computer, with the money figures its watcher last read, if it does. */
@Composable
internal fun desktopCosts(shared: TaskList, ai: AiSettings, change: (Map<String, String>) -> Unit): CostHost {
    // Read again with each reload of the tasks, not at every redraw.
    val money = remember(shared) {
        moneyReport(TaskStore.defaultStateDir())?.reading?.categories.orEmpty()
    }
    return CostHost(
        shared.costs, shared.tasks, money, change,
        ask = if (ai.ready) ({ prompt -> ai.provider().complete(prompt, 150) }) else null,
    )
}
