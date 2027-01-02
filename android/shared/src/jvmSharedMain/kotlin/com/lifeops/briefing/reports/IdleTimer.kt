package com.lifeops.briefing.reports

/* A timer left running while nobody was at the computer. */

const val IDLE_AFTER_MILLIS = 10 * 60_000L

data class IdleState(
    /** When the last input was, as of the last look. */
    val lastInput: Long? = null,
    /** To be asked about: nothing was touched from this time for a while. Kept until answered. */
    val awaySince: Long? = null,
)

/**
 * [state] after looking again at [now], [idleMillis] since the last key or mouse move (null where
 * the computer cannot say). Asks once input is back after a gap of [threshold] or more, which
 * also covers a computer that slept. Nothing is asked with no timer running.
 */
fun idleStep(
    state: IdleState, now: Long, idleMillis: Long?, timers: Map<String, Long>, threshold: Long = IDLE_AFTER_MILLIS,
): IdleState {
    if (timers.isEmpty() || idleMillis == null) return IdleState()
    val input = now - idleMillis.coerceAtLeast(0)
    val last = state.lastInput
    // A second gap before an answer keeps the first: the time after it is in doubt too.
    val away = state.awaySince ?: last?.takeIf { input - it >= threshold && timers.values.any { start -> start < now } }
    return IdleState(input, away)
}

/** For each timer that was running when the user left, the whole minutes it had run by then.
 * 0 throws the session away. */
fun minutesUntil(awaySince: Long, timers: Map<String, Long>): Map<String, Long> =
    timers.filterValues { it < awaySince }.mapValues { (_, start) -> (awaySince - start) / 60_000 }
