package com.lifeops.briefing.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

sealed interface RefreshState {
    data object Idle : RefreshState
    data object Running : RefreshState
    data class Failed(val why: String) : RefreshState
    data class Done(val suggestion: Suggestion) : RefreshState
}

/**
 * Runs one refresh at a time on its own scope, so leaving a screen does not cut
 * it off. The state is only in memory: after a restart it is [RefreshState.Idle],
 * and every run ends within the two limits.
 */
class Refresher(
    private val reloadTimeoutMs: Long = 20_000,
    private val judgeTimeoutMs: Long = 60_000,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val current = MutableStateFlow<RefreshState>(RefreshState.Idle)
    val state: StateFlow<RefreshState> = current

    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * [reload] brings in fresh data; its failure does not stop the question.
     * [judge] asks the model, and [keep] stores an answer that came in time: a blank
     * one, which shows nothing, when there is no line to show.
     * Does nothing while a run is under way.
     */
    fun start(reload: suspend () -> Unit, judge: suspend () -> Summary, keep: suspend (Suggestion) -> Unit) {
        val before = current.value
        if (before == RefreshState.Running || !current.compareAndSet(before, RefreshState.Running)) return
        work.launch {
            var end: RefreshState = RefreshState.Failed("Stopped")
            try {
                // Waited for from outside: blocked I/O cannot be cancelled, only left behind.
                val reloading = work.async { reload() }
                withTimeoutOrNull(reloadTimeoutMs) { reloading.join() }
                val asking = work.async { judge() }
                val answer = withTimeoutOrNull(judgeTimeoutMs) { asking.await() }
                end = when {
                    answer == null -> RefreshState.Failed("Timed out").also { asking.cancel() }
                    answer.reply?.isBlank() == true -> RefreshState.Failed("Empty answer")
                    else -> {
                        val line = answer.reply?.let(::summaryLine).orEmpty()
                        val suggestion = Suggestion(UUID.randomUUID().toString(), now(), line, answer.tasks)
                        keep(suggestion)
                        RefreshState.Done(suggestion)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiError) {
                end = RefreshState.Failed(e.message ?: "Failed")
            } catch (e: Throwable) {
                end = RefreshState.Failed("Failed")
            } finally {
                current.value = end
            }
        }
    }
}
