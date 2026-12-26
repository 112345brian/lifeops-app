package com.lifeops.briefing.scheduling

import java.time.Duration
import java.time.Instant

/** Half-open interval. Availability adapters resolve time zones before calling the engine. */
data class TimeSpan(val start: Instant, val end: Instant) {
    init { require(start < end) { "An interval must have positive duration" } }
    val duration: Duration get() = Duration.between(start, end)
    fun overlaps(other: TimeSpan) = start < other.end && other.start < end
}

data class PlanningTask(
    val id: String,
    val remaining: Duration,
    val earliest: Instant,
    val deadline: Instant? = null,
    val priority: Int = 0,
    val dependencies: Set<String> = emptySet(),
    val splittable: Boolean = false,
    val minimumChunk: Duration = Duration.ofMinutes(15),
    val pinned: List<TimeSpan> = emptyList(),
) {
    init {
        require(id.isNotBlank())
        require(!remaining.isNegative && !remaining.isZero)
        require(!minimumChunk.isNegative && !minimumChunk.isZero)
    }
}

enum class Issue { NO_CAPACITY, DEPENDENCY, INVALID_PIN }
data class ScheduleResult(
    val blocks: Map<String, List<TimeSpan>>,
    val issues: Map<String, Issue>,
    val acceptedAdvice: List<PriorityAdvice>,
)
