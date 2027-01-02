package com.lifeops.briefing

/** Sessions a week until the user saves their own target. */
const val GYM_DEFAULT_TARGET = 4

/** The ring colour of a day the gym was skipped. */
const val GYM_SKIPPED = "skipped"

/** The routine behind the gym ring: [target] sessions in the last seven days. */
fun gymRingRoutine(target: Int): Routine = Routine(id = "gym", times = target, perDays = 7, anchor = Anchor.WINDOW)

/** Today's action signal: green needs nothing, yellow is two or fewer short, red is further behind. */
fun gymRingColorName(doneInWindow: Int, target: Int, todayDone: Boolean, skipped: Boolean): String = when {
    todayDone || doneInWindow >= target -> "green"
    skipped -> GYM_SKIPPED
    doneInWindow >= maxOf(0, target - 2) -> "yellow"
    else -> "red"
}

/** Past this, blocks are too many to count and progress is drawn unbroken. */
private const val GYM_MAX_SEGMENTS = 10

/** One entry per session in [target], true once done; null where Today and the widgets draw no blocks. */
fun gymSegments(done: Int, target: Int): List<Boolean>? =
    if (target in 2..GYM_MAX_SEGMENTS) List(target) { it < done } else null
