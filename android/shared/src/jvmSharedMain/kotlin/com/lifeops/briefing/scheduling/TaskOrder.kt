package com.lifeops.briefing.scheduling

/** Task priority is -1 (low), 0 (normal), 1 (high) or 2, which is FlowSavvy's "asap". */
const val PRIORITY_LOW = -1
const val PRIORITY_ASAP = 2

/** What wins when tasks compete for the same time, as chosen in Settings. */
enum class Prefer(val key: String, val label: String) {
    /** FlowSavvy's rule: priority, then due date, even if an earlier due date is missed. */
    PRIORITY("priority", "Priority"),
    /** Due date, then priority. ASAP still goes first. */
    DEADLINES("deadlines", "Deadlines"),
}

/** The order tasks are listed and planned in: done last, then as [prefer] says. */
fun <T> taskOrder(
    prefer: Prefer,
    done: (T) -> Boolean,
    priority: (T) -> Int,
    deadline: (T) -> Long?,
): Comparator<T> {
    val due = { it: T -> deadline(it) ?: Long.MAX_VALUE }
    val open = compareBy<T> { done(it) }
    return when (prefer) {
        Prefer.PRIORITY -> open.thenByDescending { priority(it) }.thenBy(due)
        Prefer.DEADLINES -> open.thenByDescending { priority(it) >= PRIORITY_ASAP }.thenBy(due)
            .thenByDescending { priority(it) }
    }
}

private const val LINGERING_AFTER_MILLIS = 30L * 24 * 60 * 60 * 1000

/** Tasks in this list are only noted down; they are never scheduled. */
fun isInbox(list: String?): Boolean = list?.trim().equals("Inbox", ignoreCase = true)

/** A task tagged Inbox is kept, not planned. */
fun isInbox(tags: List<String>): Boolean = tags.any { isInbox(it) }

/** Open work with no deadline that could have started over 30 days ago. It is
 * flagged, and still planned after dated work of its priority. */
fun isLingering(deadline: Long?, earliestStart: Long, done: Boolean, now: Long): Boolean =
    !done && deadline == null && now - earliestStart > LINGERING_AFTER_MILLIS
