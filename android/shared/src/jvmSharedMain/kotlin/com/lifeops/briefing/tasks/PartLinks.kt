package com.lifeops.briefing.tasks

import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.sync.SyncTask
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/* A task has one kind of link: what it waits for, which are its parts. It is stored in two
 * places that older builds read: [SyncTask.partOrderJson] for those put in order, and
 * [SyncTask.dependenciesJson]. Only the stored links are here: loops, ordering rules and what
 * blocks what are in Parts.kt. */

/** The order kept for a part that was taken out. */
const val REMOVED_PART = -1L

/** Every link as stored, removed ones included; empty for anything unreadable. */
fun partOrder(json: String): Map<String, Long> {
    val stored = try {
        JSONObject(json)
    } catch (e: JSONException) {
        return emptyMap()
    }
    return buildMap {
        stored.keys().forEach { id ->
            val order = stored.opt(id)
            if (id.isNotEmpty() && (order is Int || order is Long)) put(id, (order as Number).toLong())
        }
    }
}

/** Always written with the ids in order, so that equal links read as equal text. */
fun partOrderJson(links: Map<String, Long>): String = links.toSortedMap().entries
    .joinToString(",", "{", "}") { (id, order) -> JSONObject.quote(id) + ":" + order }

/** The ids in [SyncTask.partOrderJson], first to last: only the parts given an order. To ask
 * what a task's parts are, use [linkIds]. */
val SyncTask.partIds: List<String>
    get() = partOrder(partOrderJson).entries.filter { it.value >= 0 }
        .sortedWith(compareBy<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).map { it.key }

/** The ids of all the task's parts, which are what it waits for: those put in order first,
 * then the rest of what it waits for. May name tasks that are gone. */
val SyncTask.linkIds: List<String>
    get() = (partIds + dependencyIds(dependenciesJson)).distinct().filter { it != id }

/** With [part] as its last ordered part, or at [order]. One already there stays unless [order] is given.
 * Refuses nothing: a task that could make a loop is checked by [PartRules.addPart]. */
fun SyncTask.withPart(part: String, order: Long? = null): SyncTask {
    require(part.isNotEmpty() && part != id) { "A task cannot be its own part" }
    require(order == null || order >= 0) { "Order must not be negative" }
    val links = partOrder(partOrderJson)
    if (order == null && (links[part] ?: REMOVED_PART) >= 0) return this
    val next = order ?: ((links.values.maxOrNull() ?: REMOVED_PART).coerceAtLeast(REMOVED_PART) + 1)
    return copy(partOrderJson = partOrderJson(links + (part to next)))
}

/** Without [part], from both places a link is stored. An ordered link is marked, not
 * dropped: a dropped one would come back on sync. */
fun SyncTask.withoutPart(part: String): SyncTask {
    val links = partOrder(partOrderJson)
    var out = this
    if ((links[part] ?: REMOVED_PART) >= 0) out = out.copy(partOrderJson = partOrderJson(links + (part to REMOVED_PART)))
    val waits = dependencyIds(dependenciesJson)
    if (part in waits) out = out.copy(dependenciesJson = JSONArray(waits - part).toString())
    return out
}
