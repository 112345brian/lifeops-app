package com.lifeops.briefing.scheduling

import java.time.Duration
import java.time.Instant

/** Half-open interval. Availability adapters resolve time zones before calling the engine. */
data class TimeSpan(val start: Instant, val end: Instant) {
    init { require(start < end) { "An interval must have positive duration" } }
    val duration: Duration get() = Duration.between(start, end)
    fun overlaps(other: TimeSpan) = start < other.end && other.start < end
}
