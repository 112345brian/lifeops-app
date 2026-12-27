package com.lifeops.briefing.scheduling

/** Task priority is 0 (normal), 1 (high) or this, which is FlowSavvy's "asap". */
const val PRIORITY_ASAP = 2

/** The order tasks are listed in: done last, overdue first, then ASAP, then short
 * of time, then by priority; the nearest deadline breaks ties. */
fun <T> taskOrder(
    fits: Map<String, Fit>,
    id: (T) -> String,
    done: (T) -> Boolean,
    priority: (T) -> Int,
    deadline: (T) -> Long?,
): Comparator<T> = compareBy<T> { done(it) }
    .thenBy {
        val fit = fits[id(it)]
        when {
            fit?.overdue == true -> 0
            priority(it) >= PRIORITY_ASAP -> 1
            fit?.short == true -> 2
            else -> 3
        }
    }
    .thenByDescending { priority(it) }
    .thenBy { deadline(it) ?: Long.MAX_VALUE }

private const val LINGERING_AFTER_MILLIS = 30L * 24 * 60 * 60 * 1000

/** Open work with no deadline that could have started over 30 days ago. It is
 * flagged, and no time is set aside for it. */
fun isLingering(deadline: Long?, earliestStart: Long, done: Boolean, now: Long): Boolean =
    !done && deadline == null && now - earliestStart > LINGERING_AFTER_MILLIS
