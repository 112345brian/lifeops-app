package com.lifeops.briefing.calendar

import com.lifeops.briefing.scheduling.Fit
import java.time.Instant

/** How close a listed task is to its due time, as the calendar marks its blocks
 * ([urgencyOf]); null where there is nothing to mark. */
fun rowUrgency(done: Boolean, due: Long?, now: Long, fit: Fit?, bufferDays: Int): Urgency? = when {
    done || fit?.ignored == true -> null
    fit?.short == true || due != null && due < now -> Urgency.LATE
    fit == null || due == null -> null
    else -> fit.finish?.let { urgencyOf(it, Instant.ofEpochMilli(due), bufferDays) } ?: Urgency.ON_TIME
}
