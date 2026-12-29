package com.lifeops.briefing.sync

/** Columns of a calendar event that change together. */
private val GROUPS = listOf(
    listOf("title"),
    listOf("dtstart", "dtend", "duration", "eventTimezone", "allDay", "rrule"),
    listOf("eventLocation"),
    listOf("availability"),
    listOf("before", "after"),
)

/**
 * The columns a source's update may write: those it changed, where the event is
 * [current] still as the source left it ([written]). The rest is the user's.
 */
fun feedColumns(current: Map<String, String>, written: Map<String, String>, next: Map<String, String>): Set<String> =
    GROUPS.filter { group ->
        group.all { current[it] == written[it] } && group.any { next[it] != written[it] }
    }.flatten().toSet()
