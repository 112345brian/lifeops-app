package com.lifeops.briefing.priorities

import com.lifeops.briefing.scheduling.PriorityAdvice
import com.lifeops.briefing.scheduling.SavedPreference
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** A snapshot for judgment, never permission to edit a task or a calendar. */
data class PriorityTaskContext(
    val id: String,
    val title: String,
    val explicitPriority: Int,
    val deadline: Instant? = null,
)

data class PriorityJudgmentRequest(
    val tasks: List<PriorityTaskContext>,
    val preferences: List<SavedPreference>,
)

/** Implementations must honor cancellation; the service also bounds how long callers wait. */
fun interface PriorityJudgmentGateway {
    fun judge(request: PriorityJudgmentRequest): List<PriorityAdvice>
}

enum class PriorityJudgmentStatus { DISABLED, NO_CONTEXT, AVAILABLE, UNAVAILABLE, TIMED_OUT }

data class PriorityJudgmentResult(
    val advice: List<PriorityAdvice>,
    val status: PriorityJudgmentStatus,
    val rejectedCount: Int = 0,
)

/**
 * Optional judgment boundary. Only explicitly saved, enabled preferences are sent.
 * Observations such as skipped tasks are deliberately absent: they are not consent
 * to infer a personality or silently update what the user cares about.
 *
 * Returned advice is a preview for a deterministic scheduler, not a write command.
 * No response, invalid response, model failure or disabled AI leaves saved task
 * priorities intact. A scheduler must still enforce its own hard constraints.
 */
class PersonalPriorityService(
    private val gateway: PriorityJudgmentGateway?,
    private val timeoutMillis: Long = 5_000,
) : AutoCloseable {
    init { require(timeoutMillis > 0) }
    // No queue and at most one in-flight request. If a provider ignores an
    // interrupt after timeout, later calls fall back instead of accumulating
    // background model requests. Threads expire when idle and cannot hold up exit.
    private val executor = ThreadPoolExecutor(
        0, 1, 30, TimeUnit.SECONDS, SynchronousQueue(),
        { work -> Thread(work, "lifeops-priority-advice").apply { isDaemon = true } },
    )

    override fun close() { executor.shutdownNow() }

    fun propose(
        enabled: Boolean,
        tasks: List<PriorityTaskContext>,
        preferences: List<SavedPreference>,
    ): PriorityJudgmentResult {
        if (!enabled) return PriorityJudgmentResult(emptyList(), PriorityJudgmentStatus.DISABLED)
        val activePreferences = preferences.groupBy { it.id }.values
            .filter { it.size == 1 }.map { it.single() }
            .filter { it.enabled && it.id.isNotBlank() && it.text.isNotBlank() }
        if (tasks.isEmpty() || activePreferences.isEmpty()) {
            return PriorityJudgmentResult(emptyList(), PriorityJudgmentStatus.NO_CONTEXT)
        }
        val model = gateway ?: return PriorityJudgmentResult(emptyList(), PriorityJudgmentStatus.UNAVAILABLE)
        val future = try {
            executor.submit(Callable {
                model.judge(PriorityJudgmentRequest(tasks.toList(), activePreferences.toList()))
            })
        } catch (_: RejectedExecutionException) {
            return PriorityJudgmentResult(emptyList(), PriorityJudgmentStatus.UNAVAILABLE)
        }
        return try {
            val response = future.get(timeoutMillis, TimeUnit.MILLISECONDS)
            val validIds = tasks.map { it.id }.toSet()
            val preferenceIds = activePreferences.map { it.id }.toSet()
            val duplicates = response.groupingBy { it.taskId }.eachCount().filterValues { it > 1 }.keys
            val accepted = response.filter {
                it.taskId in validIds && it.taskId !in duplicates &&
                    it.adjustment in -1..1 && it.rationale.isNotBlank() &&
                    it.preferenceIds.isNotEmpty() && preferenceIds.containsAll(it.preferenceIds)
            }.sortedBy { it.taskId }
            PriorityJudgmentResult(accepted, PriorityJudgmentStatus.AVAILABLE, response.size - accepted.size)
        } catch (_: TimeoutException) {
            PriorityJudgmentResult(emptyList(), PriorityJudgmentStatus.TIMED_OUT)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            PriorityJudgmentResult(emptyList(), PriorityJudgmentStatus.UNAVAILABLE)
        } catch (_: ExecutionException) {
            PriorityJudgmentResult(emptyList(), PriorityJudgmentStatus.UNAVAILABLE)
        } finally {
            future.cancel(true)
        }
    }
}
