package com.lifeops.briefing.scheduling

/** The order tasks are listed in: done last, overdue first, then short of time,
 * then by priority; the nearest deadline breaks ties. */
fun <T> taskOrder(
    fits: Map<String, Fit>,
    id: (T) -> String,
    done: (T) -> Boolean,
    priority: (T) -> Int,
    deadline: (T) -> Long?,
): Comparator<T> = compareBy<T> { done(it) }
    .thenBy { val fit = fits[id(it)]; if (fit?.overdue == true) 0 else if (fit?.short == true) 1 else 2 }
    .thenByDescending { priority(it) }
    .thenBy { deadline(it) ?: Long.MAX_VALUE }

private const val LINGERING_AFTER_MILLIS = 30L * 24 * 60 * 60 * 1000

/** Open work with no deadline that could have started over 30 days ago. It is
 * flagged, and no time is set aside for it. */
fun isLingering(deadline: Long?, earliestStart: Long, done: Boolean, now: Long): Boolean =
    !done && deadline == null && now - earliestStart > LINGERING_AFTER_MILLIS
