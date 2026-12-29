package com.lifeops.briefing.scheduling

import org.json.JSONArray
import org.json.JSONException

/*
 * The order the user arranged by hand. A moved task remembers the tasks it was
 * left under, not a number, so it stays there as tasks above it are finished,
 * and tasks never moved keep the automatic order around it.
 */

/** The ids a moved task was left under, empty at the very top; null if never moved. */
fun placedUnder(placedAfter: String?): Set<String>? = placedAfter?.let { text ->
    try {
        val ids = JSONArray(text)
        (0 until ids.length()).mapTo(LinkedHashSet()) { ids.getString(it) }
    } catch (e: JSONException) {
        null
    }
}

private fun under(ids: List<String>): String = JSONArray(ids).toString()

/**
 * [sorted], in automatic order, with each open moved task put back under what it
 * was left under. [group] is the heading it is listed under: within one, a moved
 * task sits below the last of those still open, or first when none is.
 */
fun <T> arranged(
    sorted: List<T>, id: (T) -> String, done: (T) -> Boolean, group: (T) -> Int, placedAfter: (T) -> String?,
): List<T> {
    val places = HashMap<String, Set<String>>()
    sorted.forEach { item -> if (!done(item)) placedUnder(placedAfter(item))?.let { places[id(item)] = it } }
    if (places.isEmpty()) return sorted
    val result = sorted.filterTo(ArrayList()) { id(it) !in places }
    val waiting = sorted.filterTo(ArrayList()) { id(it) in places }
    while (waiting.isNotEmpty()) {
        val left = waiting.mapTo(HashSet()) { id(it) }
        // Those it sits under go in first. Two devices can leave two tasks each under the other.
        val next = waiting.firstOrNull { item -> places.getValue(id(item)).none { it != id(item) && it in left } }
            ?: waiting.minBy { id(it) }
        waiting.remove(next)
        val above = places.getValue(id(next))
        fun open(item: T) = !done(item)
        val at = if (above.isEmpty()) 0 else {
            val mate = result.indexOfLast { open(it) && group(it) == group(next) && id(it) in above }
            val first = result.indexOfFirst { open(it) && group(it) == group(next) }
            when {
                mate >= 0 -> mate + 1
                first >= 0 -> first
                else -> result.indexOfLast { open(it) && id(it) in above } + 1
            }
        }
        result.add(at, next)
    }
    return result
}

/** [listed] with [moved] dropped between [above] and [below]. */
fun reordered(listed: List<String>, moved: String, above: String?, below: String?): List<String> {
    if (moved !in listed) return listed
    val order = listed.filterTo(ArrayList()) { it != moved }
    val at = when {
        above != null && above in order -> order.indexOf(above) + 1
        below != null && below in order -> order.indexOf(below)
        else -> 0
    }
    order.add(at, moved)
    return order
}

/**
 * What to store after [moved] is dropped between [above] and [below], rows of the
 * list as shown (null at its ends). [listed] is every open task listed, top to
 * bottom, whatever filter is on; [kept] those moved before. The answer is the new
 * value for each task whose stored place changes.
 */
fun movedPlaces(
    listed: List<String>, moved: String, above: String?, below: String?, kept: Map<String, String>,
): Map<String, String> {
    if (moved !in listed) return emptyMap()
    val order = reordered(listed, moved, above, below)
    return buildMap {
        order.forEachIndexed { index, task ->
            if (task != moved && task !in kept) return@forEachIndexed
            val place = under(order.subList(0, index))
            if (kept[task] != place) put(task, place)
        }
    }
}
