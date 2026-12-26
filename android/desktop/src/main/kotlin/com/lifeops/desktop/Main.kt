package com.lifeops.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.lifeops.briefing.FlowSavvyClient
import com.lifeops.briefing.ui.LifeOpsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime

private const val REFRESH_EVERY_MS = 5 * 60 * 1000L

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "LifeOps",
        state = rememberWindowState(size = DpSize(960.dp, 720.dp)),
    ) {
        val settings = remember { DesktopSettings() }
        var config by remember { mutableStateOf(settings.load()) }
        var state by remember { mutableStateOf(DesktopState()) }
        var page by remember { mutableStateOf(Page.TODAY) }
        var completing by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val tasks = remember(config) {
            if (config.canReachFlowSavvy) {
                FlowSavvyTasks(FlowSavvyClient(config.flowSavvyUrl, config.flowSavvyToken))
            } else {
                null
            }
        }

        suspend fun reload() {
            state = withContext(Dispatchers.IO) {
                refresh(state, File(config.snapshotPath), tasks, LocalDateTime.now())
            }
        }

        LaunchedEffect(config) {
            while (true) {
                reload()
                delay(REFRESH_EVERY_MS)
            }
        }

        LifeOpsTheme {
            DesktopApp(
                state = state,
                page = page,
                onPage = { page = it },
                config = config,
                onSaveConfig = {
                    settings.save(it)
                    config = it
                },
                onRefresh = { scope.launch { reload() } },
                completingTaskId = completing,
                onComplete = tasks?.takeIf { state.live }?.let { live ->
                    { taskId ->
                        if (completing == null) {
                            completing = taskId
                            scope.launch {
                                val failure = withContext(Dispatchers.IO) { runCatching { live.complete(taskId) } }
                                    .exceptionOrNull()
                                reload()
                                if (failure != null) {
                                    state = state.copy(tasksProblem = "Could not tick that off: ${failure.message}")
                                }
                                completing = null
                            }
                        }
                    }
                },
            )
        }
    }
}
